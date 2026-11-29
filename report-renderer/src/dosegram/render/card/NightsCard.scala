package dosegram.render.card

import dosegram.render.scene.Align
import dosegram.render.scene.Box
import dosegram.render.scene.Channel
import dosegram.render.scene.MarkMeta
import dosegram.render.scene.Node
import dosegram.render.scene.Paint
import dosegram.render.scene.Point
import dosegram.render.scene.Stroke
import dosegram.render.scene.TextKind
import dosegram.render.tokens.TextStyle
import dosegram.render.tokens.Tokens

import java.time.LocalDate

/** One sleep day: its main sleep in minutes after 18:00 of the evening before (absent for a night without a record),
  * and its naps.
  */
final case class NightRow(date: LocalDate, night: Option[(Int, Int)], naps: Int):
  require(naps >= 0, "a day has no fewer than no naps")

/** A usual clock time, minutes after local midnight, and how much it varied, in minutes. */
final case class UsualBand(clockMinute: Int, spreadMinutes: Int)

/** The values of IMG-32: the window, one row per sleep day oldest first, the usual bedtime and wake time (absent below
  * their gate), the figures under the plot and the text equivalent, both written by the caller from the same values.
  */
final case class NightsData(
    from: LocalDate,
    to: LocalDate,
    rows: Vector[NightRow],
    bedtime: Option[UsualBand],
    wake: Option[UsualBand],
    lines: Vector[String],
    text: String
):
  require(rows.nonEmpty, "a timeline has a row")
  require(lines.size <= NightsCard.MaxLines, "the figures are at most three lines")

/** IMG-32, `card.sleep.nights.v1` (supervisor decision, 2026-11-28): the last 30 nights on one shared clock axis from
  * 18:00 to 12:00, one row per sleep day. A night is a bar from its bedtime to its wake time, a night without a record
  * is a gap, and the day's naps are small dots in a column of their own beside the axis. The usual bedtime and wake
  * time are bands from the circular median less its spread to the median plus it, with a dotted line at the median,
  * drawn behind the nights. No score, no quality and no reference duration is drawn (VA-IMG-12b).
  */
