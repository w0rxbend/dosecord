package dosegram.render.card

import dosegram.render.scene.Align
import dosegram.render.scene.Box
import dosegram.render.scene.Channel
import dosegram.render.scene.LineCap
import dosegram.render.scene.MarkMeta
import dosegram.render.scene.Node
import dosegram.render.scene.Point
import dosegram.render.scene.Stroke
import dosegram.render.scene.TextKind
import dosegram.render.tokens.Domain
import dosegram.render.tokens.TextStyle

/** IMG-13, `card.insight.v1` (VISUALS section 6.14): one descriptive comparison of two groups of the user's own days,
  * drawn as two dumbbell rows on one shared scale in the outcome's hue, each with its value and its group size. The
  * fixed sentence "This compares your own days. It does not show a cause." is part of the template (VA-IN-11); a count
  * that compares times of day or weeks (IR-07, IR-11) carries the count's fixed sentence instead. The engine decides
  * whether a pattern is shown; this template draws only one it was given.
  */
object InsightCard:
  val TemplateId = "card.insight.v1"
  private val PeriodBaseline = 188.0
  private val PanelTop = 236.0
  private val PanelPadPx = 32.0
  private val PanelRadius = 40.0
  private val GroupPx = 216.0
  private val LabelOffsetPx = 76.0
  private val TrackOffsetPx = 140.0
  private val SizeOffsetPx = 192.0
  private val PanelBottomPadPx = 44.0
  private val TrackPx = 12.0
  private val StemPx = 8.0
  private val DotRadius = 22.0
  private val LevelColumnPx = 132.0
  private val FigureColumnPx = 300.0
  private val ScaleBelowPanelPx = 52.0
  private val NoteBelowPanelPx = 112.0
  private val SentenceGapPx = 56.0
  private val NoteLinePx = 52.0

  def render(insight: InsightData, context: CardContext): CardOutput =
    val frame = CardFrame(context, CardFrame.Square, context.tokens.surface)
    val copy = context.copy
    val tokens = frame.tokens
    val scale = insight.rule.scale
    val valueColumn = if scale == InsightScale.Levels then LevelColumnPx else FigureColumnPx
    val trackLeft = frame.left + PanelPadPx
    val trackRight = frame.right - PanelPadPx - valueColumn
    val groups = Vector(insight.first, insight.second)
    val (low, high) = scale.bounds(groups)
    def x(value: Double): Double =
      val share = (value - low) / (high - low)
      trackLeft + (trackRight - trackLeft) * StrictMath.max(0.0, StrictMath.min(1.0, share))
    val panelBottom = PanelTop + (groups.size - 1) * GroupPx + SizeOffsetPx + PanelBottomPadPx
    val panel =
      Node.filledRect(Box(frame.left, PanelTop, frame.width, panelBottom - PanelTop), PanelRadius, tokens.panel)
    val rows = groups.zipWithIndex.flatMap { (group, index) =>
      val top = PanelTop + index * GroupPx
      val trackY = top + TrackOffsetPx
      val labelLook = frame.look(TextStyle.BodyMedium, tokens.ink)
      val sizeLook = frame.look(TextStyle.Label, tokens.ink2)
      val valueLook = TextLook(TextStyle.Value, tokens.ink, Align.End, TextKind.Value)
      val track = Node.Line(
        Point(trackLeft, trackY),
        Point(trackRight, trackY),
        Stroke(tokens.grid, TrackPx, LineCap.Round, None)
      )
      val at = x(scale.position(group))
      val stem = Node.Line(
        Point(trackLeft, trackY),
        Point(at, trackY),
        Stroke.solid(tokens.hue(insight.outcome), StemPx)
      )
      val dot = Node.Circle(
        Point(at, trackY),
        DotRadius,
        Some(dosegram.render.scene.Paint.Solid(tokens.hue(insight.outcome))),
        Some(Stroke.solid(tokens.panel, 6))
      )
      Vector(
        frame.text(
          copy.insightGroup(insight.rule, index == 0),
          Point(trackLeft, top + LabelOffsetPx - 16),
          labelLook,
          frame.width - 2 * PanelPadPx
        ),
        track,
        Node.Mark(
          MarkMeta(s"insight.group.${index + 1}", Set(Channel.Colour, Channel.Position, Channel.Label)),
          Vector(stem, dot)
        ),
        frame.text(
          copy.insightFigure(insight.rule, group),
          Point(frame.right - PanelPadPx, trackY + 20),
          valueLook,
          valueColumn
        ),
        frame.text(
          copy.insightSize(insight.rule, index == 0, group.days),
          Point(trackLeft, top + SizeOffsetPx),
          sizeLook,
          frame.width
        )
      )
    }
    // A word at an end of a track from zero ("0 h") starts or ends there, so it stays inside the safe area.
    val marks = scale.ticks(low, high)
    val ticks = marks.zipWithIndex.map { (tick, index) =>
      val align =
        if scale == InsightScale.Levels then Align.Middle
        else if index == 0 then Align.Start
        else if index == marks.size - 1 then Align.End
        else Align.Middle
      val look = TextLook(TextStyle.Label, tokens.ink3, align, TextKind.Axis)
      frame.text(copy.insightTick(scale, tick), Point(x(tick), panelBottom + ScaleBelowPanelPx), look, 160)
    }
    val noteBaseline = panelBottom + NoteBelowPanelPx
    val scaleNote =
      frame.text(
        copy.insightScaleNote(insight.outcome),
        Point(frame.left, noteBaseline),
        frame.look(TextStyle.Label, tokens.ink2),
        frame.width
      )
    // The fixed sentence is never cut (VA-IN-11): one line when it fits, else one line per sentence, else the fitting
    // order of VA-TY-04.
    val fixed = if insight.rule.comparesDays then copy.insightNotCause else copy.insightCountNotCause
    val sentence = notCauseLines(fixed, frame.width, context)
    val notCause = sentence.lines.zipWithIndex.map { (line, index) =>
      Node.Text(
        line,
        Point(frame.left, noteBaseline + SentenceGapPx + index * NoteLinePx),
        Align.Start,
        sentence.style,
        tokens.ink,
        TextKind.Label
      )
    }
    val notes = scaleNote +: notCause
    val period = frame.text(
      copy.dateRange(insight.from, insight.to),
      Point(frame.left, PeriodBaseline),
      TextLook(TextStyle.BodyMedium, tokens.ink2, Align.Start, TextKind.Value),
      frame.width
    )
    val nodes = Vector(
      frame.text(
        copy.insightTitle,
        Point(frame.left, CardFrame.HeaderBaseline),
        frame.look(TextStyle.Title, tokens.ink),
        frame.width
      ),
      period,
      panel
    ) ++ rows ++ ticks ++ notes :+ frame.footer
    val text = TextEquivalent.of(copy.insightText(insight), copy.insightDiscreet, context)
    CardOutput(frame.scene(TemplateId, nodes), text, "dosegram-pattern.png", context.privacy == Privacy.Discreet)

  private def notCauseLines(text: String, width: Double, context: CardContext): dosegram.render.text.FittedText =
    val style = TextStyle.BodyMedium
    val sentences = text.split("(?<=\\.) ").toVector
    if context.fitter.width(text, style) <= width then dosegram.render.text.FittedText(Vector(text), style)
    else if sentences.size == 2 && sentences.forall(context.fitter.width(_, style) <= width) then
      dosegram.render.text.FittedText(sentences, style)
    else context.fitter.twoLines(text, style, width)

