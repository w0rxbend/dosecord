package dosegram.app

import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.DoseBuckets
import dosegram.core.domain.insights.DoseSlot
import dosegram.core.domain.insights.Insight
import dosegram.core.domain.insights.InsightRule as CoreRule
import dosegram.core.domain.insights.InsightSource
import dosegram.core.domain.insights.MedicationDay
import dosegram.core.domain.insights.MonthFigures
import dosegram.core.domain.insights.MonthStats
import dosegram.core.domain.insights.MoodDay
import dosegram.core.domain.insights.PatternCards
import dosegram.core.domain.insights.PatternEvidence
import dosegram.core.domain.insights.PatternRow
import dosegram.core.domain.insights.SleepRegularityFigures
import dosegram.core.domain.insights.TrendDomain
import dosegram.core.domain.insights.YearFigures
import dosegram.core.domain.insights.YearStats
import dosegram.core.ports.DoseMark
import dosegram.core.ports.MonthCardView
import dosegram.core.ports.WeekCardView
import dosegram.render.blob.MoodState
import dosegram.render.card.CalendarData
import dosegram.render.card.DayAdherence
import dosegram.render.card.DoseCounts
import dosegram.render.card.DoseTime
import dosegram.render.card.InsightData
import dosegram.render.card.InsightGroup
import dosegram.render.card.InsightRule
import dosegram.render.card.MealDay
import dosegram.render.card.MonthData
import dosegram.render.card.MonthDaysData
import dosegram.render.card.MonthFoodDay
import dosegram.render.card.MonthMeals
import dosegram.render.card.MonthMotionData
import dosegram.render.card.MonthNightsData
import dosegram.render.card.MonthPosterData
import dosegram.render.card.MonthWaterDay
import dosegram.render.card.MonthWeek
import dosegram.render.card.MoodCalendarData
import dosegram.render.card.MotionMood
import dosegram.render.card.MotionSeries
import dosegram.render.card.PosterDay
import dosegram.render.card.SleepEvidence
import dosegram.render.card.SleepNightBar
import dosegram.render.card.SleepRegularityData
import dosegram.render.card.TrendScale
import dosegram.render.card.WaterProgress
import dosegram.render.card.WeekData
import dosegram.render.card.YearCard
import dosegram.render.card.YearStripData
import dosegram.render.card.YearStripRow
import dosegram.render.card.YearWeek
import dosegram.render.chart.DoseStatus
import dosegram.render.copy.GoalDays
import dosegram.render.tokens.Domain

import java.time.DayOfWeek
import java.time.LocalDate

/** The view models of the report cards, built from the core's figures (ADR-022: the core never sees the renderer).
  * Every figure here is one the core computed; this object only changes its shape. A domain the core left out (no
  * consent, or below its gate) has no row and no panel.
  */
