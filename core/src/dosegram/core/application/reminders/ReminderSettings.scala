package dosegram.core.application.reminders

import dosegram.core.application.settings.AccountSettingsEdits
import dosegram.core.domain.OccurrenceStatus
import dosegram.core.domain.QuietHours
import dosegram.core.domain.reminders.Anchor
import dosegram.core.domain.reminders.DayAnchors
import dosegram.core.domain.reminders.DayProfile
import dosegram.core.domain.reminders.NudgeSlot
import dosegram.core.domain.reminders.NudgeSlots
import dosegram.core.domain.reminders.PromptKind
import dosegram.core.domain.reminders.PromptPreset
import dosegram.core.domain.reminders.PromptPresets
import dosegram.core.ports.AccountSettings
import dosegram.core.ports.AuditChannel
import dosegram.core.ports.Clock
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.IdSource
import dosegram.core.ports.PromptSchedule
import dosegram.core.ports.ReminderAudit
import dosegram.core.ports.ScheduleStatus
import dosegram.core.ports.Tx

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Why a reminder setting changed nothing. */
enum ReminderRefusal:
  /** The prompt's domain has no consent: a plan is not stored before it (PRODUCT_SPEC R-IDC-9). */
  case ConsentMissing
  case NotWired
  case UnknownAccount
  case InvalidProfile(reason: String)

  /** A morning summary time inside the quiet hours, when the summary is never sent (supervisor decision, 2026-11-28).
    */
  case InQuietHours(quiet: QuietHours)

/** One prompt kind as the hub lists it: its plan, if any, and the next time it falls due. */
final case class HubLine(kind: PromptKind, plan: Option[PromptSchedule], next: Option[Instant])

/** What `/reminders` and the Reminders screen show. */
final case class HubView(
    zone: ZoneId,
    profile: DayProfile,
    lines: List[HubLine],
    medicationSchedules: Int,
    pausedUntil: Option[Instant]
)

/** One reminder of a day as the timeline shows it: a prompt of a plan, or a medication reminder (`kind` absent). The
  * medication name is never part of it.
  */
final case class TimelineItem(at: Instant, kind: Option[PromptKind], presetId: Option[String])

/** The settings use cases of the prompts (ADR-023): the day profile, the preset catalogue with its preview, turning a
  * plan on and off, and the pauses. They run on the caller's transaction, like the tracking use cases. They are the one
  * writer of the chat and the Mini App: a write that changed something records one `audit_log` row of codes on the
  * channel it came from, and a repeated write changes nothing and records nothing.
  */
