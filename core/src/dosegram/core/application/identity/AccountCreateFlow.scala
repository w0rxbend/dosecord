package dosegram.core.application.identity

import dosegram.contracts.*
import dosegram.core.chat.Flow
import dosegram.core.chat.FlowContext
import dosegram.core.chat.Step
import dosegram.core.chat.StepInput
import dosegram.core.chat.StepKind
import dosegram.core.chat.StepTransition
import dosegram.core.chat.WizardEngine
import dosegram.core.domain.Region
import dosegram.core.domain.copy.ConsentCopy
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Labels
import dosegram.core.domain.copy.Lang
import dosegram.core.domain.copy.OnboardingCopy
import dosegram.core.domain.copy.WizardCopy
import dosegram.core.domain.input.ZoneText
import dosegram.core.ports.AccountSettings
import dosegram.core.ports.Clock
import dosegram.core.ports.ConsentNotice
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ConsentTaps

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** The account-create flow (ROADMAP M0.12d and G2.8; BOT_UX section 5.3): `ConversationStarted` / `/start` run it. The
  * adult attestation comes first ("I am under 18" ends set-up and stores nothing), then the region from the offered
  * list (a region the deployment does not serve ends set-up the same way, AC-IDC-15). The notice card names what is
  * stored and offers the domains; the two consent stages follow for the one domain the user chose (BUX-CONS-03), then
  * the forced discreet choice with no default (BUX-DISC-01), and only then the timezone — a `ChoiceSet(select)` of
  * zones grouped by current offset with "Other" leading to text entry, confirmed with the live echo "It is 14:32 for
  * you now, right? [Yes][Change]" (R10). The handle is generated and the display name left NULL (both editable later,
  * never the vendor nickname, K8). Link and Restore are absent until M4.1/M5.3 — not hidden menu entries, no "available
  * later" copy.
  *
  * Until the flow completes, the wizard session is the only row about the person (PRODUCT_SPEC R-IDC-3): it holds the
  * step, the attestation instant, the region, the chosen domain, the two tap times and the discreet choice, and it is
  * deleted 24 hours after the last interaction (BOT_UX step W). Completing the flow inserts `users` with its region and
  * discreet setting, links `platform_identities`, inserts the `delivery_channels` row and records the attestation and
  * the consent with both tap times in the mediator's transaction, so no account exists without its consent. It answers
  * with the consent receipt, a message of its own (BUX-ONB-01), and with `dosegram.identity.account_created.v1` on the
  * reply.
  */