object ReportCards:

  private val WeekStart = DayOfWeek.MONDAY

  /** The renderer's domain of a trend's or a comparison's area, and how its values are drawn: mood on its 1 to 5 scale,
    * every other area from zero (IMG-23, IMG-27).
    */
  def trendDomain(domain: TrendDomain): (Domain, TrendScale) =
    domain match
      case TrendDomain.Medication => Domain.Medication -> TrendScale.FromZero
      case TrendDomain.Hydration  => Domain.Water -> TrendScale.FromZero
      case TrendDomain.Mood       => Domain.Mood -> TrendScale.Levels
      case TrendDomain.Sleep      => Domain.Sleep -> TrendScale.FromZero
      case TrendDomain.Nutrition  => Domain.Food -> TrendScale.FromZero

  /** IMG-13 of any insight the engine shows (supervisor decision, 2026-11-28), its figures from the core's one pattern
    * card, so the image and the Mini App's card show the same values as the sentence.
    */
  def insight(insight: Insight): InsightData =
    val card = PatternCards.of(insight)
    val rule = insight match
      case Insight.Pattern(shown, _)    => patternRule(shown.rule)
      case Insight.Timing(statement, _) =>
        InsightRule.DoseTimes(doseTime(statement.highest.slot), doseTime(statement.lowest.slot))
      case Insight.Baseline(statement, _) => InsightRule.OwnWeeks(areaOf(card.source), statement.weeks)
    InsightData(rule, card.window.start, card.window.end, insightGroup(card.first), insightGroup(card.second))

  private def patternRule(rule: CoreRule): InsightRule =
    rule match
      case CoreRule.WaterGoalAndMood    => InsightRule.WaterGoalMood
      case CoreRule.SleepGoalAndMood    => InsightRule.SleepGoalMood
      case CoreRule.BedtimeAndMood      => InsightRule.BedtimeMood
      case CoreRule.WorkDaysAndMood     => InsightRule.WorkDayMood
      case CoreRule.WorkDaysAndSleep    => InsightRule.WorkDaySleep
      case CoreRule.WorkDaysAndWater    => InsightRule.WorkDayWater
      case CoreRule.PlannedMealsAndMood => InsightRule.PlannedMealsMood

  private def doseTime(slot: DoseSlot): DoseTime =
    slot match
      case DoseSlot.Morning => DoseTime.Morning
      case DoseSlot.Midday  => DoseTime.Midday
      case DoseSlot.Evening => DoseTime.Evening
      case DoseSlot.Night   => DoseTime.Night

  private def areaOf(source: InsightSource): Domain =
    source match
      case InsightSource.Sleep                         => Domain.Sleep
      case InsightSource.Hydration                     => Domain.Water
      case InsightSource.Medication                    => Domain.Medication
      case InsightSource.Nutrition                     => Domain.Food
      case InsightSource.Mood | InsightSource.Calendar => Domain.Mood

  /** A row of the core's card as the renderer's group: IR-07 carries its late count out of the answered doses. */
  private def insightGroup(row: PatternRow): InsightGroup =
    row.evidence match
      case PatternEvidence.Doses(late, answered) => InsightGroup(answered, late.toDouble)
      case PatternEvidence.Days(n)               => InsightGroup(n, row.value)
      case PatternEvidence.Nights(n)             => InsightGroup(n, row.value)
      case PatternEvidence.Weeks(n)              => InsightGroup(n, row.value)

  /** Page 1 of IMG-05: a domain has a row only when it met the section gate of R-INS-11. */
  def monthPage(figures: MonthFigures): MonthData =
    val weeks = figures.weeks.toVector.map { week =>
      MonthWeek(
        doses = Option.when(!week.doses.isEmpty)(counts(week.doses)),
        waterMeanMl = week.waterMeanMl.shown,
        mood = week.moodMean.shown.map(mean => moodState(mean, None)),
        sleepMeanMinutes = week.sleepMeanMinutes.shown.map(minutes => Math.round(minutes).toInt),
        mealsLogged = mealsIn(figures, week.days)
      )
    }
    MonthData(
      month = figures.month,
      daysWithRecords = figures.daysWithRecords,
      weeks = weeks,
      doses = figures.medication.filter(_.meetsGate).map(domain => counts(domain.figures.total.buckets)),
      water = figures.hydration.filter(_.meetsGate).flatMap(_.figures.goalDays.flatMap(_.shown)).map { ratio =>
        GoalDays(ratio.numerator, ratio.denominator)
      },
      moodCheckInDays = figures.mood.filter(_.meetsGate).map(_.figures.checkInDays),
      sleep = figures.sleep
        .filter(_.meetsGate)
        .flatMap(domain =>
          domain.figures.averageMinutes.shown.map(mean => (Math.round(mean).toInt, domain.figures.nights))
        ),
      previousAdherence = figures.previousAdherence.shown.map(_.percent),
      meals = figures.food.filter(_.meetsGate).map(domain => MonthMeals(domain.figures.meals, domain.figures.snacks)),
      outageOnlyDays = figures.outageOnlyDays
    )

  /** The meals logged of a week of the month (VISUALS 7.5); `None` for a week without a meal, drawn as a dotted slot.
    */
  private def mealsIn(figures: MonthFigures, week: DateRange): Option[Int] =
    figures.food.filter(_.meetsGate).flatMap { _ =>
      val days = week.dates.flatMap(figures.mealDays.get).filter(_.meals > 0)
      Option.when(days.nonEmpty)(days.map(_.mainMeals).sum)
    }

  /** Page 2: the adherence calendar and the mood calendar; each only for a domain that met its gate. */
  def monthDays(figures: MonthFigures, view: MonthCardView): MonthDaysData =
    val month = figures.month
    val dates = MonthStats.window(month).dates
    val calendar = figures.medication.filter(_.meetsGate).map { domain =>
      CalendarData(
        month,
        WeekStart,
        Some(view.today),
        None,
        dates.toVector.map(date => dayAdherence(domain.figures.days.get(date))),
        domain.figures.total.buckets.unknown
      )
    }
    val mood = figures.mood.filter(_.meetsGate).map { _ =>
      MoodCalendarData(month, WeekStart, dates.toVector.map(date => figures.moodDays.get(date).map(dayMood)))
    }
    MonthDaysData(month, calendar, mood)

  /** IMG-24: each day of the month with its recorded areas among water, food and sleep (VISUALS section 7.1) and its
    * mood, for the areas the account shows (a domain without its consent is `None` in the figures). Medication is never
    * on it (VISUALS section 7.3). `None` when none of the four is shown.
    */
  def monthPoster(figures: MonthFigures): Option[MonthPosterData] =
    val tracked = Set(
      Option.when(figures.hydration.isDefined)(Domain.Water),
      Option.when(figures.food.isDefined)(Domain.Food),
      Option.when(figures.sleep.isDefined)(Domain.Sleep),
      Option.when(figures.mood.isDefined)(Domain.Mood)
    ).flatten
    Option.when(tracked.nonEmpty):
      val days = MonthStats.window(figures.month).dates.toVector.map { date =>
        val recorded = Set(
          Option.when(figures.hydrationDays.get(date).exists(_.entries > 0))(Domain.Water),
          Option.when(figures.mealDays.get(date).exists(_.meals > 0))(Domain.Food),
          Option.when(figures.sleepDays.contains(date))(Domain.Sleep)
        ).flatten
        PosterDay(recorded.filter(tracked), figures.moodDays.get(date).filter(_ => tracked(Domain.Mood)).map(dayMood))
      }
      MonthPosterData(figures.month, WeekStart, tracked, days)

  /** IMG-31 (supervisor decision, 2026-11-28): each of mood, water and sleep that met the gate of R-INS-11, as page 2
    * and page 3 draw them, with each day's record and the month's figures. Medication and food are never on it. `None`
    * when none of the three met its gate.
    */
  def monthMotion(figures: MonthFigures): Option[MonthMotionData] =
    val dates = MonthStats.window(figures.month).dates.toVector
    val mood = figures.mood.filter(_.meetsGate).map { domain =>
      MotionMood(dates.map(date => figures.moodDays.get(date).map(dayMood)), domain.figures.checkInDays)
    }
    val water = figures.hydration.filter(_.meetsGate).map { domain =>
      val days = dates.map(date => figures.hydrationDays.get(date).filter(_.entries > 0).map(_.totalMl))
      MotionSeries(days, domain.recordedDays, domain.figures.meanMl.shown)
    }
    val sleep = figures.sleep.filter(_.meetsGate).map { domain =>
      val days = dates.map(date => figures.sleepDays.get(date).map(_.minutes))
      MotionSeries(days, domain.recordedDays, domain.figures.averageMinutes.shown.map(Math.round(_).toInt))
    }
    Option.when(mood.isDefined || water.isDefined || sleep.isDefined):
      MonthMotionData(figures.month, figures.daysWithRecords, mood, water, sleep)

  /** IMG-30 (analytics round 6): each shown area among water, food, sleep and mood with its recorded days per week from
    * the week of 1 January and per month, in the card's order. Medication is never on it (VISUALS section 7.3). `None`
    * when none of the four has a record in the year.
    */
  def year(figures: YearFigures): Option[YearStripData] =
    val window = figures.window
    val areas = Map(
      Domain.Water -> TrendDomain.Hydration,
      Domain.Food -> TrendDomain.Nutrition,
      Domain.Sleep -> TrendDomain.Sleep,
      Domain.Mood -> TrendDomain.Mood
    )
    val shown = YearCard.Order.flatMap(domain => figures.recorded.get(areas(domain)).map(domain -> _))
    val drawn = shown.flatMap(_._2).toSet
    Option.when(drawn.nonEmpty):
      val byWeek = YearStats.weeks(window, WeekStart).map(_.dates)
      def row(domain: Domain, days: Set[LocalDate]): YearStripRow =
        val weeks = byWeek.map(week => YearWeek(week.count(days), week.size)).toVector
        val months = (1 to window.end.getMonthValue).toVector.map(month => days.count(_.getMonthValue == month))
        YearStripRow(domain, weeks, months)
      YearStripData(figures.year, window.start, window.end, WeekStart, shown.map(row), drawn.size)

  /** Page 3: the month's nights, its water and its meals, each only for a domain that met its gate. */
  def monthNights(figures: MonthFigures, view: MonthCardView): MonthNightsData =
    val month = figures.month
    val sleep = for
      domain <- figures.sleep if domain.meetsGate
      nights <- view.sleep
    yield regularity(nights)
    val water = figures.hydration.filter(_.meetsGate).map { _ =>
      MonthStats
        .window(month)
        .dates
        .toVector
        .map(date => figures.hydrationDays.get(date).map(day => MonthWaterDay(day.totalMl, day.goalMl)))
    }
    val food = figures.food.filter(_.meetsGate).map { _ =>
      MonthStats
        .window(month)
        .dates
        .toVector
        .map(date => figures.mealDays.get(date).filter(_.meals > 0).map(day => MonthFoodDay(day.mainMeals, day.snacks)))
    }
    MonthNightsData(month, sleep, water, food)

  def regularity(view: SleepRegularityFigures): SleepRegularityData =
    SleepRegularityData(
      from = view.window.start,
      to = view.window.end,
      bars = view.bars.map(bar => SleepNightBar(bar.date, bar.fromMinute, bar.toMinute, bar.isNap)).toVector,
      nights = view.nights,
      averageMinutes = view.averageMinutes,
      bedtimeSpreadMinutes = view.bedtimeSpreadMinutes,
      wakeSpreadMinutes = view.wakeSpreadMinutes,
      typicalBedtime = view.typicalBedtime,
      typicalWake = view.typicalWake,
      goalMinutes = view.goalMinutes
    )

  /** IMG-04: seven days, each domain the core showed. The card draws water and sleep against the user's own goal, so a
    * week with a recorded day that had no goal leaves that row to the text; food is not tracked yet.
    */
  def week(view: WeekCardView): WeekData =
    WeekData(
      from = view.from,
      medication = view.doses.map(_.toVector.map(_.toVector.map(statusOf))),
      water = view.water.filter(_.flatten.forall(_.goalMl.isDefined)).map { days =>
        days.toVector.map(_.flatMap(day => day.goalMl.map(WaterProgress(day.totalMl, _))))
      },
      food = view.food.map(_.toVector.map(_.map(day => MealDay(day.mainMeals, day.snacks)))),
      mood = view.mood.map(_.toVector.map(_.map(day => moodState(day.mean, day.energyMean)))),
      sleep = view.sleep.filter(_.flatten.forall(_.goalMinutes.isDefined)).map { nights =>
        nights.toVector.map {
          case Some(night) => night.goalMinutes.fold(SleepEvidence.NoRecord)(SleepEvidence.Recorded(night.minutes, _))
          case None        => SleepEvidence.NoRecord
        }
      }
    )

  /** The quantised state of a daily mean on the stored 1 to 5 scale (VISUALS section 4.2, `v = (m - 3) / 2`), with the
    * energy mean on the same scale when the day has one, else the middle level.
    */
  def moodState(mean: Double, energy: Option[Double]): MoodState =
    MoodState.quantised((mean - 3) / 2, energy.fold(0.5)(value => (value - 1) / 4))

  private def dayMood(day: MoodDay): MoodState = moodState(day.mean, day.energyMean)

  private def counts(buckets: DoseBuckets): DoseCounts =
    val resolved = buckets.resolved
    DoseCounts(resolved.taken, resolved.skipped, resolved.missed, 0, buckets.unknown, buckets.asNeeded)

  private def dayAdherence(day: Option[MedicationDay]): DayAdherence =
    day.map(_.total) match
      case None                                           => DayAdherence.NothingScheduled
      case Some(buckets) if buckets.resolved.resolved > 0 =>
        DayAdherence.Resolved(buckets.resolved.taken, buckets.resolved.resolved, buckets.missed > 0)
      case Some(buckets) if buckets.open > 0    => DayAdherence.Open
      case Some(buckets) if buckets.unknown > 0 => DayAdherence.NotKnown
      case Some(_)                              => DayAdherence.NothingScheduled

  private def statusOf(mark: DoseMark): DoseStatus =
    mark match
      case DoseMark.TakenOnTime  => DoseStatus.TakenOnTime
      case DoseMark.TakenLate    => DoseStatus.TakenLate
      case DoseMark.Skipped      => DoseStatus.Skipped
      case DoseMark.NotConfirmed => DoseStatus.Missed
      case DoseMark.NoRecord     => DoseStatus.Unknown
      case DoseMark.Open         => DoseStatus.Open
end ReportCards
