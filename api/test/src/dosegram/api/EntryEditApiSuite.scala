package dosegram.api

import dosegram.api.ApiSuite.TelegramAccount
import dosegram.core.domain.EntrySource
import dosegram.core.domain.hydration.HydrationEntry
import dosegram.core.domain.hydration.WaterAmount
import dosegram.core.ports.ConsentPurpose
import dosegram.infra.crypto.DataKeys
import dosegram.infra.db.AccountArchive
import dosegram.infra.db.RowMapper
import dosegram.infra.db.RowMapper.given
import dosegram.infra.db.sql

import java.nio.charset.StandardCharsets.UTF_8
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import scala.language.implicitConversions

/** The corrections of the day detail (MINI_APP S-13, MA-DAY-2 to MA-DAY-4; supervisor decision, 2026-11-28): a change
  * of a water entry, a check-in, a night and a meal replaces the entry by a new one that names it, once per key; a
  * delete and its Undo; the dose correction with the time the user gave; the imported-entry rule; the sealing of the
  * words; the audit rows by code only; and the days the change touches, as every reader then shows them.
  */
final class EntryEditApiSuite extends ApiSuite:

  private def tracker(purposes: ConsentPurpose*): (TelegramAccount, String) =
    val account = accountWithoutConsent()
    fixtures.grant(account.accountId, purposes*)
    (account, login(account))

  private def ago(minutes: Long): Instant = clock.now().minus(Duration.ofMinutes(minutes))
  private def dateOf(at: Instant): String = at.atZone(ZoneOffset.UTC).toLocalDate.toString

  private def query[A](run: Connection ?=> A): A =
    val conn = dataSource.getConnection
    try run(using conn)
    finally conn.close()

  /** The audit rows of the account as `object:action:fields`, sorted: codes and field names, never a value. */
  private def audited(account: UUID): List[String] = query:
    sql"""SELECT object_type || ':' || action || ':' || array_to_string(changed_fields, ',') FROM audit_log
          WHERE subject_ref = $account AND event_type = 'record.updated'""".query[String]().sorted

  private given RowMapper[Array[Byte]] = _.getBytes(1)

  private def drink(token: String, millilitres: Int): String =
    val reply = post("/api/v1/hydration/entries", ujson.Obj("amountMl" -> millilitres), token, newKey())
    assertEquals(reply.status, 201, reply.body)
    reply.json("entry")("id").str

  private def changeWater(token: String, id: String, millilitres: Int, at: Instant, key: Map[String, String] = newKey()) =
    patch(s"/api/v1/hydration/entries/$id", ujson.Obj("amountMl" -> millilitres, "occurredAt" -> at.toString), token, key)

  private def entries(token: String, from: Instant, to: Instant): List[(Int, String)] =
    get(s"/api/v1/hydration/entries?from=${dateOf(from)}&to=${dateOf(to)}", token)
      .json("items")
      .arr
      .map(item => item("amountMl").num.toInt -> item("date").str)
      .toList

  // ---------- water ----------

  test("a water entry's amount and time are corrected once per key; the old entry stays as the superseded record"):
    val (account, token) = tracker(ConsentPurpose.Hydration)
    val original = drink(token, 250)
    val key = newKey()
    val at = ago(30)
    val changed = changeWater(token, original, 400, at, key)
    assertEquals(changed.status, 200, changed.body)
    val replacement = changed.json("entry")("id").str
    assertNotEquals(replacement, original)
    assertEquals(changed.json("entry")("amountMl").num.toInt, 400)
    assertEquals(changed.json("entry")("occurredAt").str, at.toString)
    assertEquals(changed.json("day")("totalMl").num.toInt, 400)
    assertEquals(changeWater(token, original, 400, at, key).body, changed.body, "a retry answers the first change")
    assertEquals(entries(token, clock.now(), clock.now()), List(400 -> dateOf(clock.now())))
    val history = query:
      sql"""SELECT amount_ml || ':' || coalesce(void_reason, 'live') || ':' || coalesce(supersedes_id::text, '-')
            FROM hydration_entries WHERE account_id = ${account.accountId}
            ORDER BY supersedes_id IS NOT NULL""".query[String]()
    assertEquals(history, List(s"250:superseded:-", s"400:live:$original"))
    assertEquals(audited(account.accountId), List("hydration_entry:update:amount_ml,occurred_at"))

  test("a water entry moved to the day before leaves today and counts on that day in every reader"):
    val (_, token) = tracker(ConsentPurpose.Hydration)
    val entry = drink(token, 300)
    val yesterday = clock.now().minus(Duration.ofDays(1))
    assertEquals(changeWater(token, entry, 300, yesterday).status, 200)
    assertEquals(entries(token, yesterday, clock.now()), List(300 -> dateOf(yesterday)))
    val summary = get(s"/api/v1/hydration/summary?from=${dateOf(yesterday)}&to=${dateOf(clock.now())}", token).json
    assertEquals(summary("today")("totalMl").num.toInt, 0)
    val marks = summary("chart")("marks").arr.map(_.str).toList
    assert(marks.exists(_.endsWith(": 0.3 l")), marks.toString)
    assertEquals(marks.size, 2, "both days are read again from their rows")

  test("a correction is refused for a time ahead, an amount out of range and an entry changed or deleted elsewhere"):
    val (account, token) = tracker(ConsentPurpose.Hydration)
    val entry = drink(token, 250)
    assertEquals(changeWater(token, entry, 250, clock.now().plus(Duration.ofHours(1))).fieldErrors, List("occurredAt" -> "in_future"))
    assertEquals(changeWater(token, entry, 6000, ago(5)).fieldErrors, List("amountMl" -> "out_of_range"))
    assertEquals(changeWater(token, entry, 300, ago(5)).status, 200)
    assertProblem(changeWater(token, entry, 350, ago(5)), 404, "not_found")
    val deleted = drink(token, 100)
    assertEquals(delete(s"/api/v1/hydration/entries/$deleted", token).status, 200)
    assertProblem(changeWater(token, deleted, 150, ago(5)), 404, "not_found")
    assertProblem(changeWater(token, entry, 250, ago(5), Map.empty), 422, "validation_failed")
    assertEquals(audited(account.accountId), List("hydration_entry:delete:", "hydration_entry:update:amount_ml,occurred_at"))

  test("an imported entry is never edited, and is deleted and brought back with its label"):
    val (account, token) = tracker(ConsentPurpose.Hydration)
    val id = UUID.randomUUID()
    val now = clock.now()
    uow.transactionAs(account.accountId): tx =>
      tx.tracking.hydration.insert(
        HydrationEntry(id, account.accountId, ago(60), ago(60).atZone(ZoneOffset.UTC).toLocalDate, ZoneOffset.UTC,
          WaterAmount.ofMillilitres(500).toOption.get, EntrySource.Import, Some(s"import:$id"), now, None)
      )
    val listed = get("/api/v1/hydration/entries", token).json("items")(0)
    assert(listed("imported").bool)
    assertEquals(changeWater(token, id.toString, 400, ago(5)).fieldErrors, List("id" -> "imported"))
    assertEquals(delete(s"/api/v1/hydration/entries/$id", token).json("totalMl").num.toInt, 0)
    val back = post(s"/api/v1/hydration/entries/$id/restorations", ujson.Obj(), token, newKey())
    assertEquals(back.status, 200, back.body)
    assert(back.json("entry")("imported").bool, "the entry brought back keeps its source")
    assertEquals(back.json("day")("totalMl").num.toInt, 500)

  test("the Undo of a delete brings the entry back once, and not after 15 minutes"):
    val (account, token) = tracker(ConsentPurpose.Hydration)
    val entry = drink(token, 200)
    assertEquals(delete(s"/api/v1/hydration/entries/$entry", token).json("totalMl").num.toInt, 0)
    val key = newKey()
    val back = post(s"/api/v1/hydration/entries/$entry/restorations", ujson.Obj(), token, key)
    assertEquals(back.status, 200, back.body)
    assertEquals(back.json("day")("totalMl").num.toInt, 200)
    assertEquals(post(s"/api/v1/hydration/entries/$entry/restorations", ujson.Obj(), token, key).body, back.body)
    assertProblem(post(s"/api/v1/hydration/entries/$entry/restorations", ujson.Obj(), token, newKey()), 404, "not_found")
    val late = drink(token, 150)
    delete(s"/api/v1/hydration/entries/$late", token)
    clock.advance(Duration.ofMinutes(16))
    assertProblem(post(s"/api/v1/hydration/entries/$late/restorations", ujson.Obj(), login(account), newKey()), 404, "not_found")
    assertEquals(
      audited(account.accountId),
      List("hydration_entry:delete:", "hydration_entry:restore:", "hydration_entry:delete:").sorted
    )

  // ---------- mood ----------

  test("a check-in's valence and note are corrected; the note is sealed, listed for its owner and exported"):
    val (account, token) = tracker(ConsentPurpose.Mood)
    val created = post("/api/v1/mood/checkins", ujson.Obj("valence" -> 2, "energy" -> 4), token, newKey())
    val original = created.json("checkin")("id").str
    val words = "Long walk by the river"
    val changed = patch(s"/api/v1/mood/checkins/$original", ujson.Obj("valence" -> 4, "note" -> words), token, newKey())
    assertEquals(changed.status, 200, changed.body)
    val replacement = changed.json("checkin")("id").str
    assertEquals(changed.json("checkin")("valence").num.toInt, 4)
    assertEquals(changed.json("checkin")("energy").num.toInt, 4, "the energy stays")
    assertEquals(changed.json("checkin")("note").str, words)
    val listed = get("/api/v1/mood/checkins", token).json("items").arr.toList
    assertEquals(listed.map(item => item("id").str -> item("note").str), List(replacement -> words))
    assert(!get("/api/v1/mood/summary", token).body.contains(words), "no summary carries the note")
    val sealedNote = query:
      sql"SELECT note_enc FROM mood_checkins WHERE id = ${UUID.fromString(replacement)}".queryOne[Array[Byte]]()
    assert(sealedNote.exists(bytes => !String(bytes, UTF_8).contains("river")), "the note is stored sealed")
    val archived = query:
      AccountArchive.read(summon[Connection], DataKeys.development.on(summon[Connection]), account.accountId, ZoneOffset.UTC)
    val table = archived.find(_.name == "mood_checkins").get
    val noteAt = table.columns.indexWhere(_._1 == "note")
    assert(!table.columns.exists(_._1 == "note_enc"), table.columns.toString)
    assertEquals(table.rows.map(_(noteAt)).collect { case ujson.Str(text) => text }, List(words))
    assertEquals(audited(account.accountId), List("mood_checkin:update:valence,note"))
    val tooLong = patch(s"/api/v1/mood/checkins/$replacement", ujson.Obj("valence" -> 3, "note" -> "a" * 501), token, newKey())
    assertEquals(tooLong.fieldErrors, List("note" -> "text_too_long"))

  test("a deleted check-in comes back with its note"):
    val (_, token) = tracker(ConsentPurpose.Mood)
    val original = post("/api/v1/mood/checkins", ujson.Obj("valence" -> 3), token, newKey()).json("checkin")("id").str
    val noted = patch(s"/api/v1/mood/checkins/$original", ujson.Obj("valence" -> 3, "note" -> "Rain"), token, newKey())
    val id = noted.json("checkin")("id").str
    assertEquals(delete(s"/api/v1/mood/checkins/$id", token).json("checkIns").num.toInt, 0)
    val back = post(s"/api/v1/mood/checkins/$id/restorations", ujson.Obj(), token, newKey())
    assertEquals(back.status, 200, back.body)
    assertEquals(back.json("checkin")("note").str, "Rain")
    assertEquals(back.json("day")("checkIns").num.toInt, 1)

  // ---------- sleep ----------

  test("a night's times are corrected as a new revision; an overlap is refused by name"):
    val (account, token) = tracker(ConsentPurpose.Sleep)
    val onset = ago(10 * 60)
    val wake = ago(3 * 60)
    val night = ujson.Obj("kind" -> "night", "onsetAt" -> onset.toString, "wakeAt" -> wake.toString)
    val created = post("/api/v1/sleep/episodes", night, token, newKey())
    assertEquals(created.status, 201, created.body)
    val original = created.json("id").str
    val later = ujson.Obj("onsetAt" -> onset.plusSeconds(1800).toString, "wakeAt" -> wake.plusSeconds(1800).toString)
    val changed = patch(s"/api/v1/sleep/episodes/$original", later, token, newKey())
    assertEquals(changed.status, 200, changed.body)
    val replacement = changed.json("id").str
    assertEquals(changed.json("onsetAt").str, onset.plusSeconds(1800).toString)
    assertEquals(changed.json("kind").str, "night")
    assertEquals(get("/api/v1/sleep/episodes", token).json("items").arr.map(_("id").str).toList, List(replacement))
    val nap = ujson.Obj("kind" -> "nap", "onsetAt" -> ago(90).toString, "wakeAt" -> ago(60).toString)
    assertEquals(post("/api/v1/sleep/episodes", nap, token, newKey()).status, 201)
    val overlapping = ujson.Obj("onsetAt" -> onset.toString, "wakeAt" -> ago(70).toString)
    assertEquals(patch(s"/api/v1/sleep/episodes/$replacement", overlapping, token, newKey()).fieldErrors, List("onsetAt" -> "overlap"))
    assertEquals(audited(account.accountId), List("sleep_episode:update:onset_at,wake_at"))
    assertEquals(delete(s"/api/v1/sleep/episodes/$replacement", token).status, 200)
    val back = post(s"/api/v1/sleep/episodes/$replacement/restorations", ujson.Obj(), token, newKey())
    assertEquals(back.status, 200, back.body)
    assertEquals(back.json("onsetAt").str, onset.plusSeconds(1800).toString)

  // ---------- food ----------

  test("a meal's type, time and words are corrected; the words stay sealed"):
    val (account, token) = tracker(ConsentPurpose.Nutrition)
    val created = post("/api/v1/meals", ujson.Obj("mealType" -> "lunch", "description" -> "Soup"), token, newKey())
    val original = created.json("meal")("id").str
    val yesterday = clock.now().minus(Duration.ofDays(1))
    val body = ujson.Obj("mealType" -> "dinner", "occurredAt" -> yesterday.toString, "description" -> "Rice and beans")
    val changed = patch(s"/api/v1/meals/$original", body, token, newKey())
    assertEquals(changed.status, 200, changed.body)
    assertEquals(changed.json("meal")("mealType").str, "dinner")
    assertEquals(changed.json("meal")("description").str, "Rice and beans")
    assertEquals(changed.json("meal")("date").str, dateOf(yesterday))
    assertEquals(get("/api/v1/meals", token).json("items").arr.toList, Nil, "today has no meal left")
    val stored = query:
      sql"""SELECT description_enc FROM meals WHERE id = ${UUID.fromString(changed.json("meal")("id").str)}"""
        .queryOne[Array[Byte]]()
    assert(stored.exists(bytes => !String(bytes, UTF_8).contains("beans")), "the words are stored sealed")
    assertEquals(audited(account.accountId), List("meal:update:meal_type,occurred_at,description"))
    val id = changed.json("meal")("id").str
    assertEquals(delete(s"/api/v1/meals/$id", token).status, 200)
    val back = post(s"/api/v1/meals/$id/restorations", ujson.Obj(), token, newKey())
    assertEquals(back.status, 200, back.body)
    assertEquals(back.json("meal")("description").str, "Rice and beans")
    assertProblem(patch(s"/api/v1/meals/$id", body, tracker(ConsentPurpose.Hydration)._2, newKey()), 403, "consent_required")

  // ---------- doses ----------

  private val dailyAtNine = ujson.Obj("pattern" -> "fixed_times", "times" -> ujson.Arr("09:00"))

  private def doseOfToday(): (TelegramAccount, String, String) =
    startNewDay()
    val account = telegramAccount()
    val token = login(account)
    val medication = post("/api/v1/medications", ujson.Obj("name" -> "Iron", "doseAmount" -> "1", "doseUnit" -> "tablet"), token, newKey())
    post(s"/api/v1/medications/${medication.json("id").str}/schedules", dailyAtNine, token, newKey())
    (account, token, get("/api/v1/today", token).json("occurrences")(0)("id").str)

  private def correct(token: String, id: String, at: Option[Instant]): Reply =
    val body = ujson.Obj("kind" -> "corrected")
    at.foreach(time => body("effectiveAt") = time.toString)
    post(s"/api/v1/occurrences/$id/actions", body, token, newKey())

  test("a resolved dose is corrected to the time the user gave, never to one the server makes up"):
    val (account, morning, id) = doseOfToday()
    assertEquals(correct(morning, id, Some(ago(10))).json("refusal").str, "correction_needed", "an open dose is answered")
    assertEquals(post(s"/api/v1/occurrences/$id/actions", ujson.Obj("kind" -> "skipped"), morning, newKey()).status, 200)
    clock.advance(Duration.ofHours(5))
    val token = login(account)
    assertEquals(correct(token, id, None).fieldErrors, List("effectiveAt" -> "required"))
    val scheduled = Instant.parse(get("/api/v1/today", token).json("occurrences")(0)("scheduledAt").str)
    assertEquals(correct(token, id, Some(scheduled.minus(Duration.ofHours(25)))).fieldErrors, List("effectiveAt" -> "too_early"))
    assertEquals(correct(token, id, Some(clock.now().plus(Duration.ofHours(1)))).json("refusal").str, "invalid_time")
    val corrected = correct(token, id, Some(scheduled.plus(Duration.ofMinutes(25))))
    assertEquals(corrected.status, 200, corrected.body)
    assertEquals(corrected.json("outcome").str, "recorded")
    assertEquals(corrected.json("occurrence")("state").str, "taken")
    assertEquals(corrected.json("occurrence")("resolvedTime").str, "09:25")
    val moved = correct(token, id, Some(scheduled.plus(Duration.ofMinutes(40))))
    assertEquals(moved.json("occurrence")("resolvedTime").str, "09:40", "a taken time is corrected again")
    assertEquals(
      post(s"/api/v1/occurrences/$id/actions", ujson.Obj("kind" -> "taken", "effectiveAt" -> ago(5).toString), token, newKey()).fieldErrors,
      List("effectiveAt" -> "not_allowed")
    )
    assertEquals(audited(account.accountId), List.fill(2)("dose_occurrence:correct:status,effective_at"))
end EntryEditApiSuite
