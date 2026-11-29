package dosegram.api

import dosegram.api.ApiSuite.TelegramAccount
import dosegram.contracts.HhMm
import dosegram.contracts.Weekday
import dosegram.core.domain.Rule
import dosegram.core.domain.SlotGroup
import dosegram.core.ports.ConsentPurpose
import dosegram.infra.db.RowMapper.given
import dosegram.infra.db.sql

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import scala.language.implicitConversions

/** The reminders routes of ADR-023 over HTTP: the hub, the presets with their previews, plans on and off with an
  * idempotency key and the domain's consent, the day profile on the version the client read, the pause, the timeline,
  * and the scope of the session's account.
  */
final class ReminderApiSuite extends ApiSuite:

  /** A fresh account at 08:00 in Kyiv of a new day: the suite shares one clock. */
  private def user(purposes: ConsentPurpose*): (TelegramAccount, String) =
    startNewDay()
    clock.at = clock.now().plus(Duration.ofHours(1))
    val account = accountWithoutConsent("Europe/Kyiv")
    if purposes.nonEmpty then fixtures.grant(account.accountId, purposes*)
    (account, login(account))

  private def kind(view: ujson.Value, id: String): ujson.Value = view("kinds").arr.find(_("kind").str == id).get

  private def turnOn(token: String, preset: String, key: Map[String, String] = newKey()): Reply =
    post("/api/v1/reminders/plans", ujson.Obj("presetId" -> preset), token, key)

  test("the hub lists every kind, off, with the day profile and its defaults"):
    val (_, token) = user()
    val hub = get("/api/v1/reminders", token)
    assertEquals(hub.status, 200, hub.body)
    assertEquals(hub.json("timeZone").str, "Europe/Kyiv")
    assertEquals(kind(hub.json, "water")("available").bool, true)
    assert(!kind(hub.json, "water").obj.contains("presetId"))
    assertEquals(kind(hub.json, "meal")("available").bool, true)
    assertEquals(kind(hub.json, "report_weekly")("available").bool, true)
    assertEquals(hub.json("day")("workStart").str, "09:00")
    assertEquals(hub.json("day")("workDays").arr.map(_.num.toInt).toList, List(1, 2, 3, 4, 5))
    assertEquals(hub.json("day")("quietStart").str, "22:00")

  test("presets come with their next times and save nothing; medication presets are drafts for the editor"):
    val (_, token) = user()
    val presets = get("/api/v1/reminders/presets", token)
    assertEquals(presets.status, 200, presets.body)
    val work = presets.json("prompts").arr.find(_("id").str == "water.work_hours_30").get
    assertEquals(work("name").str, "Work hours, every 30 min")
    assertEquals(work("preview").arr.size, 5)
    val twice = presets.json("medication").arr.find(_("id").str == "med.twice_daily").get
    assertEquals(twice("draft")("times").arr.map(_.str).toList, List("07:00", "23:00"))
    val cycle = presets.json("medication").arr.find(_("id").str == "med.cycle").get
    assertEquals(cycle("available").bool, true)
    assertEquals(cycle("draft")("pattern").str, "cycle")
    assertEquals((cycle("draft")("onDays").num.toInt, cycle("draft")("offDays").num.toInt), (21, 7))
    val everyOther = presets.json("medication").arr.find(_("id").str == "med.every_other_day").get
    assertEquals(everyOther("draft")("everyDays").num.toInt, 2)
    assert(!kind(get("/api/v1/reminders", token).json, "water").obj.contains("presetId"))

  test("a plan needs the domain's consent, is recorded once per key, and is turned off by kind"):
    val (_, refused) = user()
    assertProblem(turnOn(refused, "water.work_hours_30"), 403, "consent_required")
    val (_, token) = user(ConsentPurpose.Hydration)
    val key = newKey()
    val on = turnOn(token, "water.work_hours_30", key)
    assertEquals(on.status, 200, on.body)
    val water = kind(on.json, "water")
    assertEquals(water("presetName").str, "Work hours, every 30 min")
    assertEquals(Instant.parse(water("nextAt").str).atZone(java.time.ZoneId.of("Europe/Kyiv")).toLocalTime.toString, "09:30")
    assertEquals(turnOn(token, "water.work_hours_30", key).body, on.body, "a repeat answers the same")
    assertProblem(turnOn(token, "water.hourly", key), 422, "idempotency_key_reuse")
    assertEquals(turnOn(token, "nope").fieldErrors, List("presetId" -> "unknown"))
    assertEquals(turnOn(token, "report.weekly").status, 200, "a report needs no domain consent")
    assertProblem(turnOn(token, "meal.anchors"), 403, "consent_required")
    val off = delete("/api/v1/reminders/plans/water", token)
    assertEquals(off.status, 200, off.body)
    assert(!kind(off.json, "water").obj.contains("presetId"))
    assertEquals(delete("/api/v1/reminders/plans/nope", token).status, 404)

  /** The account's audit rows on its reminders and settings as `object:action:fields`, sorted. */
  private def audited(account: java.util.UUID): List[String] =
    val conn = dataSource.getConnection
    try
      given java.sql.Connection = conn
      sql"""SELECT object_type || ':' || action || ':' || array_to_string(changed_fields, ',') FROM audit_log
            WHERE subject_ref = $account AND event_type = 'record.updated'""".query[String]().sorted
    finally conn.close()

  private def local(at: String): String = Instant.parse(at).atZone(ZoneId.of("Europe/Kyiv")).toLocalTime.toString

  test("the morning summary is set to the minute, refused inside quiet hours, and each change is audited once"):
    val (account, token) = user()
    def summary(at: String, key: Map[String, String] = newKey()) =
      post("/api/v1/reminders/plans", ujson.Obj("presetId" -> "report.daily", "at" -> at), token, key)
    val on = summary("07:45")
    assertEquals(on.status, 200, on.body)
    assertEquals(kind(on.json, "report_daily")("presetName").str, "Every day at 07:45")
    assertEquals(local(kind(on.json, "report_daily")("nextAt").str), "07:45")
    assertEquals(summary("07:45").body, on.body, "the same time again changes nothing")
    assertEquals(summary("23:30").fieldErrors, List("at" -> "in_quiet_hours"))
    assertEquals(summary("7am").fieldErrors, List("at" -> "invalid"))
    assertEquals(delete("/api/v1/reminders/plans/report_daily", token).status, 200)
    assertEquals(delete("/api/v1/reminders/plans/report_daily", token).status, 200)
    post("/api/v1/reminders/pause", ujson.Obj("hours" -> 1), token, newKey())
    assertEquals(
      audited(account.accountId),
      List("reminders:pause:", "reminders:turn_off:report_daily", "reminders:turn_on:report_daily")
    )

  test("quiet hours turned off in the app are off for the prompts, and the day keeps them off"):
    val (account, token) = user()
    val read = get("/api/v1/notification-settings", token)
    val off = patch("/api/v1/notification-settings", ujson.Obj("discreet" -> false), token, ifMatch(read))
    assertEquals(off.status, 200, off.body)
    assert(!off.json.obj.contains("quietHours"), off.body)
    val day = get("/api/v1/reminders/day", token)
    assertEquals((day.json("quietStart").str, day.json("quietEnd").str), ("00:00", "00:00"))
    val late = post("/api/v1/reminders/plans", ujson.Obj("presetId" -> "report.daily", "at" -> "23:30"), token, newKey())
    assertEquals(late.status, 200, late.body)
    val edited = day.json.obj.clone()
    edited.remove("version")
    edited.remove("saved")
    edited("wake") = "06:30"
    val saved = patch("/api/v1/reminders/day", ujson.Obj.from(edited), token, ifMatch(day))
    assertEquals(saved.status, 200, saved.body)
    assertEquals(saved.json("quietStart").str, "00:00")
    edited("quietStart") = "08:00"
    edited("quietEnd") = "08:00"
    assertEquals(
      patch("/api/v1/reminders/day", ujson.Obj.from(edited), token, ifMatch(saved)).fieldErrors,
      List("quietStart" -> "quiet_hours_empty")
    )
    assertEquals(
      audited(account.accountId),
      List("reminders:turn_on:report_daily", "settings:update:quiet_hours")
    )

  test("a custom water interval is validated field by field"):
    val (_, token) = user(ConsentPurpose.Hydration)
    val bad = ujson.Obj("presetId" -> "water.custom", "everyMinutes" -> 5, "from" -> "9", "until" -> "17:00")
    assertEquals(
      post("/api/v1/reminders/plans", bad, token, newKey()).fieldErrors.toSet,
      Set("from" -> "invalid", "everyMinutes" -> "out_of_range")
    )
    val good = ujson.Obj("presetId" -> "water.custom", "everyMinutes" -> 45, "from" -> "09:00", "until" -> "17:00")
    val on = post("/api/v1/reminders/plans", good, token, newKey())
    assertEquals(kind(on.json, "water")("presetName").str, "Custom interval")

  test("the day profile is edited on the version the client read, and moves the plans that use it"):
    val (_, token) = user(ConsentPurpose.Hydration)
    turnOn(token, "water.work_hours_30")
    val read = get("/api/v1/reminders/day", token)
    assertEquals(read.status, 200, read.body)
    assert(!read.json.obj.contains("saved"), "a day never saved is the default, and set-up offers it")
    val edited = read.json.obj.clone()
    edited.remove("version")
    edited("workStart") = "10:00"
    edited("workEnd") = "19:00"
    val saved = patch("/api/v1/reminders/day", ujson.Obj.from(edited), token, ifMatch(read))
    assertEquals(saved.status, 200, saved.body)
    assertEquals(saved.json("workStart").str, "10:00")
    assertEquals(saved.json("saved").bool, true)
    assertEquals(get("/api/v1/reminders", token).json("day")("saved").bool, true)
    assertProblem(patch("/api/v1/reminders/day", ujson.Obj.from(edited), token, ifMatch(read)), 412, "version_conflict")
    val next = Instant.parse(kind(get("/api/v1/reminders", token).json, "water")("nextAt").str)
    assertEquals(next.atZone(java.time.ZoneId.of("Europe/Kyiv")).toLocalTime.toString, "10:30")
    edited("workEnd") = "08:00"
    edited("wake") = "7am"
    assertEquals(
      patch("/api/v1/reminders/day", ujson.Obj.from(edited), token, ifMatch(saved)).fieldErrors,
      List("wake" -> "invalid")
    )

  test("pause and resume every prompt; the timeline of tomorrow lists the plans outside quiet hours"):
    val (_, token) = user(ConsentPurpose.Hydration)
    turnOn(token, "water.hourly")
    val paused = post("/api/v1/reminders/pause", ujson.Obj("hours" -> 3), token, newKey())
    assertEquals(paused.status, 200, paused.body)
    assert(paused.json.obj.contains("pausedUntil"))
    assertEquals(post("/api/v1/reminders/pause", ujson.Obj("hours" -> 30), token, newKey()).fieldErrors, List("hours" -> "out_of_range"))
    assert(!post("/api/v1/reminders/pause", ujson.Obj("hours" -> 0), token, newKey()).json.obj.contains("pausedUntil"))
    val timeline = get("/api/v1/reminders/timeline", token)
    assertEquals(timeline.status, 200, timeline.body)
    val entries = timeline.json("entries").arr
    assertEquals(entries.size, 12, "every hour from 09:00 to 20:00")
    assert(entries.forall(_("kind").str == "water"))

  test("a Ukrainian account reads tomorrow's medication reminders under the Ukrainian name of the area (G2.22)"):
    val (account, token) = user(ConsentPurpose.Medication)
    val everyDay = Rule.FixedTimes(List(SlotGroup(Weekday.values.toList, List(HhMm.unsafe("09:00")))))
    fixtures.schedule(clock, account.accountId, "Vitamin D", everyDay, ZoneId.of("Europe/Kyiv"))
    val read = get("/api/v1/settings", token)
    val body = ujson.Obj("language" -> "uk", "timeZone" -> "Europe/Kyiv", "imageTheme" -> "auto")
    assertEquals(patch("/api/v1/settings", body, token, ifMatch(read)).status, 200)
    val entries = get("/api/v1/reminders/timeline", token).json("entries").arr.filter(_("kind").str == "medication")
    assert(entries.nonEmpty, "the schedule reminds tomorrow")
    assertEquals(entries.map(_("name").str).distinct.toList, List("Ліки"))

  test("one account's plans are never another's"):
    val (_, mine) = user(ConsentPurpose.Hydration)
    val (_, theirs) = user(ConsentPurpose.Hydration)
    turnOn(mine, "water.work_hours_30")
    assert(!kind(get("/api/v1/reminders", theirs).json, "water").obj.contains("presetId"))
    assertEquals(get("/api/v1/reminders", "").status, 401)
