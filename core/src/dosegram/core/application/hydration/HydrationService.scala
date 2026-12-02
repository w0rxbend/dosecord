package dosegram.core.application.hydration

import dosegram.core.domain.EntryDay
import dosegram.core.domain.EntrySource
import dosegram.core.domain.VoidReason
import dosegram.core.domain.hydration.DrinkType
import dosegram.core.domain.hydration.GoalChange
import dosegram.core.domain.hydration.HydrationBounds
import dosegram.core.domain.hydration.HydrationEntry
import dosegram.core.domain.hydration.WaterAmount
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.HydrationDay
import dosegram.core.domain.insights.HydrationStats
import dosegram.core.domain.insights.LocalDays
import dosegram.core.ports.Clock
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.IdSource
import dosegram.core.ports.Tx

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** One request to record a drink. `clientKey` is the idempotency key of the creating request or the callback slot id:
  * the same key records at most once per account.
  */
final case class LogWater(
    accountId: UUID,
    amount: WaterAmount,
    day: EntryDay,
    source: EntrySource,
    clientKey: String,
    drink: DrinkType = DrinkType.Water
)

/** A correction of a recorded drink (PRODUCT_SPEC R-HYD-12): the amount and the time the user gave. The entry is
  * replaced by a new one that names it; `clientKey` makes the same request correct it once.
  */
final case class ChangeWater(
    accountId: UUID,
    entryId: UUID,
    amount: WaterAmount,
    at: Instant,
    source: EntrySource,
    clientKey: String
)

/** Why a hydration request changed nothing. None of these is a comment on the amount the user drinks. */
enum HydrationRefusal:
  /** No active `hydration` consent: nothing is stored and nothing is shown (PRODUCT_SPEC R-IDC-9). */
  case ConsentMissing
  case UnknownAccount
  case UnknownEntry

  /** The account already has `limit` entries on that local day (R-HYD-12). */
  case DailyLimitReached(limit: Int)
  case UndoWindowPassed

  /** A corrected time later than now. */
  case InFuture

  /** A goal outside `min` to `max` millilitres (R-HYD-2). */
  case GoalOutOfBounds(min: Int, max: Int)
  case PresetsInvalid

/** A local day of one account as the Today card shows it: `recorded` is absent on a day with no entry, and `goalMl` is
  * the user's own goal in force on that day, with or without an entry.
  */
final case class WaterDayView(date: LocalDate, zone: ZoneId, recorded: Option[HydrationDay], goalMl: Option[Int])

/** The outcome of [[HydrationService.log]]. `goalReachedNow` is true only for the entry that first takes the day's
  * total to the goal; `replayed` marks a repeated request that created nothing.
  */
final case class WaterLogged(entry: HydrationEntry, day: WaterDayView, goalReachedNow: Boolean, replayed: Boolean)

/** The outcome of an Undo or a delete: the day after it, and whether this call voided the entry. */
final case class WaterRemoved(day: WaterDayView, changed: Boolean)

/** The hydration use cases (PRODUCT_SPEC section 8.8; ROADMAP G5.3, G5.3b, G5.3c). The chat flows and the Mini App API
  * call these; every write and every read needs the `hydration` consent. The product stores what the user logged and
  * the user's own goal. It computes no goal and comments on no total.
  *
  * Every use case runs on the caller's transaction: in chat that is the transaction of the inbound event, so an entry
  * and its event commit together.
  */
