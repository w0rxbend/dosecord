package dosegram.core.application.mood

import dosegram.core.domain.EntryDay
import dosegram.core.domain.EntrySource
import dosegram.core.domain.VoidReason
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.MoodDay
import dosegram.core.domain.insights.MoodStats
import dosegram.core.domain.mood.Energy
import dosegram.core.domain.mood.MoodBounds
import dosegram.core.domain.mood.MoodCheckin
import dosegram.core.domain.mood.MoodNote
import dosegram.core.domain.mood.Valence
import dosegram.core.ports.Clock
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.IdSource
import dosegram.core.ports.Tx

import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** One check-in request. Valence is the only mandatory part; `clientKey` makes the same tap record at most once. */
final case class CheckIn(
    accountId: UUID,
    valence: Valence,
    energy: Option[Energy],
    tagIds: List[UUID],
    day: EntryDay,
    source: EntrySource,
    clientKey: String
)

/** The optional second step of a check-in: the energy for `checkinId`. `clientKey` is the idempotency key of the tap.
  */
final case class SetEnergy(accountId: UUID, checkinId: UUID, energy: Energy, clientKey: String)

/** A correction of a check-in (PRODUCT_SPEC R-MOO-10): the valence and the note the user gave. The energy, the tags and
  * the time stay; the check-in is replaced by a new one that names it, and `clientKey` makes the request correct once.
  */
final case class ChangeCheckin(
    accountId: UUID,
    checkinId: UUID,
    valence: Valence,
    note: Option[MoodNote],
    source: EntrySource,
    clientKey: String
)

/** Why a mood request changed nothing. No refusal depends on the value of a check-in. */
enum MoodRefusal:
  /** No active `mood` consent: nothing is stored and nothing is shown (PRODUCT_SPEC R-IDC-9). */
  case ConsentMissing
  case UnknownAccount
  case UnknownCheckin
  case UndoWindowPassed

  /** More than `limit` distinct tags on one check-in (R-MOO-3). */
  case TooManyTags(limit: Int)

/** A local day of one account: the day figures, absent on a day with no check-in, and the latest live check-in. */
final case class MoodDayView(date: LocalDate, zone: ZoneId, recorded: Option[MoodDay], latest: Option[MoodCheckin])

/** The outcome of a check-in or of its energy step. It has the same shape for every value (R-MOO-6). */
final case class MoodRecorded(checkin: MoodCheckin, day: MoodDayView, replayed: Boolean)

final case class MoodRemoved(day: MoodDayView, changed: Boolean)

/** The mood use cases (PRODUCT_SPEC section 8.9; ROADMAP G6.1, domain part). Every write and every read needs the
  * `mood` consent. The response to a check-in never depends on its value: no advice, concern or praise is derived from
  * it, and nothing here reads a note. Every use case runs on the caller's transaction, like the hydration use cases.
  */