/** The rules the insight card can word (VISUALS section 8.4): every rule the engine shows (supervisor decision,
  * 2026-11-28). The list is closed: a rule without wording cannot be drawn. No rule reads a medication measure across
  * areas (VA-IN-13); IR-07 compares the times of day of the doses with each other and names no medication.
  */
enum InsightRule:
  /** IR-04: water goal reached against not reached, recorded days only; outcome the daily mood mean. */
  case WaterGoalMood

  /** IR-01: nights at or above the user's sleep goal against shorter nights; outcome the next day's mood mean. */
  case SleepGoalMood

  /** IR-02: nights that began within 30 minutes of the user's own median bedtime against the others; mood that day. */
  case BedtimeMood

  /** IR-06: the user's own work days against free days; the day's mood mean. */
  case WorkDayMood

  /** IR-05: days with every planned main meal logged against the other days with a meal logged; the day's mood mean. */
  case PlannedMealsMood

  /** IR-06: the user's own work days against free days; the night's length on its sleep day. */
  case WorkDaySleep

  /** IR-06: the user's own work days against free days; the day's water. */
  case WorkDayWater

  /** IR-07: the time of day whose doses were answered late or not at all most often, against the least. */
  case DoseTimes(highest: DoseTime, lowest: DoseTime)

  /** IR-11: the last seven days of one area against the user's own previous `weeks` weeks. */
  case OwnWeeks(area: Domain, weeks: Int)

  def outcome: Domain =
    this match
      case WorkDaySleep      => Domain.Sleep
      case WorkDayWater      => Domain.Water
      case DoseTimes(_, _)   => Domain.Medication
      case OwnWeeks(area, _) => area
      case _                 => Domain.Mood

  def scale: InsightScale =
    outcome match
      case Domain.Sleep      => InsightScale.Minutes
      case Domain.Water      => InsightScale.Millilitres
      case Domain.Medication => InsightScale.DoseShare
      case _                 => InsightScale.Levels

  /** Whether the rule compares two groups of days; IR-07 and IR-11 are counts over times of day and weeks. */
  def comparesDays: Boolean =
    this match
      case DoseTimes(_, _) | OwnWeeks(_, _) => false
      case _                                => true

