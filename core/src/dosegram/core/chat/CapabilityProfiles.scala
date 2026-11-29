package dosegram.core.chat

import dosegram.contracts.CapabilityProfile
import dosegram.contracts.DeleteCapability
import dosegram.contracts.DmInitiation
import dosegram.contracts.EditCapability
import dosegram.contracts.Markup

import java.time.Duration

/** The static capability profiles of DESIGN.md section 4.3. A profile is a declaration of what the vendor supports; the
  * conformance suite (M0.13) checks adapters stay honest about it.
  */
object CapabilityProfiles:

  val Telegram: CapabilityProfile = CapabilityProfile(
    nativeCommands = true,
    buttons = true,
    media = true,
    editOwn = EditCapability.AnyAge,
    deleteOwn = DeleteCapability.Window(Duration.ofHours(48)),
    transientAck = true,
    // Undocumented for answerCallbackQuery (research brief 02 section 7.1, spike SP-7); 15 s is the one window the
    // Bot API documents for a reply bound to a callback query (section 6.10). Supervisor decision, 2026-11-29.
    ackDeadline = Some(Duration.ofSeconds(15)),
    polls = false,
    silentDelivery = true,
    canInitiateDm = DmInitiation.AfterUserStart,
    maxText = 4096,
    maxChoicesPerRow = 4,
    maxRows = 12,
    callbackBudgetBytes = Some(64),
    eventsPerMessageBudget = 10,
    markup = Markup.TelegramHtml
  )

  val Console: CapabilityProfile = CapabilityProfile(
    nativeCommands = false,
    buttons = false,
    media = false,
    editOwn = EditCapability.NoEdit,
    deleteOwn = DeleteCapability.NoDelete,
    transientAck = false,
    ackDeadline = None,
    polls = false,
    silentDelivery = false,
    canInitiateDm = DmInitiation.Always,
    maxText = 4000,
    maxChoicesPerRow = 0,
    maxRows = 0,
    callbackBudgetBytes = None,
    eventsPerMessageBudget = 1,
    markup = Markup.Plain
  )

  /** Suite B1 runs every profile; the name is the golden directory. */
  val all: List[(String, CapabilityProfile)] = List(
    "telegram" -> Telegram,
    "console" -> Console
  )
