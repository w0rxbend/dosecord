package dosegram.core.application.identity

import dosegram.contracts.*
import dosegram.core.chat.Flow
import dosegram.core.chat.FlowContext
import dosegram.core.chat.Step
import dosegram.core.chat.StepInput
import dosegram.core.chat.StepKind
import dosegram.core.chat.StepTransition
import dosegram.core.domain.Region
import dosegram.core.domain.copy.ConsentCopy
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Labels
import dosegram.core.domain.copy.Lang
import dosegram.core.domain.copy.WizardCopy
import dosegram.core.domain.input.ZoneText
import dosegram.core.ports.AccountSettings
import dosegram.core.ports.AuditChannel
import dosegram.core.ports.Clock
import dosegram.core.ports.ConsentNotice
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ConsentTaps
import dosegram.core.ports.SettingsAudit
import dosegram.core.ports.Tx

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The account-create flow (ROADMAP M0.12d and G2.8; BOT_UX section 5.3): `ConversationStarted` / `/start` run it. The
  * first card names the service with the best-effort statement and asks "Are you 18 or older?" (step A, no date of
  * birth); the region of residence follows from a short list (step G), and a region the region-list setting does not
  * enable ends the flow, as "I am under 18" does, with the session deleted at once (BUX-ONB-04). The notice card names
  * what is stored and offers the domains; the two consent stages follow for the one domain the user chose
  * (BUX-CONS-03), then the forced discreet-mode choice of two equal buttons (step D, BUX-DISC-01), and only then the
  * timezone — a `ChoiceSet(select)` of zones grouped by current offset with "Other" leading to text entry, confirmed
  * with the live echo "It is 14:32 for you now, right? [Yes][Change]" (R10). The handle is generated and the display
  * name left NULL (both editable later, never the vendor nickname, K8). Link and Restore are absent until M4.1/M5.3 —
  * not hidden menu entries, no "available later" copy.
  *
  * Until the flow completes, the wizard session is the only row about the person (PRODUCT_SPEC R-IDC-3): it holds the
  * step, the time of the age tap, the region, the chosen domain, the two tap times and the discreet choice. Completing
  * the flow inserts `users` with the region and the discreet choice, links `platform_identities`, inserts the
  * `delivery_channels` row, records the attestation and the consent with both tap times, and audits the settings it set
  * by their field codes, all in the mediator's transaction, so no account exists without its consent. An account that
  * exists never runs this flow again (the identity gate), so an account created before G2.8 is never asked. It answers
  * with the consent receipt, a message of its own (BUX-ONB-01), and with `dosegram.identity.account_created.v1` on the
  * reply.
  */
