package dosegram.api

import dosegram.api.ApiJson.ReadWriter
import dosegram.api.ApiJson.given
import dosegram.api.ApiJson.jsonBody
import dosegram.core.domain.EntrySource
import dosegram.core.ports.EntryAudit
import dosegram.core.ports.Tx
import sttp.tapir.*

import java.time.Instant
import java.util.UUID

// The corrections of past entries from the day detail of the Mini App (MINI_APP S-13, MA-DAY-2 to MA-DAY-4;
// supervisor decision, 2026-11-28). An entry is never updated in place: a change is a new entry that names the one it
// replaces, a delete voids it, and the Undo of a delete brings it back as a new entry. Each write carries the key made
// when the user saved, so a retry changes nothing twice.

/** A drink as corrected: the amount in millilitres and the instant the user gave. */
final case class HydrationEntryChange(amountMl: Int, occurredAt: Instant) derives ReadWriter, Schema

/** A check-in as corrected: the valence step and the note, which is absent or blank for none. The energy, the tags and
  * the time stay as they were.
  */
final case class MoodCheckinChange(valence: Int, note: Option[String] = None) derives ReadWriter, Schema

/** A night or nap as corrected: both instants as the user gave them. Its kind stays. */
final case class SleepEpisodeChange(onsetAt: Instant, wakeAt: Instant) derives ReadWriter, Schema

/** A meal as corrected: its type, the instant the user gave and its words, absent or blank for none. */
final case class MealChange(mealType: MealKind, occurredAt: Instant, description: Option[String] = None)
    derives ReadWriter,
      Schema

/** The routes of the corrections: `PATCH` on an entry, and the Undo of a delete as a `restorations` command. */
object EntryEditEndpoints:
  private val id = path[UUID]("id")
  private val idempotencyKey =
    header[Option[String]]("Idempotency-Key").description("A UUID made when the user saves or taps Undo; required")
  private val replaces =
    "The entry is replaced by a new one that names it; an entry changed or deleted elsewhere answers `not_found`, " +
      "an imported one `imported`."
  private val restores =
    "The Undo of a delete: an entry deleted less than 15 minutes ago comes back as a new entry that names it."

  val updateHydrationEntry =
    Endpoints.secured.patch
      .in("hydration" / "entries" / id)
      .in(idempotencyKey)
      .in(jsonBody[HydrationEntryChange])
      .out(jsonBody[HydrationLogged])
      .name("updateHydrationEntry")
      .description(replaces)

  val restoreHydrationEntry =
    Endpoints.secured.post
      .in("hydration" / "entries" / id / "restorations")
      .in(idempotencyKey)
      .out(jsonBody[HydrationLogged])
      .name("restoreHydrationEntry")
      .description(restores)

  val updateMoodCheckin =
    Endpoints.secured.patch
      .in("mood" / "checkins" / id)
      .in(idempotencyKey)
      .in(jsonBody[MoodCheckinChange])
      .out(jsonBody[MoodRecordedView])
      .name("updateMoodCheckin")
      .description(replaces)

  val restoreMoodCheckin =
    Endpoints.secured.post
      .in("mood" / "checkins" / id / "restorations")
      .in(idempotencyKey)
      .out(jsonBody[MoodRecordedView])
      .name("restoreMoodCheckin")
      .description(restores)

  val updateSleepEpisode =
    Endpoints.secured.patch
      .in("sleep" / "episodes" / id)
      .in(idempotencyKey)
      .in(jsonBody[SleepEpisodeChange])
      .out(jsonBody[SleepEpisodeView])
      .name("updateSleepEpisode")
      .description(replaces)

  val restoreSleepEpisode =
    Endpoints.secured.post
      .in("sleep" / "episodes" / id / "restorations")
      .in(idempotencyKey)
      .out(jsonBody[SleepEpisodeView])
      .name("restoreSleepEpisode")
      .description(restores)

  val updateMeal =
    Endpoints.secured.patch
      .in("meals" / id)
      .in(idempotencyKey)
      .in(jsonBody[MealChange])
      .out(jsonBody[MealRecordedView])
      .name("updateMeal")
      .description(replaces)

  val restoreMeal =
    Endpoints.secured.post
      .in("meals" / id / "restorations")
      .in(idempotencyKey)
      .out(jsonBody[MealRecordedView])
      .name("restoreMeal")
      .description(restores)

  val documented: List[AnyEndpoint] = List(
    updateHydrationEntry,
    restoreHydrationEntry,
    updateMoodCheckin,
    restoreMoodCheckin,
    updateSleepEpisode,
    restoreSleepEpisode,
    updateMeal,
    restoreMeal
  )

/** What every correction route shares: the imported-entry rule and the audit row. */
object EntryEdits:

  /** The entry a correction starts from, read after the domain's consent gate. An imported entry is refused: the app
    * deletes an imported entry but never edits it (PRODUCT_SPEC R-IMX-10; supervisor decision, 2026-11-28). An unknown
    * entry is left to the use case, which answers like any record that does not exist.
    */
  def editable[A](gate: Either[ApiFailure, ?], entry: => Option[A])(
      source: A => EntrySource
  ): Either[ApiFailure, Option[A]] =
    gate.flatMap: _ =>
      entry match
        case Some(found) if source(found) == EntrySource.Import => Left(ApiFailure.invalid("id", "imported"))
        case other                                              => Right(other)

  /** `record.updated` with the kind of entry, the action and the names of the fields that changed, never a value. */
  def audit(
      tx: Tx,
      accountId: UUID,
      objectType: String,
      objectId: UUID,
      action: String,
      fields: List[String] = Nil
  ): Unit =
    tx.auditLog.record(EntryAudit.of(accountId, objectType, objectId, action, fields))

  /** The names of the fields whose two values differ, in the order given. */
  def changed(fields: (String, Any, Any)*): List[String] =
    fields.collect { case (name, before, after) if before != after => name }.toList