final class MoodService(clock: Clock, ids: IdSource):

  def checkIn(tx: Tx, command: CheckIn): Either[MoodRefusal, MoodRecorded] =
    val tags = command.tagIds.distinct
    if tags.size > MoodBounds.MaxTags then Left(MoodRefusal.TooManyTags(MoodBounds.MaxTags))
    else
      consented(tx, command.accountId): zone =>
        tx.tracking.mood.findByClientKey(command.accountId, command.clientKey) match
          case Some(existing) => Right(recorded(tx, existing, replayed = true))
          case None           =>
            val now = clock.now()
            val (date, occurredAt) = command.day.resolve(now, zone)
            val checkin = MoodCheckin(
              id = ids.next(now),
              accountId = command.accountId,
              occurredAt = occurredAt,
              localDate = date,
              zone = zone,
              valence = command.valence,
              energy = command.energy,
              tagIds = tags,
              source = command.source,
              clientKey = Some(command.clientKey),
              supersedesId = None,
              createdAt = now,
              voidedAt = None
            )
            Right(store(tx, checkin))

  /** The optional second step: the check-in is replaced by a copy that carries the energy. Entries are immutable, so
    * the old row is voided as superseded and the new row points at it.
    */
  def setEnergy(tx: Tx, command: SetEnergy): Either[MoodRefusal, MoodRecorded] =
    consented(tx, command.accountId): _ =>
      tx.tracking.mood.findByClientKey(command.accountId, command.clientKey) match
        case Some(existing) => Right(recorded(tx, existing, replayed = true))
        case None           =>
          tx.tracking.mood.get(command.accountId, command.checkinId).filter(_.isLive) match
            case None           => Left(MoodRefusal.UnknownCheckin)
            case Some(original) => supersede(tx, original, command.energy, command.clientKey)

  private def supersede(
      tx: Tx,
      original: MoodCheckin,
      energy: Energy,
      clientKey: String
  ): Either[MoodRefusal, MoodRecorded] =
    replaced(tx, original, clientKey, noteOf(tx, original))(_.copy(energy = Some(energy)))

  /** The one write path of a replacement: the void of the old row, then the insert of `amend` of its copy. */
  private def replaced(tx: Tx, original: MoodCheckin, clientKey: String, note: Option[MoodNote])(
      amend: MoodCheckin => MoodCheckin
  ): Either[MoodRefusal, MoodRecorded] =
    val now = clock.now()
    // The void is the fence: of two concurrent replacements of one check-in, only the one that voids it may replace it.
    if !tx.tracking.mood.void(original.accountId, original.id, VoidReason.Superseded, now) then
      Left(MoodRefusal.UnknownCheckin)
    else
      val copy = original.copy(
        id = ids.next(now),
        clientKey = Some(clientKey),
        supersedesId = Some(original.id),
        createdAt = now
      )
      Right(store(tx, amend(copy), note))

  /** Replaces a live check-in by a copy with the valence and the note the user gave. Entries are immutable, so the old
    * row is voided as superseded and the new row points at it.
    */
  def change(tx: Tx, command: ChangeCheckin): Either[MoodRefusal, MoodRecorded] =
    consented(tx, command.accountId): _ =>
      tx.tracking.mood.findByClientKey(command.accountId, command.clientKey) match
        case Some(existing) => Right(recorded(tx, existing, replayed = true))
        case None           =>
          tx.tracking.mood.get(command.accountId, command.checkinId).filter(_.isLive) match
            case None           => Left(MoodRefusal.UnknownCheckin)
            case Some(original) =>
              replaced(tx, original, command.clientKey, command.note)(
                _.copy(valence = command.valence, source = command.source)
              )

  /** The Undo of a delete in the Mini App: a check-in deleted less than 15 minutes ago comes back as a new row with its
    * values, note and source, which names the deleted one. A check-in that is live, or already back, changes nothing.
    */
  def restore(tx: Tx, accountId: UUID, checkinId: UUID, clientKey: String): Either[MoodRefusal, MoodRecorded] =
    consented(tx, accountId): _ =>
      val now = clock.now()
      tx.tracking.mood.findByClientKey(accountId, clientKey) match
        case Some(existing) => Right(recorded(tx, existing, replayed = true))
        case None           =>
          tx.tracking.mood.get(accountId, checkinId) match
            case Some(checkin) if !checkin.isLive && !tx.tracking.mood.supersededBy(accountId, checkinId) =>
              if checkin.voidedAt.exists(at => Duration.between(at, now).compareTo(MoodBounds.UndoWindow) > 0) then
                Left(MoodRefusal.UndoWindowPassed)
              else
                val copy = checkin.copy(
                  id = ids.next(now),
                  clientKey = Some(clientKey),
                  supersedesId = Some(checkin.id),
                  createdAt = now,
                  voidedAt = None
                )
                Right(store(tx, copy, noteOf(tx, checkin)))
            case _ => Left(MoodRefusal.UnknownCheckin)

  /** The note of a check-in, for the copy that replaces it. */
  def noteOf(tx: Tx, checkin: MoodCheckin): Option[MoodNote] =
    tx.tracking.mood.notes(checkin.accountId, List(checkin.id)).get(checkin.id)

  /** Undo on the outcome message: voids the check-in while it is younger than 15 minutes (R-MOO-10). */
  def undo(tx: Tx, accountId: UUID, checkinId: UUID): Either[MoodRefusal, MoodRemoved] =
    remove(tx, CheckinRef(accountId, checkinId), VoidReason.Undone, Some(MoodBounds.UndoWindow))

  /** Deletes a check-in of any age (the check-in list of the Mini App). A second delete changes nothing. */
  def delete(tx: Tx, accountId: UUID, checkinId: UUID): Either[MoodRefusal, MoodRemoved] =
    remove(tx, CheckinRef(accountId, checkinId), VoidReason.Deleted, None)

  private def remove(
      tx: Tx,
      ref: CheckinRef,
      reason: VoidReason,
      window: Option[Duration]
  ): Either[MoodRefusal, MoodRemoved] =
    val CheckinRef(accountId, checkinId) = ref
    consented(tx, accountId): _ =>
      val now = clock.now()
      tx.tracking.mood.get(accountId, checkinId) match
        case None                             => Left(MoodRefusal.UnknownCheckin)
        case Some(checkin) if !checkin.isLive =>
          Right(MoodRemoved(dayView(tx, accountId, checkin.localDate, checkin.zone), changed = false))
        case Some(checkin) if window.exists(limit => Duration.between(checkin.createdAt, now).compareTo(limit) > 0) =>
          Left(MoodRefusal.UndoWindowPassed)
        case Some(checkin) =>
          val changed = tx.tracking.mood.void(accountId, checkinId, reason, now)
          Right(MoodRemoved(dayView(tx, accountId, checkin.localDate, checkin.zone), changed))

  def day(tx: Tx, accountId: UUID, day: EntryDay): Either[MoodRefusal, MoodDayView] =
    consented(tx, accountId): zone =>
      val (date, _) = day.resolve(clock.now(), zone)
      Right(dayView(tx, accountId, date, zone))

  /** Any local day of the account's calendar, for the day views and the history of the Mini App. */
  def dayOn(tx: Tx, accountId: UUID, date: LocalDate): Either[MoodRefusal, MoodDayView] =
    consented(tx, accountId)(zone => Right(dayView(tx, accountId, date, zone)))

  private def consented[A](tx: Tx, accountId: UUID)(f: ZoneId => Either[MoodRefusal, A]): Either[MoodRefusal, A] =
    if !tx.consents.isGranted(accountId, ConsentPurpose.Mood) then Left(MoodRefusal.ConsentMissing)
    else
      tx.accounts.timezoneOf(accountId) match
        case Some(zone) => f(ZoneId.of(zone))
        case None       => Left(MoodRefusal.UnknownAccount)

  private def store(tx: Tx, checkin: MoodCheckin, note: Option[MoodNote] = None): MoodRecorded =
    if tx.tracking.mood.insert(checkin, note) then recorded(tx, checkin, replayed = false)
    else
      // A concurrent request with the same client key won the insert: answer with its check-in.
      val winner = checkin.clientKey
        .flatMap(tx.tracking.mood.findByClientKey(checkin.accountId, _))
        .getOrElse(throw IllegalStateException(s"mood check-in ${checkin.id} conflicted without a client-key twin"))
      recorded(tx, winner, replayed = true)

  private def recorded(tx: Tx, checkin: MoodCheckin, replayed: Boolean): MoodRecorded =
    MoodRecorded(checkin, dayView(tx, checkin.accountId, checkin.localDate, checkin.zone), replayed)

  private def dayView(tx: Tx, accountId: UUID, date: LocalDate, zone: ZoneId): MoodDayView =
    val checkins = tx.tracking.mood.listLive(accountId, DateRange.single(date))
    MoodDayView(date, zone, MoodStats.byDay(checkins).get(date), checkins.maxByOption(_.occurredAt.toEpochMilli))

  /** A check-in and the account it must belong to. */
  private final case class CheckinRef(accountId: UUID, checkinId: UUID)
end MoodService
