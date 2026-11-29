package dosegram.core.domain.insights

import java.time.LocalDate

/** The pattern card of every insight the engine shows (VISUALS IMG-13 and section 8.4; supervisor decision,
  * 2026-11-28): the two rows of its sentence, each with what it counts and its value, on the scale of its outcome, in the
  * hue of the area the outcome comes from. The chat's image and the Mini App's card are built from this one card.
  */
class PatternCardsSuite extends munit.FunSuite:

  private val today = LocalDate.parse("2026-11-08")
  private val window = DateRange.endingOn(today, 28)

  private def pattern(rule: InsightRule, first: GroupMean, second: GroupMean): Insight =
    Insight.Pattern(Comparison.Shown(rule, first, second, window), 1.0)

  test("a mood rule has its two groups of days on the 1 to 5 scale, in the mood hue"):
    val card = PatternCards.of(pattern(InsightRule.PlannedMealsAndMood, GroupMean(18, 3.8), GroupMean(9, 3.3)))
    assertEquals(card.scale, PatternScale.MoodLevels)
    assertEquals(card.source, InsightSource.Mood)
    assertEquals(card.first, PatternRow(PatternEvidence.Days(18), 3.8))
    assertEquals(card.second, PatternRow(PatternEvidence.Days(9), 3.3))
    assertEquals(card.window, window)

  test("IR-06 on sleep counts nights and draws minutes from zero, in the sleep hue"):
    val card = PatternCards.of(pattern(InsightRule.WorkDaysAndSleep, GroupMean(20, 410), GroupMean(8, 470)))
    assertEquals(card.scale, PatternScale.Minutes)
    assertEquals(card.source, InsightSource.Sleep)
    assertEquals(card.first.evidence, PatternEvidence.Nights(20))

  test("IR-06 on water counts days and draws millilitres from zero, in the water hue"):
    val card = PatternCards.of(pattern(InsightRule.WorkDaysAndWater, GroupMean(20, 2100), GroupMean(8, 1600)))
    assertEquals((card.scale, card.source), (PatternScale.Millilitres, InsightSource.Hydration))

  test("IR-07 counts the doses answered late or not at all out of the answered ones, per time of day"):
    val shown = new TimingStatement.Shown(SlotShare(DoseSlot.Evening, 5, 14), SlotShare(DoseSlot.Morning, 1, 14), window)
    val card = PatternCards.of(Insight.Timing(shown, 1.0))
    assertEquals((card.scale, card.source), (PatternScale.DoseShare, InsightSource.Medication))
    assertEquals(card.first, PatternRow(PatternEvidence.Doses(5, 14), 5.0 / 14))
    assertEquals(card.second, PatternRow(PatternEvidence.Doses(1, 14), 1.0 / 14))

  test("IR-11 sets the recorded days of the last seven beside the earlier weeks, over the five weeks it reads"):
    val shown = new BaselineStatement.Shown(BaselineMetric.SleepMinutes, 425, 385, 3, 6, DateRange.endingOn(today, 7))
    val card = PatternCards.of(Insight.Baseline(shown, 1.0))
    assertEquals((card.scale, card.source), (PatternScale.Minutes, InsightSource.Sleep))
    assertEquals(card.first, PatternRow(PatternEvidence.Days(6), 425.0))
    assertEquals(card.second, PatternRow(PatternEvidence.Weeks(3), 385.0))
    assertEquals(card.window, BaselineStatements.window(today))

  test("IR-11 on water and on mood keeps the scale of its area"):
    def scaleOf(metric: BaselineMetric) =
      PatternCards.of(Insight.Baseline(new BaselineStatement.Shown(metric, 2, 1, 2, 3, DateRange.endingOn(today, 7)), 1))
    assertEquals(scaleOf(BaselineMetric.WaterMillilitres).scale, PatternScale.Millilitres)
    assertEquals(scaleOf(BaselineMetric.MoodLevel).scale, PatternScale.MoodLevels)
    assertEquals(scaleOf(BaselineMetric.MoodLevel).source, InsightSource.Mood)
end PatternCardsSuite