object NightsCard:
  val TemplateId = "card.sleep.nights.v1"
  val MaxLines = 3

  /** The axis runs 18 hours, from 18:00 of the evening before to 12:00 of the sleep day. */
  val AxisMinutes: Int = 18 * 60
  private val AxisStartClock = 18 * 60
  private val DayMinutes = 1440
  private val PanelTop = 152.0
  private val PanelPadPx = 24.0
  private val PanelRadius = 40.0
  private val AxisBaseline = 212.0
  private val RowsTop = 236.0
  private val RowPitchPx = 22.0
  private val LabelColumn = 136.0
  private val NapColumnPx = 56.0
  private val NightBarPx = 14.0
  private val MinimumBarPx = 8.0
  private val NapRadius = 6.0
  private val NapStepPx = 16.0
  private val MaxNapDots = 3
  private val BandRadius = 8.0
  private val PanelToLegendPx = 24.0
  private val LegendToLinesPx = 52.0
  private val LinePx = 54.0
  private val LabelEvery = 7

  /** The clock axis of the plot: x of a minute after 18:00, and the centre of a day's row. */
  final private case class Plot(left: Double, right: Double, rowPx: Double):
    def x(axisMinute: Int): Double =
      left + (right - left) * Math.clamp(axisMinute.toLong, 0L, AxisMinutes) / AxisMinutes
    def rowCentre(index: Int): Double = RowsTop + rowPx * index + rowPx / 2
    def rowsBottom(rows: Int): Double = RowsTop + rowPx * rows

  def render(data: NightsData, context: CardContext): CardOutput =
    val frame = CardFrame(context, CardFrame.Portrait, context.tokens.surface)
    val copy = context.copy
    val legend = Legend.flow(legendItems(data, frame.tokens, context), frame.width, context.fitter)
    // The rows close up when a longer legend (a longer language) would push the figures into the footer.
    val below = PanelPadPx + PanelToLegendPx + legend.height + LegendToLinesPx + LinePx * (data.lines.size - 1).max(0)
    val pitch = StrictMath.min(RowPitchPx, StrictMath.floor((frame.bodyBottom - below - RowsTop) / data.rows.size))
    val plot = Plot(frame.left + PanelPadPx + LabelColumn, frame.right - PanelPadPx - NapColumnPx, pitch)
    val rowsBottom = plot.rowsBottom(data.rows.size)
    val panelBottom = rowsBottom + PanelPadPx
    val panel =
      Node.filledRect(Box(frame.left, PanelTop, frame.width, panelBottom - PanelTop), PanelRadius, frame.tokens.panel)
    val legendTop = panelBottom + PanelToLegendPx
    val firstLine = legendTop + legend.height + LegendToLinesPx
    val lines = data.lines.zipWithIndex.map { (line, index) =>
      val ink = if index == 0 then frame.tokens.ink else frame.tokens.ink2
      val style = if index == 0 then TextStyle.BodyStrong else TextStyle.Body
      frame.text(line, Point(frame.left, firstLine + index * LinePx), frame.look(style, ink), frame.width)
    }
    val nodes = frame.header(copy.nights.title, copy.dateRange(data.from, data.to)) ++ Vector(panel) ++
      axis(plot, rowsBottom, frame, context) ++ bands(data, plot, rowsBottom, frame.tokens) ++
      rows(data, plot, frame, context) ++
      legend.nodes(Point(frame.left, legendTop), frame, context.fitter) ++ lines :+ frame.footer
    val text = TextEquivalent.of(data.text, copy.nights.discreet, context)
    CardOutput(frame.scene(TemplateId, nodes), text, "dosegram-nights.png", context.privacy == Privacy.Discreet)

  /** A grid line every three hours with its hour above the plot, 18 on the left to 12 on the right. */
  private def axis(plot: Plot, rowsBottom: Double, frame: CardFrame, context: CardContext): Vector[Node] =
    (0 to AxisMinutes / 180).toVector.flatMap { step =>
      val minute = step * 180
      val hour = (AxisStartClock + minute) / 60 % 24
      val look = TextLook(TextStyle.Label, frame.tokens.ink3, Align.Middle, TextKind.Axis)
      Vector(
        Node
          .Line(Point(plot.x(minute), RowsTop), Point(plot.x(minute), rowsBottom), Stroke.solid(frame.tokens.grid, 4)),
        frame.text(context.copy.sleepAxisHour(hour), Point(plot.x(minute), AxisBaseline), look, 96)
      )
    }

  /** The usual bedtime and wake time, behind the nights: a band of the spread either side of the median, its dotted
    * edge in `ink3`, and the median as a dotted line. A median off the axis draws no band; the text still states it.
    */
  private def bands(data: NightsData, plot: Plot, rowsBottom: Double, tokens: Tokens): Vector[Node] =
    (data.bedtime.toVector ++ data.wake.toVector).flatMap { usual =>
      val median = axisMinute(usual.clockMinute)
      Option.when(median <= AxisMinutes) {
        val from = plot.x(median - usual.spreadMinutes)
        val to = plot.x(median + usual.spreadMinutes)
        val width = StrictMath.max(MinimumBarPx, to - from)
        val left = StrictMath.min(from, plot.x(median) - width / 2)
        val box = Box(left, RowsTop - 8, width, rowsBottom - RowsTop + 16)
        val band = Node.Rect(box, BandRadius, Some(Paint.Solid(tokens.surface)), Some(Stroke.dotted(tokens.ink3)))
        val line =
          Node.Line(Point(plot.x(median), RowsTop), Point(plot.x(median), rowsBottom), Stroke.dotted(tokens.ink2))
        Node.Mark(MarkMeta("nights.usual", Set(Channel.Pattern, Channel.Position)), Vector(band, line))
      }
    }

  /** Each day's date on every seventh row from the latest, its night and its nap dots. */
  private def rows(data: NightsData, plot: Plot, frame: CardFrame, context: CardContext): Vector[Node] =
    val last = data.rows.size - 1
    data.rows.zipWithIndex.flatMap { (row, index) =>
      val centre = plot.rowCentre(index)
      val label = Option.when((last - index) % LabelEvery == 0) {
        val look = TextLook(TextStyle.Label, frame.tokens.ink2, Align.Start, TextKind.Axis)
        frame.text(
          context.copy.sleepRowDate(row.date),
          Point(frame.left + PanelPadPx, centre + 14),
          look,
          LabelColumn - 8
        )
      }
      label.toVector ++ row.night.map(night => nightBar(night, plot, centre, frame.tokens)) ++
        Option.when(row.naps > 0)(napDots(row.naps, plot, centre, frame.tokens))
    }

  /** A bar from bedtime to wake time, cut at the axis' ends; a night wholly off the axis is a stub at its nearer end.
    */
  private def nightBar(night: (Int, Int), plot: Plot, centre: Double, tokens: Tokens): Node =
    val (from, to) = night
    val left = StrictMath.min(plot.x(from), plot.right - MinimumBarPx)
    val width = StrictMath.max(MinimumBarPx, plot.x(to) - left)
    val box = Box(left, centre - NightBarPx / 2, width, NightBarPx)
    Node.Mark(
      MarkMeta("nights.night", Set(Channel.Colour, Channel.Position)),
      Vector(Node.filledRect(box, NightBarPx / 2, tokens.dusk))
    )

  /** Up to three dots in the column beside the axis, one per nap; the text gives every nap. */
  private def napDots(naps: Int, plot: Plot, centre: Double, tokens: Tokens): Node =
    val start = plot.right + PanelPadPx / 2 + NapRadius
    val dots = (0 until StrictMath.min(naps, MaxNapDots)).toVector.map: index =>
      Node.Circle(Point(start + index * NapStepPx, centre), NapRadius, Some(Paint.Solid(tokens.dusk)), None)
    Node.Mark(MarkMeta("nights.nap", Set(Channel.Colour, Channel.Shape, Channel.Position)), dots)

  // One entry per kind of mark the plot draws: a night bar, a nap dot, the usual-time band.
  private def legendItems(data: NightsData, tokens: Tokens, context: CardContext): Vector[LegendItem] =
    val copy = context.copy
    val night = Option.when(data.rows.exists(_.night.isDefined)) {
      LegendItem.of(
        box =>
          Node.Mark(
            MarkMeta("legend.nights.night", Set(Channel.Colour, Channel.Shape)),
            Vector(Node.filledRect(Box(box.x, box.center.y - 7, box.width, NightBarPx), 7, tokens.dusk))
          ),
        copy.sleepEntriesMark
      )
    }
    val nap = Option.when(data.rows.exists(_.naps > 0)) {
      LegendItem.of(
        box =>
          Node.Mark(
            MarkMeta("legend.nights.nap", Set(Channel.Colour, Channel.Shape)),
            Vector(Node.Circle(box.center, NapRadius, Some(Paint.Solid(tokens.dusk)), None))
          ),
        copy.nights.napMark
      )
    }
    val usual = Option.when(data.bedtime.exists(drawn) || data.wake.exists(drawn)) {
      LegendItem.of(
        box =>
          Node.Mark(
            MarkMeta("legend.nights.usual", Set(Channel.Pattern)),
            Vector(
              Node.Rect(box.inset(4), BandRadius, Some(Paint.Solid(tokens.surface)), Some(Stroke.dotted(tokens.ink3))),
              Node.Line(Point(box.center.x, box.y + 4), Point(box.center.x, box.bottom - 4), Stroke.dotted(tokens.ink2))
            )
          ),
        copy.nights.usualMark
      )
    }
    Vector(night, nap, usual).flatten

  private def drawn(usual: UsualBand): Boolean = axisMinute(usual.clockMinute) <= AxisMinutes

  /** A clock time as minutes after 18:00 on the axis, 0 to 1439. */
  private def axisMinute(clockMinute: Int): Int = Math.floorMod(clockMinute - AxisStartClock, DayMinutes)
end NightsCard
