package dosegram.core.domain.insights

/** How a pattern card places its two values: mood on its 1 to 5 scale, a length of sleep or a volume of water from
  * zero, or the share of answered doses that were answered late or not at all.
  */
enum PatternScale:
  case MoodLevels, Minutes, Millilitres, DoseShare

/** What one row of a pattern card counts: its days, its nights, its doses answered late or not at all out of the
  * answered ones (IR-07), or the earlier weeks of an own baseline (IR-11).
  */
enum PatternEvidence:
  case Days(n: Int)
  case Nights(n: Int)
  case Doses(lateOrUnanswered: Int, answered: Int)
  case Weeks(n: Int)

/** One row of a pattern card: what it counts and its value in the unit of the card's scale (a share for doses). */
final case class PatternRow(evidence: PatternEvidence, value: Double)

/** One shown insight as a card (VISUALS IMG-13; supervisor decision, 2026-11-28): the two rows in the order of its
  * sentence, the scale they share, the area whose hue draws them and the period the insight read. The chat's image and
  * the Mini App's card are both drawn from it, so they show the same figures as the sentence.
  */
final case class PatternCard(
    source: InsightSource,
    scale: PatternScale,
    first: PatternRow,
    second: PatternRow,
    window: DateRange
)

object PatternCards:

  def of(insight: Insight): PatternCard =
    insight match
      case Insight.Pattern(Comparison.Shown(rule, first, second, window), _) =>
        val (scale, evidence) = rule.unit match
          case OutcomeUnit.MoodLevels  => (PatternScale.MoodLevels, PatternEvidence.Days.apply)
          case OutcomeUnit.Minutes     => (PatternScale.Minutes, PatternEvidence.Nights.apply)
          case OutcomeUnit.Millilitres => (PatternScale.Millilitres, PatternEvidence.Days.apply)
        def row(group: GroupMean) = PatternRow(evidence(group.days), group.mean)
        PatternCard(rule.outcome.source, scale, row(first), row(second), window)
      case Insight.Timing(TimingStatement.Shown(highest, lowest, window), _) =>
        def row(slot: SlotShare) = PatternRow(PatternEvidence.Doses(slot.lateOrUnanswered, slot.resolved), slot.share)
        PatternCard(InsightSource.Medication, PatternScale.DoseShare, row(highest), row(lowest), window)
      case Insight.Baseline(BaselineStatement.Shown(metric, current, baseline, weeks, days, window), _) =>
        val (source, scale) = metric match
          case BaselineMetric.SleepMinutes     => (InsightSource.Sleep, PatternScale.Minutes)
          case BaselineMetric.WaterMillilitres => (InsightSource.Hydration, PatternScale.Millilitres)
          case BaselineMetric.MoodLevel        => (InsightSource.Mood, PatternScale.MoodLevels)
        PatternCard(
          source,
          scale,
          PatternRow(PatternEvidence.Days(days), current),
          PatternRow(PatternEvidence.Weeks(weeks), baseline),
          BaselineStatements.window(window.end)
        )
end PatternCards