object AccountCreateFlow:

  val Id = "account.create"

  private val OtherKey = "tz.other"
  private val AdultKey = "adult"
  private val MinorKey = "minor"
  private val ShowKey = "show"
  private val HideKey = "hide"

  // Session-data keys.
  private[identity] val TimezoneKey = "timezone"
  private val ErrorKey = "tz_error"
  private val SuggestedKey = "tz_suggested"
  private val PurposeKey = "consent_purpose"
  private val AgreedAtKey = "consent_agreed_at"
  private val ConfirmedAtKey = "consent_confirmed_at"
  private val AttestedAtKey = "attested_at"
  private val RegionKey = "region"
  private val DiscreetKey = "discreet"

  /** The curated picker zones; labels are computed per render so the offset grouping follows DST. Together with the
    * "Other" entry the picker stays inside the 25-choice `ChoiceSet` bound.
    */
  val pickerZones: List[ZoneId] = List(
    "Pacific/Honolulu",
    "America/Anchorage",
    "America/Los_Angeles",
    "America/Denver",
    "America/Chicago",
    "America/New_York",
    "America/Sao_Paulo",
    "Atlantic/Azores",
    "UTC",
    "Europe/London",
    "Europe/Berlin",
    "Europe/Paris",
    "Europe/Kyiv",
    "Europe/Moscow",
    "Asia/Dubai",
    "Asia/Kolkata",
    "Asia/Bangkok",
    "Asia/Shanghai",
    "Asia/Tokyo",
    "Australia/Sydney",
    "Pacific/Auckland"
  ).map(ZoneId.of)

  /** The zone onboarding suggests for the language it runs in, or none: the live echo asks the user to confirm it, and
    * "Change" opens the picker (finding 16 of the review of 2026-11-27; supervisor decision, 2026-11-28). English is
    * spoken in most of the picker's zones, so it suggests none.
    */
  def suggestedZone(lang: Lang): Option[ZoneId] =
    lang match
      case Lang.Uk => Some(ZoneId.of("Europe/Kyiv"))
      case Lang.En => None

  /** A typed city, zone id or UTC offset (the shared `ZoneText` grammar); an offset prefers a picker zone. */
  def parseZone(text: String, now: Instant): Option[ZoneId] = ZoneText.parse(text, now, pickerZones)

  private def offsetLabel(zone: ZoneId, now: Instant): String =
    val offset = zone.getRules.getOffset(now).getTotalSeconds
    val sign = if offset < 0 then "-" else "+"
    val abs = math.abs(offset)
    f"UTC$sign${abs / 3600}%02d:${(abs % 3600) / 60}%02d"

  /** Zones grouped (sorted) by their current offset, the offset shown in the label, "Other" last. */
  def pickerOptions(now: Instant): List[(String, String)] =
    pickerZones
      .sortBy(z => (z.getRules.getOffset(now).getTotalSeconds, z.getId))
      .map(z => z.getId -> s"${offsetLabel(z, now)} — ${z.getId}") :+
      (OtherKey -> IdentityCopy.timezoneOther)

  private def paragraph(text: String): Node = Node.Paragraph(List(Inline.Text(text)))

  /** The buttons under the closing line of an onboarding with medication (BOT_UX step R), in the new account's chat. */
  type ReadyControls = (Tx, ChatRef, UUID) => List[Block]

  /** `regions` is the region-list setting (PRODUCT_SPEC R-IDC-4): only these regions go on past step G. */
  def flow(clock: Clock, regions: Set[Region], readyControls: ReadyControls = (_, _, _) => Nil): Flow = Flow(
    id = Id,
    firstStep = "age",
    steps = entrySteps(clock, regions) ++ consentSteps(clock) ++ discreetSteps ++ timezonePickerSteps(clock, Nil),
    onComplete = (data, ctx) => complete(data, ctx, readyControls),
    idleAfter = Duration.ofHours(24),
    offersGrace = false
  )

  /** Steps A and G (BOT_UX section 5.3): session data only; neither has a preselected option (BUX-ONB-05). */
  private def entrySteps(clock: Clock, regions: Set[Region]): Map[String, Step] = Map(
    "age" -> Step(
      id = "age",
      kind = StepKind.choices(List(AdultKey -> IdentityCopy.Adult, MinorKey -> IdentityCopy.Minor)),
      render = _ => List(paragraph(IdentityCopy.welcome), paragraph(IdentityCopy.ageQuestion)),
      accept = {
        case (StepInput.Chosen(AdultKey), _) =>
          Right(StepTransition.Next("region", Map(AttestedAtKey -> clock.now().toString)))
        case (StepInput.Chosen(MinorKey), _) => Right(StepTransition.End(IdentityCopy.under18))
        case _                               => Left(IdentityCopy.ageHint)
      }
    ),
    "region" -> Step(
      id = "region",
      kind = StepKind.choices(Region.values.toList.map(region => region.code -> IdentityCopy.regionLabel(region))),
      render = _ => List(paragraph(IdentityCopy.regionQuestion)),
      accept = {
        case (StepInput.Chosen(code), _) if Region.ofCode(code).exists(regions) =>
          Right(StepTransition.Next("notice", Map(RegionKey -> code)))
        case (StepInput.Chosen(code), _) if Region.ofCode(code).isDefined =>
          Right(StepTransition.End(IdentityCopy.regionClosed))
        case _ => Left(IdentityCopy.regionHint)
      }
    )
  )

  /** Step D (BUX-DISC-01): two equal buttons and no default; the choice goes into the session until the account. */
  private val discreetSteps: Map[String, Step] = Map(
    "discreet" -> Step(
      id = "discreet",
      kind = StepKind.choices(List(ShowKey -> IdentityCopy.ShowNames, HideKey -> IdentityCopy.HideNames)),
      render = _ => List(paragraph(IdentityCopy.discreetQuestion)),
      accept = {
        case (StepInput.Chosen(key), _) if key == ShowKey || key == HideKey =>
          val chosen = Map(DiscreetKey -> key, ErrorKey -> "")
          suggestedZone(Lang.current) match
            case Some(zone) =>
              Right(StepTransition.Next("confirm", chosen ++ Map(TimezoneKey -> zone.getId, SuggestedKey -> "yes")))
            case None => Right(StepTransition.Next("timezone", chosen))
        case _ => Left(IdentityCopy.discreetHint)
      }
    )
  )

  private def required(data: Map[String, String], key: String): String =
    data.getOrElse(key, throw IllegalStateException(s"the set-up session reached its end without '$key'"))

  private def regionOf(data: Map[String, String]): Region =
    val code = required(data, RegionKey)
    Region.ofCode(code).getOrElse(throw IllegalStateException(s"the set-up session holds the unknown region '$code'"))

  private def purposeOf(data: Map[String, String]): ConsentPurpose =
    data
      .get(PurposeKey)
      .flatMap(ConsentPurpose.ofId)
      .getOrElse(throw IllegalStateException("the set-up session reached a consent step without a chosen domain"))

  /** Notice and one enrollment (BOT_UX section 5.5). Nothing is recorded here: the tap time goes into the session, and
    * the ledger row is written when the account is. `consent_confirm` stays so a set-up already on that card can
    * finish.
    */
  private def consentSteps(clock: Clock): Map[String, Step] = Map(
    "notice" -> Step(
      id = "notice",
      kind = StepKind.choices(ConsentCopy.onboardingPurposes.map(p => p.id -> ConsentCopy.onboardingLabel(p))),
      render = _ => ConsentCopy.notice.map(paragraph),
      accept = {
        case (StepInput.Chosen(key), _) if ConsentCopy.onboardingPurposes.exists(_.id == key) =>
          Right(StepTransition.Next("consent_agree", Map(PurposeKey -> key)))
        case _ => Left(ConsentCopy.onboardingChoiceHint)
      }
    ),
    "consent_agree" -> Step(
      id = "consent_agree",
      kind = StepKind.choices(List("agree" -> ConsentCopy.Agree)),
      render = data => List(paragraph(ConsentCopy.statement(purposeOf(data)))),
      accept = {
        case (StepInput.Chosen("agree"), _) =>
          val at = clock.now().toString
          Right(StepTransition.Next("discreet", Map(AgreedAtKey -> at, ConfirmedAtKey -> at)))
        case _ => Left(ConsentCopy.agreeHint)
      }
    ),
    "consent_confirm" -> Step(
      id = "consent_confirm",
      kind = StepKind.choices(List("confirm" -> ConsentCopy.Confirm)),
      render = data => List(paragraph(ConsentCopy.confirmation(purposeOf(data)))),
      accept = {
        case (StepInput.Chosen("confirm"), _) =>
          Right(StepTransition.Next("discreet", Map(ConfirmedAtKey -> clock.now().toString)))
        case _ => Left(ConsentCopy.confirmHint)
      }
    )
  )

  /** The timezone picker + custom entry + live-echo confirm steps, shared with Account -> Timezone (M1.9): both flows
    * capture the zone the same way and differ only in what completion does with it. `intro` is the first body line (the
    * create flow's welcome; the timezone change passes its own or none).
    */
  def timezonePickerSteps(clock: Clock, intro: List[Node]): Map[String, Step] = Map(
    "timezone" -> Step(
      id = "timezone",
      kind = StepKind.Choices(_ => pickerOptions(clock.now())),
      render = data =>
        data.get(ErrorKey).filter(_.nonEmpty).map(e => paragraph(e)).toList ++
          intro ++ List(paragraph(IdentityCopy.timezonePrompt)),
      accept = {
        case (StepInput.Chosen(OtherKey), _) => Right(StepTransition.Next("timezone_custom"))
        case (StepInput.Chosen(key), _) if pickerZones.exists(_.getId == key) =>
          Right(StepTransition.Next("confirm", Map(TimezoneKey -> key, ErrorKey -> "", SuggestedKey -> "")))
        case _ => Left(IdentityCopy.invalidZone)
      }
    ),
    "timezone_custom" -> Step(
      id = "timezone_custom",
      kind = StepKind.Text,
      render = _ => List(paragraph(IdentityCopy.timezoneCustomPrompt)),
      accept = {
        case (StepInput.TextEntered(text), _) =>
          parseZone(text, clock.now()) match
            case Some(zone) =>
              Right(StepTransition.Next("confirm", Map(TimezoneKey -> zone.getId, ErrorKey -> "", SuggestedKey -> "")))
            // An invalid zone re-shows the picker with a note naming what was typed, and writes no row
            // (acceptance 3): the buttons of common choices come back after the first failure.
            case None => Right(StepTransition.Next("timezone", Map(ErrorKey -> IdentityCopy.zoneNotFound(text))))
        case _ => Left(IdentityCopy.invalidZone)
      }
    ),
    "confirm" -> Step(
      id = "confirm",
      kind = StepKind.choices(List("yes" -> Labels.Yes, "change" -> Labels.Change)),
      render = data =>
        val zone = ZoneId.of(data(TimezoneKey))
        val local = clock.now().atZone(zone)
        val suggested = data.get(SuggestedKey).filter(_.nonEmpty).map(_ => paragraph(IdentityCopy.timezoneSuggested))
        suggested.toList :+
          paragraph(WizardCopy.timezoneConfirm(f"${local.getHour}%02d:${local.getMinute}%02d", zone.getId))
      ,
      accept = {
        case (StepInput.Chosen("yes"), _)    => Right(StepTransition.Complete)
        case (StepInput.Chosen("change"), _) =>
          Right(StepTransition.Next("timezone", Map(ErrorKey -> "", SuggestedKey -> "")))
        case _ => Left(IdentityCopy.confirmHint)
      }
    )
  )

  private def complete(data: Map[String, String], ctx: FlowContext, readyControls: ReadyControls): Reply =
    ctx.principal.accountId match
      // Defensive: the identity gate refuses a second create before a session starts.
      case Some(_) =>
        Reply(followUps =
          List(outbound(IdentityCopy.alreadyLinked, s"account.create:linked:${ctx.event.eventId.uuid}", ctx))
        )
      case None =>
        val purpose = purposeOf(data)
        val region = regionOf(data)
        val attestedAt = Instant.parse(required(data, AttestedAtKey))
        val isDiscreet = required(data, DiscreetKey) == HideKey
        val taps = ConsentTaps(Instant.parse(data(AgreedAtKey)), Instant.parse(data(ConfirmedAtKey)))
        val notice = ConsentNotice(ConsentCopy.NoticeVersion, ConsentCopy.statement(purpose), ConsentCopy.Locale)
        // The account dates from the confirming tap: the account and its consent are one record.
        val accountId = ctx.tx.accounts.createAccount(ctx.principal.identityId, data(TimezoneKey), taps.confirmedAt)
        // BUX-LANG-02: the language onboarding ran in becomes the account's own choice, so that reminders sent without
        // an inbound event, and later events from a client with another language, keep it. The region is saved
        // before the ledger rows, which record it (PRODUCT_SPEC R-IDC-8).
        val settings =
          AccountSettings.Default.copy(locale = Some(Lang.current.code), isDiscreet = isDiscreet, region = Some(region))
        ctx.tx.accounts.saveSettings(accountId.uuid, settings, taps.confirmedAt)
        ctx.tx.auditLog.record(SettingsAudit.changed(accountId.uuid, AuditChannel.Bot, OnboardingFields))
        val attestation = ConsentNotice(ConsentCopy.NoticeVersion, IdentityCopy.ageStatement, ConsentCopy.Locale)
        ctx.tx.consents.attest(accountId.uuid, attestation, attestedAt)
        ctx.tx.consents.grant(accountId.uuid, purpose, notice, taps)
        val date = ConsentCopy.dateOf(taps.confirmedAt, ZoneId.of(data(TimezoneKey)))
        val done = outbound(IdentityCopy.accountCreated, s"account.create:done:${ctx.event.eventId.uuid}", ctx)
        val controls =
          if purpose == ConsentPurpose.Medication then readyControls(ctx.tx, ctx.event.chat, accountId.uuid) else Nil
        val ready =
          if controls.isEmpty then done
          else done.copy(body = List(paragraph(IdentityCopy.accountReadyMedication)), blocks = controls)
        Reply(
          followUps = List(
            outbound(ConsentCopy.receipt(purpose, date), s"account.create:receipt:${ctx.event.eventId.uuid}", ctx),
            ready
          ),
          domainEvents = List(Event.AccountCreated(accountId, ctx.principal.identityId, ctx.event.vendor))
        )

  /** The settings onboarding sets, audited by their codes (never their values) when the account is created. */
  private val OnboardingFields = List("locale", "discreet", "region")

  private def outbound(text: String, dedupeKey: String, ctx: FlowContext): OutboundMessage =
    OutboundMessage(
      body = List(paragraph(text)),
      dedupeKey = dedupeKey,
      correlationId = s"${ctx.event.vendor}:${ctx.event.vendorEventId}"
    )
end AccountCreateFlow