final class ReminderSettings(clock: Clock, ids: IdSource):

  import ReminderSettings.*

  private val edits = AccountSettingsEdits(clock)

  def zone(tx: Tx, accountId: UUID): ZoneId = ZoneId.of(tx.accounts.timezoneOf(accountId).getOrElse("UTC"))

  /** The stored anchors with the account's quiet hours, or the defaults of each part the user never set. */
  def profile(tx: Tx, accountId: UUID): DayProfile =
    val anchors = tx.reminders.dayProfiles.anchors(accountId).getOrElse(DayAnchors.of(DayProfile.Default))
    anchors.withQuiet(quietOf(tx, accountId))

  def hub(tx: Tx, accountId: UUID): HubView =
    val now = clock.now()
    val zone = this.zone(tx, accountId)
    val profile = this.profile(tx, accountId)
    val plans = tx.reminders.prompts.schedules(accountId).filter(_.enabled).map(p => p.kind -> p).toMap
    val lines = PromptPresets.wired.toList
      .sortBy(_.ordinal)
      .map: kind =>
        val plan = plans.get(kind)
        // Without the domain's consent every slot is suppressed: no next time is promised.
        val next = plan.filter(p => consented(tx, accountId, p.kind)).flatMap(p => nextSlot(p, profile, zone, now))
        HubLine(kind, plan, next)
    HubView(zone, profile, lines, medicationSchedules(tx, accountId), activePause(tx, accountId, now))

  /** The next `limit` times a preset would fall due with the user's current day: shown before the preset is saved. */
  def preview(tx: Tx, accountId: UUID, preset: PromptPreset, limit: Int = 5): List[NudgeSlot] =
    NudgeSlots.upcoming(preset.plan, profile(tx, accountId), zone(tx, accountId), seedOf(accountId), clock.now(), limit)

  /** Turns the preset's plan on, replacing the plan of its kind. Slots before now are never decided for it. The plan
    * that is already on, unpaused, is kept as it is.
    */
  def apply(
      tx: Tx,
      accountId: UUID,
      preset: PromptPreset,
      channel: AuditChannel
  ): Either[ReminderRefusal, PromptSchedule] =
    if !PromptPresets.wired(preset.kind) then Left(ReminderRefusal.NotWired)
    else if !consented(tx, accountId, preset.kind) then Left(ReminderRefusal.ConsentMissing)
    else
      val existing = tx.reminders.prompts.schedule(accountId, preset.kind)
      existing.filter(isOn(_, preset)) match
        case Some(same) => Right(same)
        case None       =>
          audit(tx, accountId, channel, "turn_on", preset.kind)
          Right(save(tx, accountId, preset, existing))

  private def isOn(plan: PromptSchedule, preset: PromptPreset): Boolean =
    plan.enabled && plan.presetId == preset.id && plan.plan == preset.plan && plan.pausedUntil.isEmpty

  private def save(tx: Tx, accountId: UUID, preset: PromptPreset, existing: Option[PromptSchedule]): PromptSchedule =
    val now = clock.now()
    val schedule = PromptSchedule(
      id = existing.fold(ids.next(now))(_.id),
      accountId = accountId,
      kind = preset.kind,
      presetId = preset.id,
      plan = preset.plan,
      ownCap = preset.ownCap,
      enabled = true,
      sound = existing.exists(_.sound),
      pausedUntil = None,
      activeFrom = now
    )
    tx.reminders.prompts.save(schedule, now)

  /** Turns the morning summary on at `time`, typed in `/reminders` or picked in `/settings`. A time inside the quiet
    * hours is refused, because a summary that falls in them is skipped that day (VISUALS section 10.2), so it would
    * never come.
    */
  def applyMorningSummary(
      tx: Tx,
      accountId: UUID,
      time: LocalTime,
      channel: AuditChannel
  ): Either[ReminderRefusal, PromptSchedule] =
    val quiet = profile(tx, accountId).quiet
    if quiet.contains(time) then Left(ReminderRefusal.InQuietHours(quiet))
    else apply(tx, accountId, PromptPresets.morningSummaryAt(time), channel)

  /** Records that a report was offered (ROADMAP conflict X-19): its plan exists, off, so it is never offered again and
    * stays off until the user turns it on.
    */
  def markOffered(tx: Tx, accountId: UUID, preset: PromptPreset): PromptSchedule =
    val now = clock.now()
    val schedule = PromptSchedule(
      id = ids.next(now),
      accountId = accountId,
      kind = preset.kind,
      presetId = preset.id,
      plan = preset.plan,
      ownCap = preset.ownCap,
      enabled = false,
      sound = false,
      pausedUntil = None,
      activeFrom = now
    )
    tx.reminders.prompts.save(schedule, now)

  /** Turns a plan that was switched off back on as it was, from now on (Resume of VA-PS-06). */
  def resume(tx: Tx, accountId: UUID, kind: PromptKind, channel: AuditChannel): Option[PromptSchedule] =
    tx.reminders.prompts
      .schedule(accountId, kind)
      .map: plan =>
        audit(tx, accountId, channel, "turn_on", kind)
        tx.reminders.prompts.save(plan.copy(enabled = true, activeFrom = clock.now()), clock.now())

  /** True when a plan was on and is off now; a plan already off is left and records nothing. */
  def turnOff(tx: Tx, accountId: UUID, kind: PromptKind, channel: AuditChannel): Boolean =
    val changed = tx.reminders.prompts.schedule(accountId, kind).exists(_.enabled) &&
      tx.reminders.prompts.setEnabled(accountId, kind, enabled = false, clock.now())
    if changed then audit(tx, accountId, channel, "turn_off", kind)
    changed

  /** Pauses every prompt for `hours`, or resumes them with `None`. Medication reminders are not affected. A resume
    * without a pause changes nothing and records nothing.
    */
  def pauseAll(tx: Tx, accountId: UUID, hours: Option[Int], channel: AuditChannel): Option[Instant] =
    val now = clock.now()
    val until = hours.map(h => now.plus(Duration.ofHours(h.toLong)))
    val changed = hours.isDefined || activePause(tx, accountId, now).isDefined
    tx.reminders.dayProfiles.pauseAll(accountId, until, DayAnchors.of(DayProfile.Default), now)
    if changed then
      tx.auditLog.record(ReminderAudit.changed(accountId, channel, if hours.isDefined then "pause" else "resume", Nil))
    until

  def setAnchor(tx: Tx, accountId: UUID, anchor: Anchor, time: LocalTime): Either[ReminderRefusal, DayProfile] =
    saved(tx, accountId)(profile(tx, accountId).withAnchor(anchor, time))

  def setWork(
      tx: Tx,
      accountId: UUID,
      days: Set[DayOfWeek],
      start: LocalTime,
      end: LocalTime
  ): Either[ReminderRefusal, DayProfile] =
    saved(tx, accountId)(profile(tx, accountId).workHours(days, start, end))

  /** Replaces the whole day: the anchors, the work hours and the quiet hours (the editor of the Mini App). */
  def saveProfile(
      tx: Tx,
      accountId: UUID,
      profile: DayProfile,
      channel: AuditChannel
  ): Either[ReminderRefusal, DayProfile] =
    setQuiet(tx, accountId, profile.quiet, channel).flatMap(_ => saved(tx, accountId)(Right(profile)))

  /** Quiet hours as the account settings' writer stores and audits them (BOT_UX BUX-SET-08). Hours the prompts already
    * use are left as they are, so the default an account never set stays unset. Equal ends turn them off.
    */
  def setQuiet(tx: Tx, accountId: UUID, quiet: QuietHours, channel: AuditChannel): Either[ReminderRefusal, DayProfile] =
    if quietOf(tx, accountId) == quiet && tx.accounts.settingsOf(accountId).isDefined then Right(profile(tx, accountId))
    else
      edits
        .save(tx, accountId, channel)(_.copy(quietHours = Some(quiet)))
        .toRight(ReminderRefusal.UnknownAccount)
        .map(_ => profile(tx, accountId))

  /** The prompts of `kind` wait until `until`: "Snooze 1 h" and "Pause for today" on a prompt. */
  def pauseKind(tx: Tx, scheduleId: UUID, until: Instant): Unit =
    tx.reminders.prompts.pause(scheduleId, Some(until), clock.now())

  /** Every reminder a local day holds with the plans as they are: the prompt slots outside quiet hours of the plans
    * whose domain has its consent, and the dose reminders of the materialised schedules when the medication consent is
    * given. In time order.
    */
  def timeline(tx: Tx, accountId: UUID, date: LocalDate): List[TimelineItem] =
    val zone = this.zone(tx, accountId)
    val profile = this.profile(tx, accountId)
    val prompts = for
      plan <- tx.reminders.prompts.schedules(accountId)
      if plan.enabled && PromptPresets.wired(plan.kind) && consented(tx, accountId, plan.kind)
      slot <- NudgeSlots.on(plan.plan, profile, date, zone, seedOf(accountId))
      if !profile.quiet.contains(slot.local.toLocalTime)
    yield TimelineItem(slot.at, Some(plan.kind), Some(plan.presetId))
    val doses =
      if !tx.consents.isGranted(accountId, ConsentPurpose.Medication) then Nil
      else
        tx.occurrences
          .listForAccountBetween(accountId, date, date)
          .filter(o => o.scheduleId.isDefined && o.status != OccurrenceStatus.Cancelled)
          .map(o => TimelineItem(o.scheduledFor, None, None))
    (prompts ++ doses).sortBy(_.at)

  /** The start of the next local day: the end of "Pause for today". */
  def endOfToday(zone: ZoneId): Instant =
    clock.now().atZone(zone).toLocalDate.plusDays(1).atStartOfDay(zone).toInstant

  def consented(tx: Tx, accountId: UUID, kind: PromptKind): Boolean =
    kind.consent.flatMap(ConsentPurpose.ofId).forall(tx.consents.isGranted(accountId, _))

  private def saved(tx: Tx, accountId: UUID)(changed: Either[String, DayProfile]): Either[ReminderRefusal, DayProfile] =
    changed match
      case Left(reason)   => Left(ReminderRefusal.InvalidProfile(reason))
      case Right(profile) =>
        tx.reminders.dayProfiles.save(accountId, DayAnchors.of(profile), clock.now())
        Right(profile)

  private def audit(tx: Tx, accountId: UUID, channel: AuditChannel, action: String, kind: PromptKind): Unit =
    tx.auditLog.record(ReminderAudit.changed(accountId, channel, action, List(kind.id)))

  private def quietOf(tx: Tx, accountId: UUID): QuietHours =
    tx.accounts.settingsOf(accountId).getOrElse(AccountSettings.Default).quietHours.getOrElse(DayProfile.DefaultQuiet)

  private def activePause(tx: Tx, accountId: UUID, now: Instant): Option[Instant] =
    tx.reminders.dayProfiles.pausedUntil(accountId).filter(_.isAfter(now))

  private def medicationSchedules(tx: Tx, accountId: UUID): Int =
    tx.medications
      .listForAccount(accountId)
      .flatMap(m => tx.schedules.listForMedication(m.id))
      .count(_.status == ScheduleStatus.Active)

object ReminderSettings:

  /** The seed of a plan's random moments: stable per account, so a preview shows the times that will be used. */
  def seedOf(accountId: UUID): Long = accountId.getMostSignificantBits ^ accountId.getLeastSignificantBits

  def nextSlot(plan: PromptSchedule, profile: DayProfile, zone: ZoneId, now: Instant): Option[Instant] =
    val after = if plan.pausedUntil.exists(_.isAfter(now)) then plan.pausedUntil.get else now
    NudgeSlots.upcoming(plan.plan, profile, zone, seedOf(plan.accountId), after, limit = 1).headOption.map(_.at)