/** The four times of day of IR-07 (VISUALS section 8.4). */
enum DoseTime:
  case Morning, Midday, Evening, Night

/** How the two values share one track: mood on its 1 to 5 scale (section 7.6), a length or a volume from zero to a
  * round top above the larger value, or a count of doses out of the answered ones as a share from none to all.
  */
enum InsightScale:
  case Levels, Minutes, Millilitres, DoseShare

  /** Where a group sits on the track, in the scale's unit: a share of answered doses for IR-07, else its value. */
  def position(group: InsightGroup): Double =
    if this == DoseShare then group.value / group.days else group.value

  /** The two ends of the track. */
  def bounds(groups: Vector[InsightGroup]): (Double, Double) =
    this match
      case Levels      => (InsightData.ScaleMinimum, InsightData.ScaleMaximum)
      case DoseShare   => (0.0, 1.0)
      case Minutes     => (0.0, roundTop(groups, InsightScale.MinutesStep))
      case Millilitres => (0.0, roundTop(groups, InsightScale.MillilitresStep))

  /** The marks under the track: each level of the mood scale, else the ends and the middle. */
  def ticks(low: Double, high: Double): Vector[Double] =
    if this == Levels then (low.toInt to high.toInt).toVector.map(_.toDouble) else Vector(low, (low + high) / 2, high)

  private def roundTop(groups: Vector[InsightGroup], step: Double): Double =
    val largest = groups.map(_.value).max * InsightScale.Headroom
    StrictMath.max(step, StrictMath.ceil(largest / step) * step)

object InsightScale:
  /** Room above the larger value, so its dot never sits on the end of the track. */
  private val Headroom = 1.1

  /** Two hours, so the middle mark is a whole hour. */
  private val MinutesStep = 120.0

  /** One litre, so the middle mark is a half litre. */
  private val MillilitresStep = 1000.0

/** One group: how many days (nights, answered doses, records in the last seven days or earlier weeks) and its value in
  * the rule's unit: the mood mean on the 1 to 5 scale, minutes, millilitres, or for IR-07 the doses answered late or
  * not at all out of `days`.
  */
final case class InsightGroup(days: Int, value: Double):
  require(days > 0, "a group has days")

/** IMG-13: a pattern the insight engine passed, with its period and its two groups (VISUALS section 8.5). */
final case class InsightData(
    rule: InsightRule,
    from: java.time.LocalDate,
    to: java.time.LocalDate,
    first: InsightGroup,
    second: InsightGroup
):
  def outcome: Domain = rule.outcome

object InsightData:
  /** The stored mood scale (VISUALS section 7.6). */
  val ScaleMinimum: Double = 1
  val ScaleMaximum: Double = 5
