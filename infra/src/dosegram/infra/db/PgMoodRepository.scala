package dosegram.infra.db

import dosegram.core.domain.EntrySource
import dosegram.core.domain.VoidReason
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.mood.Energy
import dosegram.core.domain.mood.MoodCheckin
import dosegram.core.domain.mood.MoodNote
import dosegram.core.domain.mood.Valence
import dosegram.core.ports.KeyService
import dosegram.core.ports.MoodRepository
import ox.discard

import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import scala.language.implicitConversions

/** Postgres `mood_checkins`. A note is sealed into `note_enc` under the account's key ([[SealedColumns.MoodNote]]);
  * only [[notes]] selects it, for the owner's own views, and no statistic reads it. The rollup queue is fed by the
  * triggers of the baseline schema, in the transaction of each write here.
  */
final class PgMoodRepository(conn: Connection, keys: KeyService) extends MoodRepository:
  import SealedColumns.MoodNote as NoteColumn
  private given Connection = conn

  private given RowMapper[MoodCheckin] = rs =>
    MoodCheckin(
      id = rs.uuid("id"),
      accountId = rs.uuid("account_id"),
      occurredAt = rs.instant("occurred_at"),
      localDate = rs.localDate("local_date"),
      zone = ZoneId.of(rs.getString("tz")),
      valence = step(rs, "valence", Valence.of),
      energy = rs.optInt("energy").map(_ => step(rs, "energy", Energy.of)),
      tagIds = rs.getArray("tag_ids").getArray.asInstanceOf[Array[AnyRef]].toList.map(_.asInstanceOf[UUID]),
      source = EntrySource.fromDbValue(rs.getString("source")),
      clientKey = rs.optString("client_key"),
      supersedesId = rs.optUuid("supersedes_id"),
      createdAt = rs.instant("created_at"),
      voidedAt = rs.optInstant("voided_at")
    )

  /** A stored step is inside 1 to 5 by the column CHECK; anything else is a corrupt row. */
  private def step[A](rs: ResultSet, column: String, of: Int => Option[A]): A =
    val stored = rs.getInt(column)
    of(stored).getOrElse(throw IllegalStateException(s"mood_checkins.$column holds $stored, outside 1 to 5"))

  override def insert(checkin: MoodCheckin, note: Option[MoodNote]): Boolean =
    val sealedNote = note.map(words => keys.sealText(NoteColumn.forAccount(checkin.accountId, checkin.id), words.value))
    sql"""INSERT INTO mood_checkins
            (id, account_id, occurred_at, local_date, tz, source, client_key, supersedes_id, valence, energy,
             tag_ids, note_enc, created_at)
          VALUES (${checkin.id}, ${checkin.accountId}, ${checkin.occurredAt}, ${checkin.localDate},
                  ${checkin.zone.getId}, ${checkin.source.dbValue}, ${checkin.clientKey}, ${checkin.supersedesId},
                  ${checkin.valence.step}, ${checkin.energy.map(_.step)}, ${UuidArray(checkin.tagIds.toArray)},
                  $sealedNote, ${checkin.createdAt})
          ON CONFLICT (account_id, client_key) DO NOTHING""".execute() == 1

  override def get(accountId: UUID, id: UUID): Option[MoodCheckin] =
    sql"""SELECT id, account_id, occurred_at, local_date, tz, source, client_key, supersedes_id, valence, energy,
                 tag_ids, created_at, voided_at
          FROM mood_checkins WHERE id = $id AND account_id = $accountId""".queryOne[MoodCheckin]()

  override def findByClientKey(accountId: UUID, clientKey: String): Option[MoodCheckin] =
    sql"""SELECT id, account_id, occurred_at, local_date, tz, source, client_key, supersedes_id, valence, energy,
                 tag_ids, created_at, voided_at
          FROM mood_checkins WHERE account_id = $accountId AND client_key = $clientKey""".queryOne[MoodCheckin]()

  override def void(accountId: UUID, id: UUID, reason: VoidReason, now: Instant): Boolean =
    sql"""UPDATE mood_checkins SET voided_at = $now, void_reason = ${reason.dbValue}
          WHERE id = $id AND account_id = $accountId AND voided_at IS NULL""".execute() == 1

  override def notes(accountId: UUID, ids: List[UUID]): Map[UUID, MoodNote] =
    if ids.isEmpty then Map.empty
    else
      given RowMapper[(UUID, Array[Byte])] = rs => (rs.uuid("id"), rs.getBytes("note_enc"))
      sql"""SELECT id, note_enc FROM mood_checkins
            WHERE account_id = $accountId AND id = ANY(${UuidArray(ids.toArray)}) AND note_enc IS NOT NULL"""
        .query[(UUID, Array[Byte])]()
        .flatMap: (id, sealedNote) =>
          // The note was checked when it was written; a value that no longer fits is not shown rather than cut.
          MoodNote.of(keys.openText(NoteColumn.forAccount(accountId, id), sealedNote)).toOption.flatten.map(id -> _)
        .toMap

  override def supersededBy(accountId: UUID, id: UUID): Boolean =
    // The entry is locked in a statement of its own: a second restoration waits here for the first to commit, then
    // reads its copy in the next statement (READ COMMITTED).
    sql"SELECT id FROM mood_checkins WHERE id = $id AND account_id = $accountId FOR UPDATE".query[UUID]().discard
    sql"""SELECT EXISTS (SELECT 1 FROM mood_checkins WHERE account_id = $accountId AND supersedes_id = $id)"""
      .queryOne[Boolean]()
      .contains(true)

  override def listLive(accountId: UUID, range: DateRange): List[MoodCheckin] =
    sql"""SELECT id, account_id, occurred_at, local_date, tz, source, client_key, supersedes_id, valence, energy,
                 tag_ids, created_at, voided_at
          FROM mood_checkins
          WHERE account_id = $accountId AND local_date >= ${range.start} AND local_date <= ${range.end}
            AND voided_at IS NULL
          ORDER BY occurred_at, id""".query[MoodCheckin]()
