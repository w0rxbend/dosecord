package dosegram.core.application

import dosegram.core.domain.Region
import dosegram.contracts.*
import dosegram.core.application.identity.AccountCreateFlow
import dosegram.core.chat.CallbackCodec
import dosegram.core.chat.ChatHandler
import dosegram.core.chat.WizardEngine
import dosegram.core.domain.copy.CommandCopy
import dosegram.core.domain.copy.HelpCopy
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.ports.Clock
import dosegram.core.ports.Tx
import dosegram.core.ports.UnitOfWork

/** The M0.12d handler composition (DESIGN.md sections 3 and 4.6 step 6): the identity gate in front of the
  * [[WizardEngine]] (which owns the account-create flow's session), in front of the plain command handlers.
  *
  * `/start` and `ConversationStarted` are deliberately NOT engine `flowCommands`: the gate checks the stamped principal
  * first, so a second create from an already-linked identity answers with the catalogue error and writes no row — not
  * even a session (R3).
  */
object FirstFlows:

  def flows(clock: Clock, regions: Set[Region] = Region.all): Map[String, dosegram.core.chat.Flow] =
    Map(AccountCreateFlow.Id -> AccountCreateFlow.flow(clock, regions))

  def handler(
      uow: UnitOfWork,
      adapters: Map[String, ChatAdapter],
      codec: CallbackCodec,
      clock: Clock,
      regions: Set[Region] = Region.all
  ): ChatHandler =
    val engine = WizardEngine(
      flows = flows(clock, regions),
      flowCommands = Map.empty,
      codec = codec,
      clock = clock,
      inner = CommandHandlers(CommandRegistry.all),
      uow = uow,
      adapters = adapters
    )
    LocalisedHandler(IdentityGate(engine))

  /** Routes `ConversationStarted` and `/start` into the create flow, guarding the already-linked case. */
  private[application] final class IdentityGate(engine: WizardEngine) extends ChatHandler:
    override def handle(event: InboundEvent, principal: Principal, tx: Tx): Reply =
      event.body match
        case Inbound.ConversationStarted(_)                           => startCreate(event, principal, tx)
        case Inbound.CommandInvoked(CommandRegistry.Start.name, _, _) => startCreate(event, principal, tx)
        case _                                                        => engine.handle(event, principal, tx)

    private def startCreate(event: InboundEvent, principal: Principal, tx: Tx): Reply =
      if principal.linked then
        Reply(followUps = List(FirstFlows.outbound(event, "identity.linked", IdentityCopy.alreadyLinked)))
      else engine.startFlow(event, principal, AccountCreateFlow.Id, tx)

  /** The non-wizard commands of the slice: `/help` (rendered from the registry) and the fallbacks. `/menu` shows help
    * on this legacy path; the M1.9 [[Application]] composition wires the real menu behind the engine's global
    * interrupt.
    */
  private[application] final class CommandHandlers(commands: List[CommandSpec]) extends ChatHandler:
    override def handle(event: InboundEvent, principal: Principal, tx: Tx): Reply =
      event.body match
        case Inbound.CommandInvoked(CommandRegistry.Help.name, _, _) => help(event)
        case Inbound.CommandInvoked(CommandRegistry.Menu.name, _, _) => help(event)
        case Inbound.CommandInvoked(_, _, _)                         =>
          Reply(followUps = List(FirstFlows.outbound(event, "help.unknown", HelpCopy.unknownCommand)))
        case _: Inbound.MessageReceived =>
          Reply(followUps = List(FirstFlows.outbound(event, "help.unknown", HelpCopy.unknownMessage)))
        case _ => Reply.empty

    /** Rendered from the composition's command list, so it cannot omit a registered command — including `/help` itself
      * (K9).
      */
    private def help(event: InboundEvent): Reply =
      val lines =
        HelpCopy.intro +: commands.map(spec =>
          s"${CommandRegistry.usage(spec)} — ${CommandCopy.description(spec.name, spec.description)}"
        )
      Reply(followUps =
        List(
          OutboundMessage(
            body = lines.map(line => Node.Paragraph(List(Inline.Text(line)))),
            dedupeKey = s"help:${event.vendor}:${event.vendorEventId}",
            correlationId = s"${event.vendor}:${event.vendorEventId}"
          )
        )
      )

  private def outbound(event: InboundEvent, kind: String, text: String): OutboundMessage =
    OutboundMessage(
      body = List(Node.Paragraph(List(Inline.Text(text)))),
      dedupeKey = s"$kind:${event.vendor}:${event.vendorEventId}",
      correlationId = s"${event.vendor}:${event.vendorEventId}"
    )

  /** The M1.9 composition's building blocks: the plain command handlers (`/help`, the fallbacks) as the inner handler
    * behind the menu, and the identity gate in front of the engine.
    */
  private[application] def innerHandlers(commands: List[CommandSpec]): ChatHandler = CommandHandlers(commands)

  private[application] def identityGate(engine: WizardEngine): ChatHandler = IdentityGate(engine)
end FirstFlows
