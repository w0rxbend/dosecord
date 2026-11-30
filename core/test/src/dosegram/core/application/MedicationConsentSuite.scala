package dosegram.core.application

import dosegram.contracts.*
import dosegram.core.application.MedicationWizardRig.Profile
import dosegram.core.chat.ActionRegistry
import dosegram.core.chat.CallbackMode
import dosegram.core.domain.CancelReason
import dosegram.core.domain.OccurrenceStatus
import dosegram.core.domain.Region
import dosegram.core.domain.Rule
import dosegram.core.domain.SlotGroup
import dosegram.core.domain.copy.ConsentCopy
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Labels
import dosegram.core.domain.copy.MenuCopy
import dosegram.core.domain.copy.WizardCopy
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ScheduleStatus
import dosegram.core.scheduling.Materialiser

import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** PRODUCT_SPEC R-IDC-3, R-IDC-8, R-IDC-9 and R-IDC-10 and BOT_UX BUX-CONS-03 for the medication domain in chat, on
  * the product composition over the in-memory ports: consent is captured at onboarding before the account exists, a
  * medication command or button without the consent answers with the consent prompt and records nothing, and a
  * withdrawal stops the reminders at once.
  */
class MedicationConsentSuite extends munit.FunSuite:

  private val kyiv = ZoneId.of("Europe/Kyiv")
  private val everyDay = Rule.FixedTimes(List(SlotGroup(Weekday.values.toList, List(HhMm.unsafe("09:00")))))
  private val statement = ConsentCopy.statement(ConsentPurpose.Medication)

  private def withRig(test: MedicationWizardRig => Unit): Unit =
    ox.supervised(test(MedicationWizardRig(Profile.Telegram)))

  private def token(action: String, subject: UUID): String =
    MedicationWizardRig.codec.encode(CallbackMode.Direct, ActionRegistry.byName(action).get, subject, 0).wire

  private def onboard(rig: MedicationWizardRig, domain: String, names: String = IdentityCopy.ShowNames): Unit =
    rig.command("start")
    rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult)
    rig.tapLabel("Where do you live", "Ukraine")
    rig.tapLabel("Before you choose", domain)
    rig.tapLabel("I agree that", ConsentCopy.Agree)
    rig.tapLabel("Please confirm", ConsentCopy.Confirm)
    rig.tapLabel("Should reminders", names)
    rig.tapLabel("Pick your timezone", "UTC+03:00 — Europe/Kyiv")

  /** The first card of onboarding: the welcome and the age question (BOT_UX steps W and A). */
  private def firstCard: String = s"${IdentityCopy.welcome}\n\n${IdentityCopy.ageQuestion}"

  /** Nothing about the person is left: no account, no ledger row and no set-up session (BUX-ONB-04). */
  private def storesNothing(rig: MedicationWizardRig): Unit =
    assertEquals(rig.uow.accounts.all, Nil)
    assertEquals(rig.uow.consents.events.toList, Nil)
    assertEquals(rig.uow.sessions.all, Nil)

  // ---------- Onboarding ----------

  test("onboarding stores nothing about the person until the flow completes, then the account with its consent"):
    withRig: rig =>
      val welcome = rig.command("start")
      assertEquals(welcome.take(1), List(firstCard), "the first card")
      assertEquals(rig.lastChoiceMap("Dosegram is for adults").map(_.label).take(2), List("I am 18 or older", "I am under 18"))
      rig.clock.at = rig.clock.at.plusSeconds(10)
      val attestedAt = rig.clock.at
      assertEquals(rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult).take(1), List(IdentityCopy.regionQuestion))
      assertEquals(rig.lastChoiceMap("Where do you live").map(_.label).take(3), List("EU or EEA", "Ukraine", "Other"))
      val notice = rig.tapLabel("Where do you live", "Ukraine")
      assert(notice.exists(_.contains("This is health data")), s"the notice card: $notice")
      assertEquals(rig.lastChoiceMap("Before you choose").map(_.label).take(3), List("Medication", "Water", "Mood"))
      assertEquals(rig.tapLabel("Before you choose", "Medication").take(1), List(statement))
      rig.clock.at = rig.clock.at.plusSeconds(40)
      val stageTwo = rig.tapLabel("I agree that", ConsentCopy.Agree)
      assertEquals(stageTwo.take(1), List(ConsentCopy.confirmation(ConsentPurpose.Medication)))
      rig.clock.at = rig.clock.at.plusSeconds(5)
      assertEquals(rig.tapLabel("Please confirm", ConsentCopy.Confirm).take(1), List(IdentityCopy.discreetQuestion))
      assertEquals(rig.lastChoiceMap("Should reminders").map(_.label).take(2), List("Show names", "Hide names"))
      rig.tapLabel("Should reminders", IdentityCopy.HideNames)
      rig.tapLabel("Pick your timezone", "UTC+03:00 — Europe/Kyiv")
      assertEquals(rig.uow.accounts.all, Nil, "no account before the last step")
      assertEquals(rig.uow.consents.events.toList, Nil, "no ledger row before the account")

      val done = rig.tapLabel("It is", "Yes")
      assert(done.exists(_.startsWith("Consent recorded on 21 Sep 2026: medication records.")), s"the receipt: $done")
      assertEquals(rig.uow.accounts.all.size, 1)
      val (purpose, recorded, taps) = rig.uow.consents.grants.toList.head
      assertEquals(purpose, ConsentPurpose.Medication)
      assertEquals((recorded.locale, recorded.policyVersion, recorded.statement), ("en", ConsentCopy.NoticeVersion, statement))
      assertEquals(Duration.between(taps.agreedAt, taps.confirmedAt), Duration.ofSeconds(5), "both tap times are kept")
      // ROADMAP G2.8: the attestation is a ledger event of its own, before the grant, at the time of its tap; the
      // region and the discreet choice are the account's settings.
      assertEquals(rig.uow.consents.events.toList, List("attestation:attested", "medication:granted"))
      val (attested, attestation, at) = rig.uow.consents.attestations.toList.head
      assertEquals(attested, rig.uow.accounts.all.head.accountId)
      assertEquals((attestation.statement, attestation.locale, at), (IdentityCopy.ageStatement, "en", attestedAt))
      val settings = rig.uow.accounts.settingsOf(attested).get
      assertEquals((settings.region, settings.isDiscreet), (Some(Region.Ua), true))

  test("onboarding asks consent for the chosen domain only; medication then opens with its own consent"):
    withRig: rig =>
      onboard(rig, "Water")
      rig.tapLabel("It is", "Yes")
      assertEquals(rig.uow.consents.events.toList, List("attestation:attested", "hydration:granted"))
      assertEquals(rig.uow.accounts.settingsOf(rig.uow.accounts.all.head.accountId).map(_.isDiscreet), Some(false))

      assertEquals(rig.command("meds"), List(statement), "the command answers with the consent prompt")
      rig.tapLabel("I agree that", ConsentCopy.Agree)
      val opened = rig.tapLabel("Please confirm", ConsentCopy.Confirm)
      assert(opened.exists(_.startsWith("Consent recorded on")), s"the receipt: $opened")
      assert(rig.lastChoiceMap("Medications").exists(_.label == "Add medication"), "the screen that was asked for opens")
      assertEquals(rig.uow.consents.events.toList, List("attestation:attested", "hydration:granted", "medication:granted"))

  test("an abandoned onboarding leaves no account and no consent"):
    withRig: rig =>
      rig.command("start")
      rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult)
      rig.tapLabel("Where do you live", "Ukraine")
      rig.tapLabel("Before you choose", "Medication")
      rig.tapLabel("I agree that", ConsentCopy.Agree)
      rig.tapLabel("Please confirm", ConsentCopy.Confirm)
      rig.line("/cancel")
      storesNothing(rig)

  test("\"I am under 18\" ends onboarding at once, says nothing was stored, and stores nothing (BUX-ONB-04)"):
    withRig: rig =>
      rig.command("start")
      assertEquals(rig.tapLabel("Dosegram is for adults", IdentityCopy.Minor).take(1), List(IdentityCopy.under18))
      storesNothing(rig)
      // The next /start begins at the first card again.
      assertEquals(rig.command("start").take(1), List(firstCard))

  test("a region the region list does not enable ends onboarding and stores nothing (AC-IDC-15)"):
    ox.supervised:
      val rig = MedicationWizardRig(Profile.Telegram, regions = Set(Region.Ua))
      rig.command("start")
      rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult)
      assertEquals(rig.tapLabel("Where do you live", "Other").take(1), List(IdentityCopy.regionClosed))
      storesNothing(rig)
      rig.command("start")
      rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult)
      assertEquals(rig.tapLabel("Where do you live", "EU or EEA").take(1), List(IdentityCopy.regionClosed))
      storesNothing(rig)
      rig.command("start")
      rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult)
      assert(rig.tapLabel("Where do you live", "Ukraine").exists(_.contains("This is health data")), "Ukraine goes on")

  test("Back from the region returns to the age question, and Back from the discreet choice to the consent"):
    withRig: rig =>
      rig.command("start")
      rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult)
      assertEquals(rig.lastChoiceMap("Where do you live").map(_.label).takeRight(2), List("Back", "Cancel"))
      assertEquals(rig.tapLabel("Where do you live", "Back").take(1), List(firstCard))
      assertEquals(rig.lastChoiceMap("Dosegram is for adults").map(_.label).last, "Cancel")
      assert(!rig.lastChoiceMap("Dosegram is for adults").exists(_.label == "Back"), "the first card has no Back")
      rig.tapLabel("Dosegram is for adults", IdentityCopy.Adult)
      rig.tapLabel("Where do you live", "Ukraine")
      rig.tapLabel("Before you choose", "Medication")
      rig.tapLabel("I agree that", ConsentCopy.Agree)
      rig.tapLabel("Please confirm", ConsentCopy.Confirm)
      assertEquals(rig.tapLabel("Should reminders", "Back").take(1), List(ConsentCopy.confirmation(ConsentPurpose.Medication)))
      assertEquals(rig.uow.accounts.all, Nil)

  // ---------- The gate (R-IDC-9) ----------

  test("without the consent every medication command answers with the consent prompt and records nothing"):
    withRig: rig =>
      rig.seedAccount(consents = Nil)
      List("/today", "/meds", "/history", "/taken", "/skip", "/snooze 10", "/log vitamin d").foreach: input =>
        assertEquals(rig.line(input), List(statement), input)
      assertEquals(rig.uow.medications.all, Nil)
      assertEquals(rig.uow.occurrences.all, Nil)
      assertEquals(rig.uow.doseActions.all, Nil)

  test("without the consent the medication entries of the menu and a dose button answer with the consent prompt"):
    withRig: rig =>
      val account = rig.seedAccount()
      val created = rig.seedSchedule(account, "Vitamin D", everyDay, kyiv)
      val dose = rig.seedOccurrence(created.scheduleId, 0, LocalTime.of(2, 0), "extra")
      rig.uow.consents.withdraw(account, ConsentPurpose.Medication, rig.clock.now())

      rig.command("menu")
      assertEquals(rig.tapLabel(MenuCopy.mainPrompt, "Medications"), List(statement))
      rig.command("menu")
      assertEquals(rig.tapLabel(MenuCopy.mainPrompt, "Today"), List(statement))
      assertEquals(rig.tap(token("dose.taken", dose)), List(statement), "a button of an old reminder")
      assertEquals(rig.tap(token("dose.log", created.medicationId)), List(statement))
      assertEquals(rig.uow.occurrences.all.find(_.id == dose).map(_.status), Some(OccurrenceStatus.Pending))
      assertEquals(rig.uow.doseActions.all.count(_.occurrenceId == dose), 0, "nothing was recorded")

  test("an add-medication wizard that finishes after the withdrawal saves nothing and says so"):
    withRig: rig =>
      val account = rig.seedAccount()
      rig.startWizardTelegram()
      rig.uow.consents.withdraw(account, ConsentPurpose.Medication, rig.clock.now())
      rig.tapLabel(WizardCopy.daysPrompt, WizardCopy.everyDay)
      val answer = rig.tapLabel("every day 09:00", Labels.Create)
      assertEquals(answer, List(ConsentCopy.medicationOff))
      assertEquals(rig.uow.medications.all, Nil)
      assertEquals(rig.uow.schedules.all, Nil)

  // ---------- Withdrawal (R-IDC-10) ----------

  test("withdrawing pauses every schedule and cancels every open dose, and the text says exactly that"):
    withRig: rig =>
      val account = rig.seedAccount()
      val created = rig.seedSchedule(account, "Vitamin D", everyDay, kyiv)
      val due = rig.seedOccurrence(created.scheduleId, 0, LocalTime.of(2, 0), "extra")
      assertEquals(rig.tickLoop(), 1, "the 02:00 dose is due at 03:00 local time")
      assert(rig.uow.occurrences.all.exists(_.status == OccurrenceStatus.Pending), "later doses are ahead")

      rig.command("privacy")
      val withdrawn = rig.tapLabel("Medication records", ConsentCopy.withdrawLabel(ConsentPurpose.Medication))
      assertEquals(withdrawn, List(ConsentCopy.withdrawn(ConsentPurpose.Medication)))
      assert(withdrawn.head.contains("every schedule is paused and every open dose is cancelled"), withdrawn.head)

      assertEquals(rig.uow.schedules.all.map(_.status), List(ScheduleStatus.Paused))
      val rows = rig.uow.occurrences.all
      assertEquals(rows.map(_.status).distinct, List(OccurrenceStatus.Cancelled), "no dose stays open")
      assertEquals(rows.find(_.id == due).flatMap(_.cancelReason), Some(CancelReason.ConsentWithdrawn))
      assertEquals(rig.uow.doseActions.all.count(_.newStatus == OccurrenceStatus.Cancelled), rows.size)

      // Nothing is scheduled while the consent is off (R-IDC-9): no new dose, no reminder.
      rig.clock.at = rig.clock.at.plus(Duration.ofDays(3))
      Materialiser(rig.uow, rig.clock).runOnce()
      assertEquals(rig.tickLoop(), 0)
      assertEquals(rig.uow.occurrences.all.size, rows.size, "the materialiser adds no dose to a paused schedule")
      assertEquals(rig.command("today"), List(statement), "the records are not shown")

  test("a new consent leaves the schedules paused until the user resumes them"):
    withRig: rig =>
      val account = rig.seedAccount()
      rig.seedSchedule(account, "Vitamin D", everyDay, kyiv)
      rig.command("privacy")
      rig.tapLabel("Medication records", ConsentCopy.withdrawLabel(ConsentPurpose.Medication))
      rig.command("meds")
      rig.tapLabel("I agree that", ConsentCopy.Agree)
      rig.tapLabel("Please confirm", ConsentCopy.Confirm)
      assertEquals(rig.uow.schedules.all.map(_.status), List(ScheduleStatus.Paused))
      assert(rig.lastChoiceMap("Medications").exists(_.label.startsWith("Resume")), "the menu offers Resume")
