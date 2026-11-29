package dosegram.api

import dosegram.api.ApiSuite.TelegramAccount
import dosegram.core.application.mood.CheckIn
import dosegram.core.application.nutrition.LogMeal
import dosegram.core.application.nutrition.MealInput
import dosegram.core.domain.EntryDay
import dosegram.core.domain.EntrySource
import dosegram.core.domain.copy.InsightPhrases
import dosegram.core.domain.mood.Valence
import dosegram.core.domain.nutrition.MealType
import dosegram.core.ports.ConsentNotice
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ConsentTaps

import java.time.LocalDate
import java.time.ZoneOffset

/** The pattern cards of the Mini App's patterns (supervisor decision, 2026-11-28; VISUALS section 8.4, IMG-13): every
  * insight the engine shows has one, from the core's one pattern card: its two rows with what each counts, the period,
  * the sentence with its fixed closing sentence as the card's name, and a table. IR-05 is the days with every planned
  * meal logged against the other days with a meal, only with the cross-domain consent. Without a pattern, the list says
  * which areas a pattern could read are not turned on.
  */
final class PatternCardApiSuite extends ApiSuite:

  private def grant(account: TelegramAccount, purposes: ConsentPurpose*): Unit =
    val notice = ConsentNotice(1, "seeded for the test", "en")
    purposes.foreach(tracking.consents.grant(account.accountId, _, notice, ConsentTaps(clock.now(), clock.now())))

  /** On 20 days before today: every planned meal and a pleasant check-in on even days, lunch and a neutral one on odd. */
  private def seed(account: TelegramAccount): Unit =
    val now = clock.now()
    try
      (1 to 20).foreach: back =>
        val day = LocalDate.of(2026, 11, 13).minusDays(back.toLong)
        clock.at = day.atTime(12, 0).toInstant(ZoneOffset.UTC)
        val everything = back % 2 == 0
        val meals = if everything then List(MealType.Breakfast, MealType.Lunch, MealType.Dinner) else List(MealType.Lunch)
        meals.foreach: meal =>
          val command = LogMeal(account.accountId, MealInput(meal, None, None), EntrySource.MiniApp, s"t:${java.util.UUID.randomUUID()}")
          assert(uow.transactionAs(account.accountId)(tracking.nutritionService.log(_, command)).isRight)
        val valence = Valence.of(if everything then 4 else 3).get
        val checkIn = CheckIn(account.accountId, valence, None, Nil, EntryDay.Today, EntrySource.MiniApp, s"t:${day}")
        assert(tracking.moods.checkIn(checkIn).isRight)
    finally clock.at = now

  private def items(account: TelegramAccount): List[ujson.Value] =
    val list = get("/api/v1/insights/correlations", login(account))
    assertEquals(list.status, 200, list.body)
    list.json("items").arr.toList

  test("IR-05 has a pattern card: each group's mood mean with its days, from the groups of its sentence"):
    val account = accountWithoutConsent()
    grant(account, ConsentPurpose.Nutrition, ConsentPurpose.Mood, ConsentPurpose.CrossDomainPatterns)
    seed(account)
    val pattern = items(account).find(_("id").str.startsWith("IR-05")).getOrElse(fail("IR-05 is not shown"))
    val card = pattern("chart")
    assertEquals(card("summary").str, pattern("text").str, "the card's accessible name is the pattern's sentence")
    assertEquals(
      card("table")("rows").arr.map(_.arr.map(_.str).toList).toList.map(_.take(2)),
      List(List("Every planned meal logged", "10 days"), List("Other days with a meal logged", "10 days"))
    )
    assertEquals(card("marks").arr.size, 2)
    assert(card("marks").arr(0).str.startsWith("Every planned meal logged: "), card("marks").toString)
    val dots = card("scene")("nodes").arr.filter(_("shape").str == "circle")
    assertEquals(dots.size, 2)
    assert(dots(0)("x").num > dots(1)("x").num, "the group with the higher mean sits further along the scale")
    assertEquals(InsightPhrases.violations(pattern.render()), Nil)

  /** A check-in at noon on each of the `days` before today, at the level `valence` gives the day. */
  private def moods(account: TelegramAccount, days: Range)(valence: LocalDate => Int): Unit =
    val now = clock.now()
    try
      days.foreach: back =>
        val day = LocalDate.of(2026, 11, 13).minusDays(back.toLong)
        clock.at = day.atTime(12, 0).toInstant(ZoneOffset.UTC)
        val level = Valence.of(valence(day)).get
        val checkIn = CheckIn(account.accountId, level, None, Nil, EntryDay.Today, EntrySource.MiniApp, s"m:$day")
        assert(tracking.moods.checkIn(checkIn).isRight)
    finally clock.at = now

  private def list(account: TelegramAccount): ujson.Value =
    val reply = get("/api/v1/insights/correlations", login(account))
    assertEquals(reply.status, 200, reply.body)
    reply.json

  private def rows(card: ujson.Value): List[List[String]] =
    card("table")("rows").arr.map(_.arr.map(_.str).toList).toList

  test("every shown insight has a card with its period, its counts, its sentence as its name and its table"):
    val account = accountWithoutConsent()
    grant(account, ConsentPurpose.Mood, ConsentPurpose.CrossDomainPatterns)
    val weekend = Set(java.time.DayOfWeek.SATURDAY, java.time.DayOfWeek.SUNDAY)
    // The 27 days before today in the 28-day window: 19 work days and 8 free days.
    moods(account, 1 to 28)(day => if weekend(day.getDayOfWeek) then 5 else 3)
    val items = list(account)("items").arr.toList
    assert(items.nonEmpty, items.toString)
    items.foreach: item =>
      val card = item("chart")
      assertEquals(card("summary").str, item("text").str, item("id").str)
      assert(item("period").str.startsWith("Period: "), item.toString)
      assertEquals(card("marks").arr.size, 2, item("id").str)
      assertEquals(rows(card).size, 2, item("id").str)
      assertEquals(card("scene")("nodes").arr.count(_("shape").str == "circle"), 2, item("id").str)
      assertEquals(InsightPhrases.violations(item.render()), Nil)
    val workDays = items.find(_("id").str == "IR-06.DailyMoodMean").getOrElse(fail(s"IR-06 is not shown: $items"))
    assertEquals(rows(workDays("chart")).map(_.take(2)), List(List("Work days", "19 days"), List("Free days", "8 days")))
    assertEquals(workDays("evidence").str, "Work days: 19 days. Free days: 8 days.")

  test("the last 7 days against the user's own earlier weeks (IR-11) has its card, without the cross-domain consent"):
    val account = accountWithoutConsent()
    grant(account, ConsentPurpose.Mood)
    moods(account, 0 until 35)(day => if day.isAfter(LocalDate.of(2026, 11, 6)) then 5 else 3)
    val body = list(account)
    val weeks = body("items").arr.find(_("id").str == "IR-11.MoodLevel").getOrElse(fail(body.toString))
    assertEquals(rows(weeks("chart")).map(_.head), List("Last 7 days", "Your previous 4 weeks"))
    assert(weeks("period").str.startsWith("Period: the last 7 days"), weeks.toString)
    assert(weeks("text").str.endsWith("This is a count over your own records. It cannot show a cause."), weeks.toString)

  test("with no pattern the list says which areas a pattern could read are not turned on"):
    val account = accountWithoutConsent()
    grant(account, ConsentPurpose.Medication, ConsentPurpose.Hydration)
    val body = list(account)
    assertEquals(body("items").arr.size, 0)
    assertEquals(body("areasOff").str, "Patterns read only the areas you turned on. Not on: Mood, Sleep, Food.")

  test("the cards and the empty state answer in Ukrainian (G2.22)"):
    val account = accountWithoutConsent()
    grant(account, ConsentPurpose.Mood)
    moods(account, 0 until 35)(day => if day.isAfter(LocalDate.of(2026, 11, 6)) then 5 else 3)
    val token = login(account)
    val read = get("/api/v1/settings", token)
    val language = ujson.Obj("language" -> "uk", "timeZone" -> "UTC", "imageTheme" -> "auto")
    assertEquals(patch("/api/v1/settings", language, token, ifMatch(read)).status, 200)
    val reply = get("/api/v1/insights/correlations", token)
    assertEquals(reply.status, 200, reply.body)
    val weeks = reply.json("items").arr.find(_("id").str == "IR-11.MoodLevel").getOrElse(fail(reply.body))
    assertEquals(rows(weeks("chart")).map(_.head), List("Останні 7 днів", "Ваші попередні 4 тижні"))
    assert(weeks("period").str.startsWith("Період: "), weeks.toString)
    assertEquals(reply.json.obj.get("areasOff"), None, "a pattern is shown, so the empty state says nothing")
    List("days", "weeks", "Last", "Average", "Group").foreach(word => assert(!weeks.render().contains(word), word))

  test("without the cross-domain consent there is no IR-05 and no card"):
    val account = accountWithoutConsent()
    grant(account, ConsentPurpose.Nutrition, ConsentPurpose.Mood)
    seed(account)
    assert(!items(account).exists(_("id").str.startsWith("IR-05")))
end PatternCardApiSuite
