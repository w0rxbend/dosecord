package dosegram.api

import dosegram.api.ApiSuite.TelegramAccount
import dosegram.core.ports.ConsentPurpose

import java.time.Duration
import java.time.Instant

/** `GET /sleep/nights` (supervisor decision, 2026-11-28): the last 30 nights as `/sleep history` shows them, from the
  * same source (`SleepService.nights`): each sleep day oldest first with its night and naps, the usual times behind
  * the 14-night gate, and the chat's lines. Behind the `sleep` consent; no value is a score or a judgement.
  */
final class SleepNightsApiSuite extends ApiSuite:

  /** A fresh account at 10:00 in Kyiv of a new day: the suite shares one clock. */
  private def sleeper(): (TelegramAccount, String) =
    startNewDay()
    clock.at = clock.now().plus(Duration.ofHours(3))
    val account = accountWithoutConsent("Europe/Kyiv")
    fixtures.grant(account.accountId, ConsentPurpose.Sleep)
    (account, login(account))

  private def entry(token: String, kind: String, onset: Instant, wake: Instant): Unit =
    val body = ujson.Obj("kind" -> kind, "onsetAt" -> onset.toString, "wakeAt" -> wake.toString)
    val reply = post("/api/v1/sleep/episodes", body, token, newKey())
    assertEquals(reply.status, 201, reply.body)

  /** 23:30 to 07:00 in Kyiv, ending `back` days before today; 10:00 today is three hours after 07:00. */
  private def nightEnding(token: String, back: Int): Unit =
    val wake = clock.now().minus(Duration.ofHours(3)).minus(Duration.ofDays(back.toLong))
    entry(token, "night", wake.minus(Duration.ofMinutes(450)), wake)

  test("without nights the 30 days are there with a notice and nothing else"):
    val (_, token) = sleeper()
    val reply = get("/api/v1/sleep/nights", token)
    assertEquals(reply.status, 200, reply.body)
    assertEquals(reply.json("days").arr.size, 30)
    assertEquals(reply.json("nightsRecorded").num.toInt, 0)
    assertEquals(reply.json("notice").str, "No night logged in the last 30 nights.")
    assert(!reply.json.obj.contains("usual"), reply.body)
    assertEquals(reply.json("lines").arr.map(_.str).toList.last, "No night logged in the last 30 nights.")

  test("each night has its clock times, length and place on the axis; a nap stays on its day"):
    val (_, token) = sleeper()
    nightEnding(token, 0)
    entry(token, "nap", clock.now().minus(Duration.ofHours(26)), clock.now().minus(Duration.ofMinutes(25 * 60 + 30)))
    val json = get("/api/v1/sleep/nights", token).json
    val days = json("days").arr
    assertEquals(days.last("night")("bedtime").str, "23:30")
    assertEquals(days.last("night")("wakeTime").str, "07:00")
    assertEquals(days.last("night")("minutes").num.toInt, 450)
    assertEquals(days.last("night")("duration").str, "7 h 30 min")
    assertEquals((days.last("night")("from").num.toInt, days.last("night")("to").num.toInt), (330, 780))
    assert(days.last("text").str.endsWith(": 23:30 to 07:00, 7 h 30 min"), days.last.toString)
    assertEquals(json("naps").num.toInt, 1)
    assertEquals(days.init.last("naps").arr.map(_("bedtime").str).toList, List("08:00"))
    assert(!days.init.last.obj.contains("night"), days.init.last.toString)
    assertEquals(json("usualText").str, "Usual times show from 14 nights; 13 more nights needed.")

  test("from 14 nights the usual times are given with their spread, in the chat's words"):
    val (_, token) = sleeper()
    (0 until 14).foreach(nightEnding(token, _))
    val json = get("/api/v1/sleep/nights", token).json
    assertEquals(json("nightsRecorded").num.toInt, 14)
    assertEquals(json("usual")("bedtime").str, "23:30")
    assertEquals(json("usual")("bedtimeMinute").num.toInt, 1410)
    assertEquals(json("usual")("wakeTime").str, "07:00")
    assertEquals(json("usual")("wakeSpreadMinutes").num.toInt, 0)
    assertEquals(json("usualText").str, "Usual bedtime 23:30, varied by about 0 min · usual wake time 07:00, varied by about 0 min")
    val lines = json("lines").arr.map(_.str).toList
    assertEquals(lines(1), json("summary").str)
    assertEquals(lines(2), json("usualText").str)

  test("with counts off the gate is left out (R-GAM-5); a Ukrainian account reads Ukrainian"):
    val (account, token) = sleeper()
    nightEnding(token, 0)
    uow.transactionAs(account.accountId)(_.accounts.setGamification(account.accountId, false, clock.now()))
    val json = get("/api/v1/sleep/nights", token).json
    assert(!json.obj.contains("usualText"), json.toString)
    assert(!json("summary").str.contains("more"), json.toString)
    uow.transactionAs(account.accountId)(tx =>
      tx.accounts.saveSettings(
        account.accountId,
        tx.accounts.settingsOf(account.accountId).get.copy(locale = Some("uk")),
        clock.now()
      )
    )
    val uk = get("/api/v1/sleep/nights", login(account)).json
    assert(uk("lines").arr.head.str.startsWith("Сон, останні 30 ночей"), uk.toString)

  test("without the sleep consent the route is refused"):
    startNewDay()
    val account = accountWithoutConsent("Europe/Kyiv")
    val reply = get("/api/v1/sleep/nights", login(account))
    assertEquals((reply.status, reply.code), (403, "consent_required"), reply.body)
    assertEquals(reply.json("purpose").str, "sleep")
