package dosegram.core.ports

import dosegram.core.domain.VoidReason
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.mood.MoodCheckin
import dosegram.core.domain.mood.MoodNote

import java.time.Instant
import java.util.UUID

/** `mood_checkins` (ARCHITECTURE section 10.8). Check-ins are immutable: a correction is a new row that supersedes the
  * old one, and the only change to a stored row is its void. Every method is scoped to one account.
  */
trait MoodRepository:

  /** Inserts the check-in, with its note sealed, unless the account already has one with the same client key; returns
    * whether a row was written.
    */
  def insert(checkin: MoodCheckin, note: Option[MoodNote] = None): Boolean

  /** The notes of the given check-ins of the account, opened, for the owner's own views; a check-in without a note is
    * absent. No statistic calls this.
    */
  def notes(accountId: UUID, ids: List[UUID]): Map[UUID, MoodNote]

  /** Whether a check-in names `id` as the one it replaces: a corrected or restored check-in has a successor. It locks
    * `id` for the rest of the transaction first, so two restorations of one entry are decided one after the other.
    */
  def supersededBy(accountId: UUID, id: UUID): Boolean

  def get(accountId: UUID, id: UUID): Option[MoodCheckin]
  def findByClientKey(accountId: UUID, clientKey: String): Option[MoodCheckin]

  /** Voids a live check-in; returns false when it is unknown or already voided. */
  def void(accountId: UUID, id: UUID, reason: VoidReason, now: Instant): Boolean

  /** The check-ins that count toward figures, with a local date inside the range, oldest first. */
  def listLive(accountId: UUID, range: DateRange): List[MoodCheckin]