final class HydrationService(clock: Clock, ids: IdSource):

  def log(tx: Tx, command: LogWater): Either[HydrationRefusal, WaterLogged] =
    consented(tx, command.accountId): zone =>
      tx.tracking.hydration.findByClientKey(command.accountId, command.clientKey) match
        case Some(existing) => Right(replay(tx, existing))
        case None           => record(tx, zone, command)

  /** Undo on the outcome message: voids the entry while it is younger than 15 minutes. A second Undo changes nothing.
    */
  def undo(tx: Tx, accountId: UUID, entryId: UUID): Either[HydrationRefusal, WaterRemoved] =
    remove(tx, EntryRef(accountId, entryId), VoidReason.Undone, Some(HydrationBounds.UndoWindow))

  /** Deletes an entry of any age (the entry list of the Mini App; "void of an entry of today" in chat). */
  def delete(tx: Tx, accountId: UUID, entryId: UUID): Either[HydrationRefusal, WaterRemoved] =
    remove(tx, EntryRef(accountId, entryId), VoidReason.Deleted, None)

  /** Replaces a live entry by a corrected copy: entries are immutable, so the old one is voided as superseded. The new
    * entry keeps the zone of the old one and lands on the local day of its own time.
    */
  def change(tx: Tx, command: ChangeWater): Either[HydrationRefusal, WaterLogged] =
    consented(tx, command.accountId): _ =>
      tx.tracking.hydration.findByClientKey(command.accountId, command.clientKey) match
        case Some(existing) => Right(replay(tx, existing))
        case None           =>
          tx.tracking.hydration.get(command.accountId, command.entryId).filter(_.isLive) match
            case None           => Left(HydrationRefusal.UnknownEntry)
            case Some(original) => supersede(tx, original, command)

  /** The Undo of a delete in the Mini App: an entry deleted less than 15 minutes ago comes back as a new entry with its
    * amount, time and source, which names the deleted one. An entry that is live, or already back, changes nothing.
    */
  def restore(tx: Tx, accountId: UUID, entryId: UUID, clientKey: String): Either[HydrationRefusal, WaterLogged] =
    consented(tx, accountId): _ =>
      val now = clock.now()
      tx.tracking.hydration.findByClientKey(accountId, clientKey) match
        case Some(existing) => Right(replay(tx, existing))
        case None           =>
          tx.tracking.hydration.get(accountId, entryId) match
            case Some(entry) if !entry.isLive && !tx.tracking.hydration.supersededBy(accountId, entryId) =>
              if entry.voidedAt.exists(at => Duration.between(at, now).compareTo(HydrationBounds.UndoWindow) > 0) then
                Left(HydrationRefusal.UndoWindowPassed)
              else
                val copy = entry.copy(
                  id = ids.next(now),
                  clientKey = Some(clientKey),
                  createdAt = now,
                  voidedAt = None,
                  supersedesId = Some(entry.id)
                )
                Right(stored(tx, copy))
            case _ => Left(HydrationRefusal.UnknownEntry)

  /** Sets the user's own goal from today on, or removes it with `None`. Past days keep their goal. */
  def setGoal(tx: Tx, accountId: UUID, targetMl: Option[Int]): Either[HydrationRefusal, WaterDayView] =
    if targetMl.exists(!HydrationBounds.isGoal(_)) then
      Left(HydrationRefusal.GoalOutOfBounds(HydrationBounds.MinGoalMl, HydrationBounds.MaxGoalMl))
    else
      consented(tx, accountId): zone =>
        val now = clock.now()
        val today = LocalDays.dateOf(now, zone)
        tx.tracking.hydration.setGoal(accountId, GoalChange(today, targetMl), now)
        Right(dayView(tx, accountId, today, zone))

  def day(tx: Tx, accountId: UUID, day: EntryDay): Either[HydrationRefusal, WaterDayView] =
    consented(tx, accountId): zone =>
      val (date, _) = day.resolve(clock.now(), zone)
      Right(dayView(tx, accountId, date, zone))

  /** Any local day of the account's calendar, for the day views and the history of the Mini App. */
  def dayOn(tx: Tx, accountId: UUID, date: LocalDate): Either[HydrationRefusal, WaterDayView] =
    consented(tx, accountId)(zone => Right(dayView(tx, accountId, date, zone)))

  /** The quick-add amounts: the user's own, or the defaults until the user sets them (R-HYD-3). */
  def presets(tx: Tx, accountId: UUID): Either[HydrationRefusal, List[Int]] =
    consented(tx, accountId): _ =>
      val own = tx.tracking.hydration.presets(accountId)
      Right(if own.isEmpty then HydrationBounds.DefaultPresetsMl else own)

  def setPresets(tx: Tx, accountId: UUID, amountsMl: List[Int]): Either[HydrationRefusal, List[Int]] =
    val valid =
      amountsMl.nonEmpty && amountsMl.size <= HydrationBounds.MaxPresets && amountsMl.forall(HydrationBounds.isEntry)
    if !valid then Left(HydrationRefusal.PresetsInvalid)
    else
      consented(tx, accountId): _ =>
        tx.tracking.hydration.replacePresets(accountId, amountsMl)
        Right(amountsMl)

  private def consented[A](tx: Tx, accountId: UUID)(
      f: ZoneId => Either[HydrationRefusal, A]
  ): Either[HydrationRefusal, A] =
    if !tx.consents.isGranted(accountId, ConsentPurpose.Hydration) then Left(HydrationRefusal.ConsentMissing)
    else
      tx.accounts.timezoneOf(accountId) match
        case Some(zone) => f(ZoneId.of(zone))
        case None       => Left(HydrationRefusal.UnknownAccount)

  private def record(tx: Tx, zone: ZoneId, command: LogWater): Either[HydrationRefusal, WaterLogged] =
    val now = clock.now()
    val (date, occurredAt) = command.day.resolve(now, zone)
    val before = dayView(tx, command.accountId, date, zone)
    if before.recorded.exists(_.entries >= HydrationBounds.MaxEntriesPerDay) then
      Left(HydrationRefusal.DailyLimitReached(HydrationBounds.MaxEntriesPerDay))
    else
      val entry = HydrationEntry(
        id = ids.next(now),
        accountId = command.accountId,
        occurredAt = occurredAt,
        localDate = date,
        zone = zone,
        amount = command.amount,
        source = command.source,
        clientKey = Some(command.clientKey),
        createdAt = now,
        voidedAt = None,
        drink = command.drink
      )
      if tx.tracking.hydration.insert(entry) then
        val after = dayView(tx, command.accountId, date, zone)
        val reachedNow = !before.recorded.exists(_.isGoalDay) && after.recorded.exists(_.isGoalDay)
        Right(WaterLogged(entry, after, goalReachedNow = reachedNow, replayed = false))
      else
        // A concurrent request with the same client key won the insert: answer with its entry.
        val winner = tx.tracking.hydration
          .findByClientKey(command.accountId, command.clientKey)
          .getOrElse(throw IllegalStateException(s"hydration entry ${entry.id} conflicted without a client-key twin"))
        Right(replay(tx, winner))

  private def supersede(tx: Tx, original: HydrationEntry, command: ChangeWater): Either[HydrationRefusal, WaterLogged] =
    val now = clock.now()
    val date = LocalDays.dateOf(command.at, original.zone)
    val others = tx.tracking.hydration.listLive(command.accountId, DateRange.single(date)).count(_.id != original.id)
    if command.at.isAfter(now.plus(HydrationBounds.FutureSkew)) then Left(HydrationRefusal.InFuture)
    else if others >= HydrationBounds.MaxEntriesPerDay then
      Left(HydrationRefusal.DailyLimitReached(HydrationBounds.MaxEntriesPerDay))
    // The void is the fence: of two concurrent corrections of one entry, only the one that voids it may replace it.
    else if !tx.tracking.hydration.void(command.accountId, original.id, VoidReason.Superseded, now) then
      Left(HydrationRefusal.UnknownEntry)
    else
      val amended = original.copy(
        id = ids.next(now),
        occurredAt = command.at,
        localDate = date,
        amount = command.amount,
        source = command.source,
        clientKey = Some(command.clientKey),
        createdAt = now,
        supersedesId = Some(original.id)
      )
      Right(stored(tx, amended))

  /** Inserts a corrected or restored entry; a concurrent request with the same client key answers with its entry. */
  private def stored(tx: Tx, entry: HydrationEntry): WaterLogged =
    if tx.tracking.hydration.insert(entry) then
      WaterLogged(entry, dayView(tx, entry.accountId, entry.localDate, entry.zone), goalReachedNow = false, false)
    else
      val winner = entry.clientKey
        .flatMap(tx.tracking.hydration.findByClientKey(entry.accountId, _))
        .getOrElse(throw IllegalStateException(s"hydration entry ${entry.id} conflicted without a client-key twin"))
      replay(tx, winner)

  private def replay(tx: Tx, existing: HydrationEntry): WaterLogged =
    val day = dayView(tx, existing.accountId, existing.localDate, existing.zone)
    WaterLogged(existing, day, goalReachedNow = false, replayed = true)

  private def remove(
      tx: Tx,
      ref: EntryRef,
      reason: VoidReason,
      window: Option[Duration]
  ): Either[HydrationRefusal, WaterRemoved] =
    val EntryRef(accountId, entryId) = ref
    consented(tx, accountId): _ =>
      val now = clock.now()
      tx.tracking.hydration.get(accountId, entryId) match
        case None                         => Left(HydrationRefusal.UnknownEntry)
        case Some(entry) if !entry.isLive =>
          Right(WaterRemoved(dayView(tx, accountId, entry.localDate, entry.zone), changed = false))
        case Some(entry) if window.exists(limit => Duration.between(entry.createdAt, now).compareTo(limit) > 0) =>
          Left(HydrationRefusal.UndoWindowPassed)
        case Some(entry) =>
          val changed = tx.tracking.hydration.void(accountId, entryId, reason, now)
          Right(WaterRemoved(dayView(tx, accountId, entry.localDate, entry.zone), changed))

  /** The day from its source rows, so the view equals the database after any sequence of entries, voids and Undo. */
  private def dayView(tx: Tx, accountId: UUID, date: LocalDate, zone: ZoneId): WaterDayView =
    val entries = tx.tracking.hydration.listLive(accountId, DateRange.single(date))
    val goals = tx.tracking.hydration.goals(accountId, date)
    WaterDayView(date, zone, HydrationStats.byDay(entries, goals).get(date), HydrationStats.goalOn(date, goals))

  /** An entry and the account it must belong to. */
  private final case class EntryRef(accountId: UUID, entryId: UUID)
end HydrationService
