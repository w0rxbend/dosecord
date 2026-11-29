package dosegram.render.card

import dosegram.render.blob.BlobFigure
import dosegram.render.blob.BlobFrame
import dosegram.render.blob.BlobMotion
import dosegram.render.blob.MoodState
import dosegram.render.chart.Bars
import dosegram.render.scene.Align
import dosegram.render.scene.Box
import dosegram.render.scene.Channel
import dosegram.render.scene.MarkMeta
import dosegram.render.scene.Node
import dosegram.render.scene.Placement
import dosegram.render.scene.Point
import dosegram.render.scene.Scene
import dosegram.render.scene.Size
import dosegram.render.scene.Stroke
import dosegram.render.scene.TextKind
import dosegram.render.tokens.Domain
import dosegram.render.tokens.TextStyle
import dosegram.render.tokens.Tokens

import java.time.YearMonth

/** The mood of a month in motion: the state of each day with a check-in, and the check-in days. */
final case class MotionMood(days: Vector[Option[MoodState]], checkInDays: Int)

/** The water or the sleep of a month in motion: each day's amount (millilitres, or minutes of the main night), the
  * recorded days and the month's mean when it passed its gate.
  */
final case class MotionSeries(days: Vector[Option[Int]], recordedDays: Int, mean: Option[Int])

/** IMG-31: a month with the areas that met their 14-day gate among mood, water and sleep (each `None` otherwise), and
  * the days with records of the month's text. Medication and food are never on it, as on IMG-24.
  */
final case class MonthMotionData(
    month: YearMonth,
    daysWithRecords: Int,
    mood: Option[MotionMood],
    water: Option[MotionSeries],
    sleep: Option[MotionSeries]
):
  def dayCount: Int = month.lengthOfMonth
  require(
    mood.forall(_.days.size == dayCount) && water.forall(_.days.size == dayCount) &&
      sleep.forall(_.days.size == dayCount),
    s"one entry per day of $month"
  )
  require(mood.isDefined || water.isDefined || sleep.isDefined, "a month in motion shows mood, water or sleep")

/** IMG-31, `card.month.motion.v1` (VISUALS section 6.31, supervisor decision of 2026-11-28): the month as a short
  * video. First the mood blob moves along the month's days, one day a frame, over a strip that marks each day with a
  * check-in, under a day counter; then the month's water and sleep bars grow in, each on its own scale; then the
  * month's figures close it. Each frame is a 1080 px card with its footer, drawn at two thirds of its size for the
  * video. The blob shows the latest check-in so far and changes its state at most every [[MinFramesPerState]] frames,
  * so the picture never flashes. In discreet mode the blob is one generic state, the strip marks only the days gone by
  * and no value is drawn. The last frame is the still card that stands in for the video.
  */
