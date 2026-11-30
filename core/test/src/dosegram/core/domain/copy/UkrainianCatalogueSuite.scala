package dosegram.core.domain.copy

/** ROADMAP G2.22: the Ukrainian catalogue. Every key has a Ukrainian value, every value keeps the arguments of its
  * English template, the per-locale lints hold, and button labels fit BOT_UX BUX-KB-01.
  */
class UkrainianCatalogueSuite extends munit.FunSuite:

  private def english: List[CopyEntry] = Lang.within(Lang.En)(Copy.all)
  private def ukrainian: List[CopyEntry] = Lang.within(Lang.Uk)(Copy.all)

  /** Operator alerts go to the owner's chat only and stay English (supervisor decision, 2026-11-14, owner asleep). */
  private def operatorOnly(id: String): Boolean = id.startsWith("ops.")

  /** Entries whose Ukrainian text is the same as the English one on purpose. */
  private val SameInBothLanguages =
    Set("language.name.en", "language.name.uk", "language.changed.en", "language.changed.uk")

  /** Entries whose Ukrainian example leaves out the 12-hour form ("9pm"), so their numbers differ on purpose. */
  private val ExamplesDiffer = Set(
    "wizard.times.prompt",
    "wizard.times.other_prompt",
    "input.time.empty",
    "input.time.not_a_time",
    "input.duration.empty",
    "input.duration.not_a_duration",
    "input.duration.out_of_range"
  )

  /** Entries whose example dose takes its unit word from the dose unit catalogue, so the Ukrainian example reads
    * "1000 МО" where the English reads "1000 IU" (verification of 2026-11-28). Their numbers still match.
    */
  private val UnitsFromCatalogue =
    Set("wizard.add.placeholder.dose", "wizard.confirm.card", "wizard.confirm.card.as_needed")

  private val Cyrillic = "\\p{IsCyrillic}".r

  test("the locale follows the account's choice, then the client's language tag, then English (R-LOC-1)"):
    assertEquals(Lang.resolve(Some("uk"), Some("en")), Lang.Uk)
    assertEquals(Lang.resolve(Some("en"), Some("uk")), Lang.En)
    assertEquals(Lang.resolve(None, Some("uk-UA")), Lang.Uk)
    assertEquals(Lang.resolve(None, Some("uk_UA")), Lang.Uk)
    assertEquals(Lang.resolve(None, Some("de")), Lang.En)
    assertEquals(Lang.resolve(Some("fr"), None), Lang.En)
    assertEquals(Lang.resolve(None, None), Lang.En)

  test("copy outside a binding is English, and a binding ends with its body"):
    assertEquals(Lang.current, Lang.En)
    assertEquals(Lang.within(Lang.Uk)(Labels.Back), "Назад")
    assertEquals(Labels.Back, "Back")

  test("Ukrainian plural categories: one, few, many for whole numbers and other for fractions (R-LOC-3)"):
    val cases = List(
      0L -> PluralCategory.Many,
      1L -> PluralCategory.One,
      2L -> PluralCategory.Few,
      4L -> PluralCategory.Few,
      5L -> PluralCategory.Many,
      11L -> PluralCategory.Many,
      12L -> PluralCategory.Many,
      14L -> PluralCategory.Many,
      21L -> PluralCategory.One,
      22L -> PluralCategory.Few,
      25L -> PluralCategory.Many,
      101L -> PluralCategory.One,
      111L -> PluralCategory.Many,
      1001L -> PluralCategory.One
    )
    cases.foreach((n, category) => assertEquals(Plural.category(Lang.Uk, n), category, clue(n)))
    assertEquals(Plural.categoryOf(Lang.Uk, BigDecimal("1.5")), PluralCategory.Other)
    assertEquals(Plural.categoryOf(Lang.Uk, BigDecimal("3.0")), PluralCategory.Few)
    assertEquals(Plural.category(Lang.En, 1), PluralCategory.One)
    assertEquals(Plural.category(Lang.En, 2), PluralCategory.Other)

  test("a Ukrainian count takes the form of its number"):
    val days = UkNouns.Days
    assertEquals(List(1L, 2L, 5L, 21L, 22L, 11L).map(days.count), List("1 день", "2 дні", "5 днів", "21 день", "22 дні", "11 днів"))
    assertEquals(days.of(PluralCategory.Other), "дня")

  test("a count after \"раз на\" and after \"з\" takes the case of its number"):
    Lang.within(Lang.Uk):
      val from = java.time.LocalDate.of(2026, 11, 16)
      assert(MedicationDepthCopy.everyNDays(3, from).startsWith("раз на 3 дні,"), MedicationDepthCopy.everyNDays(3, from))
      assert(MedicationDepthCopy.everyNDays(5, from).startsWith("раз на 5 днів,"))
      assert(MedicationDepthCopy.everyNDays(21, from).startsWith("раз на 21 день,"))
      val end = java.time.LocalDate.parse("2026-11-07")
      val days = List.tabulate(21)(back => end.minusDays(back.toLong) -> dosegram.core.domain.insights.HydrationDay(1500, 3, Some(1000))).toMap
      val water = dosegram.core.domain.insights.HydrationStats.period(days, dosegram.core.domain.insights.DateRange.endingOn(end, 30))
      val line = TrendCopy.water(30, water)
      assert(line.contains("з 21 дня із записами"), line)

  test("numbers use the decimal separator of the locale (R-LOC-4)"):
    assertEquals(Lang.within(Lang.En)(WaterCopy.volume(1250)), "1.25 l")
    assertEquals(Lang.within(Lang.Uk)(WaterCopy.volume(1250)), "1,25 л")

  test("every English key has a Ukrainian value (R-LOC-2)"):
    assertEquals(ukrainian.map(_.id), english.map(_.id))
    val en = english.map(e => e.id -> e.text).toMap
    val untranslated = ukrainian.filterNot(e => operatorOnly(e.id) || SameInBothLanguages(e.id)).collect {
      case entry if entry.text == en(entry.id) || Cyrillic.findFirstIn(entry.text).isEmpty => entry.id
    }
    assertEquals(untranslated, Nil)

  test("every Ukrainian value keeps the numbers and the user's words of its English template"):
    val en = english.map(e => e.id -> e.text).toMap
    def numbers(text: String): List[String] = "\\d+".r.findAllIn(text).toList.sorted
    val userWords = List("Vitamin D", "Vitamin C", "1000 IU", "Europe/Kyiv", "Atlantis", "/water", "/mood", "/sleep")
    val mismatched = ukrainian.filterNot(e => ExamplesDiffer(e.id)).flatMap { entry =>
      val english = en(entry.id)
      val numbersDiffer = Option.when(numbers(english) != numbers(entry.text))(s"${entry.id}: numbers")
      val wordsLost = userWords.filter(word =>
        english.contains(word) && !entry.text.contains(word) && !UnitsFromCatalogue(entry.id)
      )
      numbersDiffer.toList ++ wordsLost.map(word => s"${entry.id}: '$word'")
    }
    assertEquals(mismatched, Nil)

  test("the Ukrainian dose example uses the unit the catalogue renders, and reads back as that unit"):
    val example = Lang.within(Lang.Uk)(WizardCopy.dosePlaceholder)
    assertEquals(example, "напр. 1000 МО")
    assertEquals(Lang.within(Lang.En)(WizardCopy.dosePlaceholder), "e.g. 1000 IU")
    val (amount, unit) = dosegram.core.domain.input.DoseText.parse(example.stripPrefix("напр. "))
    assertEquals((amount, unit.flatMap(DoseUnits.of).map(_.code)), (Some(BigDecimal(1000)), Some("IU")))
    assertEquals(Lang.within(Lang.Uk)(DoseUnits.doseText(amount, unit)), Some("1000 МО"))

  test("the Ukrainian confirm card samples show the example dose through the unit catalogue"):
    val uk = ukrainian.map(e => e.id -> e.text).toMap
    val en = english.map(e => e.id -> e.text).toMap
    List("wizard.confirm.card", "wizard.confirm.card.as_needed").foreach: id =>
      assert(uk(id).contains("Vitamin D 1000 МО"), s"$id: ${uk(id)}")
      assert(!uk(id).contains("IU"), s"$id: ${uk(id)}")
      assert(en(id).contains("Vitamin D 1000 IU"), s"$id: ${en(id)}")

  test("no Ukrainian entry contains a forbidden phrase, and a seeded one is caught (R-LOC-8)"):
    val violations = ukrainian.flatMap(e => ForbiddenPhrases.violations(e.text).map(p => s"${e.id}: '$p'"))
    assertEquals(violations, Nil)
    assert(ForbiddenPhrases.violations("Прийміть зараз подвійну дозу.").nonEmpty)
    assert(ForbiddenPhrases.violations("Ви знову забули.").nonEmpty)
    assertEquals(ForbiddenPhrases.violations("Записано о 09:03."), Nil)

  test("the Ukrainian statistics, insight and mood entries are free of causal and evaluative words"):
    val linted = ukrainian.filter(e => Set("stats", "insight", "mood")(e.id.takeWhile(_ != '.')))
    assert(linted.nonEmpty)
    val violations = linted.flatMap(e => InsightPhrases.violations(e.text).map(p => s"${e.id}: '$p'"))
    assertEquals(violations, Nil)
    assert(InsightPhrases.violations("Вода покращує ваш настрій.").nonEmpty)
    assert(InsightPhrases.violations("Вам варто пити більше.").nonEmpty)
    assertEquals(InsightPhrases.violations("Це порівняння ваших власних днів. Воно не показує причину."), Nil)

  test("every Ukrainian button label fits 24 characters (BOT_UX BUX-KB-01)"):
    val labels = Lang.within(Lang.Uk):
      Labels.entries.map(e => e.id -> e.text) ++
        List(
          "consent.agree" -> ConsentCopy.Agree,
          "consent.not_now" -> ConsentCopy.NotNow,
          "consent.confirm" -> ConsentCopy.Confirm,
          "consent.go_back" -> ConsentCopy.GoBack,
          "water.goal" -> WaterCopy.Goal,
          "water.no_goal" -> WaterCopy.NoGoal,
          "water.image" -> WaterCopy.ShowAsImage,
          "water.preset" -> WaterCopy.preset(250),
          "checkin.energy" -> CheckInCopy.AddEnergy,
          "sleep.night" -> SleepCopy.GoingToSleep,
          "sleep.up" -> SleepCopy.ImUp,
          "food.edit" -> FoodCopy.EditInApp,
          "prompt.snooze" -> PromptCopy.Snooze1h,
          "prompt.pause" -> PromptCopy.PauseToday,
          "prompt.add" -> PromptCopy.AddFromPreset,
          "prompt.day" -> PromptCopy.DayProfile,
          "report.stop" -> ReportCopy.StopThese,
          "report.previous" -> ReportCopy.PreviousMonth,
          "report.patterns" -> ReportCopy.Patterns,
          "statscard.water_week" -> StatsCardCopy.WaterWeek,
          "statscard.sleep_week" -> StatsCardCopy.SleepWeek,
          "statscard.mood_weekday" -> StatsCardCopy.MoodWeekday,
          "stats.compare.button.week" -> CompareCopy.ThisWeek,
          "stats.compare.button.month" -> CompareCopy.ThisMonth,
          "stats.compare.button.pick" -> CompareCopy.PickMonths,
          "stats.compare.button.open" -> CompareCopy.ComparePeriods,
          "stats.rhythm.button" -> RhythmCopy.Rhythm,
          "sleep.history.button" -> NightsCopy.LastNights,
          "stats.compare.button.month_label" -> CompareCopy.monthLabel(java.time.YearMonth.of(2026, 9)),
          "insight.compare" -> InsightCopy.CompareAcrossAreas,
          "export.data" -> ExportCopy.ExportMyData,
          "export.summary" -> ExportCopy.RecordSummary,
          "export.download" -> ExportCopy.DownloadInApp,
          "export.send" -> ExportCopy.SendHere,
          "menu.open_app" -> MenuCopy.openApp,
          "wizard.other_time" -> WizardCopy.otherTime,
          "wizard.change_days" -> WizardCopy.changeDays,
          "wizard.change_timezone" -> WizardCopy.changeTimezoneLabel
        ) ++ MenuCopy.topLevel.map("menu.main" -> _) ++
        IdentityCopy.onboardingButtons.map("onb.button" -> _) ++
        // The withdraw buttons of /privacy and the plans of the water offer and /reminders (walk-through of
        // 2026-11-27: a withdraw label was 35 and a plan 33, and each failed its card).
        dosegram.core.ports.ConsentPurpose.values.toList.map(p => s"privacy.${p.id}.withdraw" -> ConsentCopy.withdrawLabel(p)) ++
        dosegram.core.domain.reminders.PromptPresets.all.map(p => s"prompt.preset.${p.id}" -> PromptCopy.presetName(p.id)) ++
        dosegram.core.domain.nutrition.MealType.values.toList.map(meal => "food.button" -> FoodCopy.label(meal))
    val tooLong = labels.collect { case (id, label) if label.length > 24 => s"$id: '$label' (${label.length})" }
    assertEquals(tooLong, Nil)
  test("the withdraw buttons and the plan names fit 24 characters in English too"):
    val labels = Lang.within(Lang.En):
      dosegram.core.ports.ConsentPurpose.values.toList.map(ConsentCopy.withdrawLabel) ++
        dosegram.core.domain.reminders.PromptPresets.all.map(p => PromptCopy.presetName(p.id))
    assertEquals(labels.filter(_.length > 24), Nil)
end UkrainianCatalogueSuite