object AccountCreateFlow:

  val Id = "account.create"

  private val OtherKey = "tz.other"

  // Session-data keys.
  private[identity] val TimezoneKey = "timezone"
  private val ErrorKey = "tz_error"
  private val PurposeKey = "consent_purpose"
  private val AgreedAtKey = "consent_agreed_at"
  private val ConfirmedAtKey = "consent_confirmed_at"
  private val AttestedAtKey = "attested_at"
  private val RegionKey = "region"
  private val DiscreetKey = "discreet"

  // Step choice keys of the attestation, region and discreet steps.
  private val AdultKey = "adult"
  private val UnderAgeKey = "under_18"
  private val OtherRegionKey = "region.other"
  private val ShowNamesKey = "names.show"
  private val HideNamesKey = "names.hide"

  /** The set-up session is deleted 24 hours after the last interaction (PRODUCT_SPEC R-IDC-3, AC-IDC-1): it goes idle
    * after 23.5 hours, and the sweeper's 30-minute grace ends it at 24.
    */
  val SetupIdle: Duration = Duration.ofHours(24).minus(WizardEngine.GracePeriod)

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

  /** `regions` are the served regions (setting `ONBOARDING_REGIONS`); every region when a composition names none. */
  def flow(clock: Clock, regions: Set[Region] = Region.all): Flow = Flow(
    id = Id,
    firstStep = "age",
    steps = gateSteps(clock, regions) ++ consentSteps(clock) ++ discreetStep ++ timezonePickerSteps(clock, intro = Nil),
    onComplete = (data, ctx) => complete(data, ctx),
    idleAfter = Some(SetupIdle)
  )

  /** The adult attestation and the region (BOT_UX steps A and G): two equal choices with no preselection (BUX-ONB-05).
    * Neither is stored before the consent; a stop deletes the set-up session at once (BUX-ONB-04).
    */
  private def gateSteps(clock: Clock, regions: Set[Region]): Map[String, Step] = Map(
    "age" -> Step(
      id = "age",
      kind = StepKind.choices(List(AdultKey -> OnboardingCopy.adult, UnderAgeKey -> OnboardingCopy.underAge)),
      render = _ => OnboardingCopy.age.map(paragraph),
      accept = {
        case (StepInput.Chosen(AdultKey), _) =>
          Right(StepTransition.Next("region", Map(AttestedAtKey -> clock.now().toString)))
        case (StepInput.Chosen(UnderAgeKey), _) => Right(StepTransition.Stop(OnboardingCopy.underAgeStopped))
        case _                                  => Left(OnboardingCopy.chooseHint)
      }
    ),
    "region" -> Step(
      id = "region",
      // The offered list is the same everywhere; only the served regions continue.
      kind = StepKind.choices(
        Region.values.toList.map(region => region.code -> OnboardingCopy.regionLabel(region)) :+
          (OtherRegionKey -> OnboardingCopy.otherRegion)
      ),
      render = _ => List(paragraph(OnboardingCopy.region)),
      accept = {
        case (StepInput.Chosen(code), _) if Region.ofCode(code).exists(regions.contains) =>
          Right(StepTransition.Next("notice", Map(RegionKey -> code)))
        case (StepInput.Chosen(code), _) if code == OtherRegionKey || Region.ofCode(code).isDefined =>
          Right(StepTransition.Stop(OnboardingCopy.regionStopped))
        case _ => Left(OnboardingCopy.chooseHint)
      }
    )
  )

  /** The forced discreet choice after the consent (BOT_UX step D, BUX-DISC-01): two equal buttons, no default. */
  private def discreetStep: Map[String, Step] = Map(
    "discreet" -> Step(
      id = "discreet",
      kind = StepKind.choices(List(ShowNamesKey -> OnboardingCopy.showNames, HideNamesKey -> OnboardingCopy.hideNames)),
      render = _ => List(paragraph(OnboardingCopy.discreet)),
      accept = {
        case (StepInput.Chosen(ShowNamesKey), _) =>
          Right(StepTransition.Next("timezone", Map(DiscreetKey -> "false", ErrorKey -> "")))
        case (StepInput.Chosen(HideNamesKey), _) =>
          Right(StepTransition.Next("timezone", Map(DiscreetKey -> "true", ErrorKey -> "")))
        case _ => Left(OnboardingCopy.chooseHint)
      }
    )
  )

  private def purposeOf(data: Map[String, String]): ConsentPurpose =
    data
      .get(PurposeKey)
      .flatMap(ConsentPurpose.ofId)
      .getOrElse(throw IllegalStateException("the set-up session reached a consent step without a chosen domain"))

  /** Notice, stage 1 and stage 2 (BOT_UX section 5.5). Nothing is recorded here: each tap time goes into the session,
    * and the ledger row is written when the account is.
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
          Right(StepTransition.Next("consent_confirm", Map(AgreedAtKey -> clock.now().toString)))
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
          Right(StepTransition.Next("confirm", Map(TimezoneKey -> key, ErrorKey -> "")))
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
              Right(StepTransition.Next("confirm", Map(TimezoneKey -> zone.getId, ErrorKey -> "")))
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
        List(paragraph(WizardCopy.timezoneConfirm(f"${local.getHour}%02d:${local.getMinute}%02d", zone.getId)))
      ,
      accept = {
        case (StepInput.Chosen("yes"), _)    => Right(StepTransition.Complete)
        case (StepInput.Chosen("change"), _) => Right(StepTransition.Next("timezone", Map(ErrorKey -> "")))
        case _                               => Left(IdentityCopy.confirmHint)
      }
    )
  )

  private def complete(data: Map[String, String], ctx: FlowContext): Reply =
    ctx.principal.accountId match
      // Defensive: the identity gate refuses a second create before a session starts.
      case Some(_) =>
        Reply(followUps =
          List(outbound(IdentityCopy.alreadyLinked, s"account.create:linked:${ctx.event.eventId.uuid}", ctx))
        )
      case None =>
        val purpose = purposeOf(data)
        val taps = ConsentTaps(Instant.parse(data(AgreedAtKey)), Instant.parse(data(ConfirmedAtKey)))
        val notice = ConsentNotice(ConsentCopy.NoticeVersion, ConsentCopy.statement(purpose), ConsentCopy.Locale)
        // The account dates from the confirming tap: the account and its consent are one record.
        val accountId = ctx.tx.accounts.createAccount(ctx.principal.identityId, data(TimezoneKey), taps.confirmedAt)
        // BUX-LANG-02: the language onboarding ran in becomes the account's own choice, so that reminders sent without
        // an inbound event, and later events from a client with another language, keep it. The discreet choice of
        // step D is the account's setting (BUX-DISC-01).
        val settings = AccountSettings.Default.copy(
          locale = Some(Lang.current.code),
          isDiscreet = data.get(DiscreetKey).contains("true")
        )
        ctx.tx.accounts.saveSettings(accountId.uuid, settings, taps.confirmedAt)
        // The region first, so the ledger rows that follow carry it (R-IDC-8). A set-up session started before these
        // steps existed has neither key and creates the account without them.
        data
          .get(RegionKey)
          .flatMap(Region.ofCode)
          .foreach(ctx.tx.accounts.recordRegion(accountId.uuid, _, taps.confirmedAt))
        data
          .get(AttestedAtKey)
          .foreach(at => ctx.tx.consents.attest(accountId.uuid, ConsentCopy.NoticeVersion, Instant.parse(at)))
        ctx.tx.consents.grant(accountId.uuid, purpose, notice, taps)
        val date = ConsentCopy.dateOf(taps.confirmedAt, ZoneId.of(data(TimezoneKey)))
        Reply(
          followUps = List(
            outbound(ConsentCopy.receipt(purpose, date), s"account.create:receipt:${ctx.event.eventId.uuid}", ctx),
            outbound(IdentityCopy.accountCreated, s"account.create:done:${ctx.event.eventId.uuid}", ctx)
          ),
          domainEvents = List(Event.AccountCreated(accountId, ctx.principal.identityId, ctx.event.vendor))
        )

  private def outbound(text: String, dedupeKey: String, ctx: FlowContext): OutboundMessage =
    OutboundMessage(
      body = List(paragraph(text)),
      dedupeKey = dedupeKey,
      correlationId = s"${ctx.event.vendor}:${ctx.event.vendorEventId}"
    )
end AccountCreateFlow