object MonthMotionCard:
  val TemplateId = "card.month.motion.v1"

  /** The revision of the motion and of its encoding, part of the key of a stored video. */
  val Revision: String = "dg-month-motion-1"
  val FramesPerSecond: Int = 15
  val MaxSeconds: Int = 8

  /** The side of the video: the 1080 px card at two thirds, a multiple of 16 for the encoder. */
  val VideoSidePx: Int = 720
  val HoldDaysFrames: Int = 10
  val GrowFrames: Int = 22
  val HoldBarsFrames: Int = 12
  val ClosingFrames: Int = 26

  /** 6 frames at 15 a second: the blob changes at most 2.5 times a second, under the 3 flashes of WCAG 2.3.1. */
  val MinFramesPerState: Int = 6

  /** The blob of the discreet form: the middle of the grid, the same for every month. */
  val GenericState: MoodState = MoodState(4, 3)

  private val VideoScale = VideoSidePx / CardFrame.Square.width
  private val BlobY = 400.0
  private val BlobRadius = 150.0
  private val BlobMarginPx = 170.0
  private val CounterBaseline = 680.0
  private val StripY = 780.0
  private val StripLegendTop = 830.0
  private val DotRadius = 10.0
  private val RingRadius = 8.0
  private val PassedRadius = 6.0
  private val AheadRadius = 4.0
  private val PanelsTop = 176.0
  private val PanelNamePx = 44.0
  private val PanelPlotGapPx = 20.0
  private val PanelGapPx = 32.0
  private val MaximumPlotPx = 300.0
  private val MinimumBarPx = 8.0
  private val LegendGapPx = 24.0
  private val FactBaseline = 260.0
  private val RowsTop = 360.0
  private val RowPitchPx = 140.0
  private val RowValuePx = 56.0
  private val RowIndentPx = 44.0
  private val RowDotRadius = 14.0
  private val DiscreetLineBaseline = 260.0
  private val ClosingBlobY = 560.0

  /** One frame of the timeline: a day of the strip and the blob's state, the bars' growth, or the close. */
  private enum Beat:
    case Days(day: Int, frame: Int, state: Option[MoodState])
    case Bars(progress: Double)
    case Closing

  /** The video: every frame at [[VideoSidePx]], the frame rate, the text equivalent, and the spoiler in discreet mode.
    */
  def render(data: MonthMotionData, context: CardContext): MotionOutput =
    MotionOutput(
      TemplateId,
      scenes(data, context).map(videoFrame),
      FramesPerSecond,
      text(data, context),
      "dosegram-month-motion.mp4",
      isDiscreet(context)
    )

  /** Every frame as its 1080 px card, which the lints and the goldens judge. */
  def scenes(data: MonthMotionData, context: CardContext): Vector[Scene] =
    beats(data, isDiscreet(context)).map(scene(data, _, context))

  /** The closing frame as a still card: the picture sent when the video is not. */
  def still(data: MonthMotionData, context: CardContext): CardOutput =
    output(scene(data, Beat.Closing, context), data, context)

  /** The frames a reviewer looks at: the middle of the days, the bars grown in, and the close. */
  def keyFrames(data: MonthMotionData, context: CardContext): Vector[CardOutput] =
    val timeline = beats(data, isDiscreet(context))
    val middle = timeline.collectFirst { case beat @ Beat.Days(day, _, _) if day == (data.dayCount + 1) / 2 => beat }
    val grown = timeline.collectFirst { case beat @ Beat.Bars(progress) if progress >= 1 => beat }
    (middle.toVector ++ grown :+ Beat.Closing).map(beat => output(scene(data, beat, context), data, context))

  /** The frames of each part, in order; the whole stays within [[MaxSeconds]]. */
  def frameCount(data: MonthMotionData, context: CardContext): Int = beats(data, isDiscreet(context)).size

  /** The state the big blob shows in each frame of the days: the latest check-in up to that frame's day, `None` before
    * the first. A new state waits until [[MinFramesPerState]] frames have passed since the last change.
    */
  def blobStates(days: Vector[Option[MoodState]], frames: Int): Vector[Option[MoodState]] =
    val latest = (0 until frames).map(frame => days.take(StrictMath.min(frame, days.size - 1) + 1).flatten.lastOption)
    latest
      .foldLeft((Vector.empty[Option[MoodState]], -MinFramesPerState)) { case ((shown, changedAt), candidate) =>
        val frame = shown.size
        val current = shown.lastOption.flatten
        if candidate != current && frame - changedAt >= MinFramesPerState then (shown :+ candidate, frame)
        else (shown :+ current, changedAt)
      }
      ._1

  private def isDiscreet(context: CardContext): Boolean = context.privacy == Privacy.Discreet

  private def beats(data: MonthMotionData, discreet: Boolean): Vector[Beat] =
    val dayFrames = data.dayCount + HoldDaysFrames
    val days =
      if discreet then
        (0 until dayFrames).toVector.map(frame => Beat.Days(dayOf(frame, data), frame, Some(GenericState)))
      else
        data.mood.toVector.flatMap: mood =>
          blobStates(mood.days, dayFrames).zipWithIndex.map((state, frame) =>
            Beat.Days(dayOf(frame, data), frame, state)
          )
    val bars =
      if discreet || (data.water.isEmpty && data.sleep.isEmpty) then Vector.empty
      else (1 to GrowFrames + HoldBarsFrames).toVector.map(step => Beat.Bars(ease(step.toDouble / GrowFrames)))
    val all = days ++ bars ++ Vector.fill(ClosingFrames)(Beat.Closing)
    require(all.size <= MaxSeconds * FramesPerSecond, s"${all.size} frames is longer than $MaxSeconds seconds")
    all

  private def dayOf(frame: Int, data: MonthMotionData): Int = StrictMath.min(frame, data.dayCount - 1) + 1

  // A smooth start and a slow end, held at full height after the growth.
  private def ease(t: Double): Double =
    val clamped = StrictMath.min(1.0, t)
    clamped * clamped * (3 - 2 * clamped)

  private def output(scene: Scene, data: MonthMotionData, context: CardContext): CardOutput =
    CardOutput(scene, text(data, context), "dosegram-month-motion.png", isDiscreet(context))

  private def text(data: MonthMotionData, context: CardContext): TextEquivalent =
    val copy = context.copy.monthMotion
    TextEquivalent.of(copy.text(data), copy.discreet, context)

  private def videoFrame(card: Scene): Scene =
    Scene(
      card.templateId,
      Size(VideoSidePx, VideoSidePx),
      card.background,
      Vector(Node.Group(Placement(0, 0, VideoScale), card.nodes))
    )

  private def scene(data: MonthMotionData, beat: Beat, context: CardContext): Scene =
    val frame = CardFrame(context, CardFrame.Square, context.tokens.surface)
    val header = frame.header(context.copy.monthMotion.title, context.copy.monthYear(data.month))
    val body = beat match
      case Beat.Days(day, index, state) => daysNodes(data, day, index, state, frame, context)
      case Beat.Bars(progress)          => barsNodes(data, progress, frame, context)
      case Beat.Closing                 => closingNodes(data, frame, context)
    frame.scene(TemplateId, header ++ body :+ frame.footer)

  // ---------- the days ----------

  private def daysNodes(
      data: MonthMotionData,
      day: Int,
      index: Int,
      state: Option[MoodState],
      frame: CardFrame,
      context: CardContext
  ): Vector[Node] =
    val tokens = frame.tokens
    val travel = frame.width - 2 * BlobMarginPx
    val x = frame.left + BlobMarginPx + travel * (day - 1) / StrictMath.max(1, data.dayCount - 1)
    val blob = state match
      case Some(mood) =>
        BlobFigure.of(
          mood,
          BlobFrame(Point(x, BlobY), BlobRadius),
          tokens,
          BlobMotion.pose(mood, index % BlobMotion.FrameCount)
        )
      case None =>
        Node.Mark(
          MarkMeta("motion.blob.none", Set(Channel.Shape)),
          Vector(Node.Circle(Point(x, BlobY), BlobRadius, None, Some(Stroke.dotted(tokens.ink3))))
        )
    val counter = frame.text(
      context.copy.monthMotion.dayCounter(day, data.dayCount),
      Point(frame.left + frame.width / 2, CounterBaseline),
      TextLook(TextStyle.Value, tokens.ink, Align.Middle, TextKind.Label),
      frame.width
    )
    val pitch = frame.width / data.dayCount
    val discreet = isDiscreet(context)
    val strip = (0 until data.dayCount).toVector.map: offset =>
      val centre = Point(frame.left + pitch * (offset + 0.5), StripY)
      if offset >= day then
        mark("motion.day.ahead", Set(Channel.Position), Node.filledCircle(centre, AheadRadius, tokens.grid))
      else if discreet then
        mark(
          "motion.day.passed",
          Set(Channel.Shape, Channel.Position),
          Node.filledCircle(centre, PassedRadius, tokens.ink3)
        )
      else if data.mood.exists(_.days(offset).isDefined) then checkIn("motion.day.checkin", centre, tokens)
      else ring("motion.day.none", centre, tokens)
    val legend =
      if discreet then Vector.empty
      else
        val items = Vector(
          LegendItem
            .of(box => checkIn("legend.motion.checkin", box.center, tokens), context.copy.monthMotion.checkInMark),
          LegendItem.of(box => ring("legend.motion.none", box.center, tokens), context.copy.noRecordMark)
        )
        Legend.flow(items, frame.width, context.fitter).nodes(Point(frame.left, StripLegendTop), frame, context.fitter)
    Vector(blob, counter) ++ strip ++ legend

  private def checkIn(role: String, centre: Point, tokens: Tokens): Node =
    mark(role, Set(Channel.Colour, Channel.Shape), Node.filledCircle(centre, DotRadius, tokens.beet))

  private def ring(role: String, centre: Point, tokens: Tokens): Node =
    mark(
      role,
      Set(Channel.Shape, Channel.Position),
      Node.Circle(centre, RingRadius, None, Some(Stroke.solid(tokens.ink3, 4)))
    )

  private def mark(role: String, channels: Set[Channel], node: Node): Node =
    Node.Mark(MarkMeta(role, channels), Vector(node))

  // ---------- the bars ----------

  private def barsNodes(data: MonthMotionData, progress: Double, frame: CardFrame, context: CardContext): Vector[Node] =
    val tokens = frame.tokens
    val series = Vector(data.water.map(Domain.Water -> _), data.sleep.map(Domain.Sleep -> _)).flatten
    val legend = Legend.flow(barsLegend(series.map(_._1), tokens, context), frame.width, context.fitter)
    val legendTop = frame.bodyBottom - legend.height
    val room = (legendTop - LegendGapPx - PanelsTop) / series.size
    val plotPx = StrictMath.min(MaximumPlotPx, room - PanelNamePx - PanelPlotGapPx - PanelGapPx)
    val panels = series.zipWithIndex.flatMap { case ((domain, days), place) =>
      val top = PanelsTop + place * room
      val name = frame.text(
        context.copy.domainName(domain),
        Point(frame.left, top + PanelNamePx),
        frame.look(TextStyle.Label, tokens.ink2),
        frame.width
      )
      val baseline = top + PanelNamePx + PanelPlotGapPx + plotPx
      name +: bars(domain, days, baseline, plotPx, progress, frame)
    }
    panels ++ legend.nodes(Point(frame.left, legendTop), frame, context.fitter)

  // One bar a day from the baseline on the month's own scale; a day without a record is a ring, never a bar of zero.
  private def bars(
      domain: Domain,
      series: MotionSeries,
      baseline: Double,
      plotPx: Double,
      progress: Double,
      frame: CardFrame
  ): Vector[Node] =
    val tokens = frame.tokens
    val slot = frame.width / series.days.size
    val barWidth = StrictMath.max(MinimumBarPx, slot * 0.6)
    val scale = (series.days.flatten :+ 1).max.toDouble
    series.days.zipWithIndex.flatMap { (entry, offset) =>
      val centre = frame.left + slot * (offset + 0.5)
      entry match
        case None         => Vector(ring("motion.bar.none", Point(centre, baseline - RingRadius - 2), tokens))
        case Some(amount) =>
          val height = StrictMath.max(MinimumBarPx, plotPx * amount / scale) * progress
          Option
            .when(height >= 1)(
              mark(
                s"motion.$domain.day",
                Set(Channel.Colour, Channel.Position),
                Bars.upright(Box(centre - barWidth / 2, baseline - height, barWidth, height), tokens.hue(domain))
              )
            )
            .toVector
    }

  private def barsLegend(domains: Vector[Domain], tokens: Tokens, context: CardContext): Vector[LegendItem] =
    val names = Map(Domain.Water -> context.copy.waterLoggedMark, Domain.Sleep -> context.copy.monthMotion.nightMark)
    val bars = domains.map: domain =>
      LegendItem.of(
        box =>
          mark(
            s"legend.motion.$domain",
            Set(Channel.Colour, Channel.Shape),
            Bars.upright(Box(box.center.x - 10, box.y + 8, 20, box.height - 8), tokens.hue(domain))
          ),
        names(domain)
      )
    val none = LegendItem.of(box => ring("legend.motion.none", box.center, tokens), context.copy.noRecordMark)
    val scale = Option.when(domains.size > 1)(LegendItem.note(context.copy.trendsScaleNote))
    bars ++ Vector(none) ++ scale

  // ---------- the close ----------

  private def closingNodes(data: MonthMotionData, frame: CardFrame, context: CardContext): Vector[Node] =
    val tokens = frame.tokens
    val copy = context.copy
    if isDiscreet(context) then
      Vector(
        frame.text(
          copy.monthMotion.discreet,
          Point(frame.left, DiscreetLineBaseline),
          frame.look(TextStyle.Body, tokens.ink2),
          frame.width
        ),
        BlobFigure.of(GenericState, BlobFrame(Point(frame.left + frame.width / 2, ClosingBlobY), BlobRadius), tokens)
      )
    else
      val fact = frame.text(
        copy.posterFact(data.daysWithRecords, data.dayCount),
        Point(frame.left, FactBaseline),
        TextLook(TextStyle.Value, tokens.ink, Align.Start, TextKind.Value),
        frame.width
      )
      val rows = Vector(
        data.mood.map(mood => Domain.Mood -> copy.monthMotion.moodValue(mood.checkInDays)),
        data.water.map(water => Domain.Water -> copy.monthMotion.waterValue(water)),
        data.sleep.map(sleep => Domain.Sleep -> copy.monthMotion.sleepValue(sleep))
      ).flatten
      fact +: rows.zipWithIndex.flatMap { case ((domain, value), place) =>
        val baseline = RowsTop + place * RowPitchPx
        Vector(
          mark(
            s"motion.close.$domain",
            Set(Channel.Colour, Channel.Position, Channel.Label),
            Node
              .filledCircle(Point(frame.left + RowDotRadius, baseline - RowDotRadius), RowDotRadius, tokens.hue(domain))
          ),
          frame.text(
            copy.domainName(domain),
            Point(frame.left + RowIndentPx, baseline),
            frame.look(TextStyle.Label, tokens.ink2),
            frame.width - RowIndentPx
          ),
          frame.text(
            value,
            Point(frame.left + RowIndentPx, baseline + RowValuePx),
            TextLook(TextStyle.BodyMedium, tokens.ink, Align.Start, TextKind.Value),
            frame.width - RowIndentPx
          )
        )
      }
end MonthMotionCard
