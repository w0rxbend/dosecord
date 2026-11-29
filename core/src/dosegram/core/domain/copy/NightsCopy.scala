package dosegram.core.domain.copy

import dosegram.core.domain.EntrySource
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.NightDay
import dosegram.core.domain.insights.NightSpan
import dosegram.core.domain.insights.SleepNights
import dosegram.core.domain.insights.SleepNightsFigures
import dosegram.core.domain.insights.Stat
import dosegram.core.domain.insights.UsualNights
import dosegram.core.domain.sleep.Confidence
import dosegram.core.domain.sleep.EdgeSource
import dosegram.core.domain.sleep.SleepEdge
import dosegram.core.domain.sleep.SleepEpisode
import dosegram.core.domain.sleep.SleepInterval
import dosegram.core.domain.sleep.SleepKind
import dosegram.core.domain.sleep.SleepOrigin
import dosegram.core.domain.sleep.SleepTier

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** The words of `/sleep history`, its card (VISUALS IMG-32) and `GET /sleep/nights` (supervisor decision, 2026-11-28):
  * the last 30 nights as the user recorded them. Each line states clock times, lengths and counts of the user's own
  * records; nothing scores a night, judges a time or names a reference duration (BOT_UX BUX-SLEEP-07). The figures are
  * those of `/stats` over the same days, in its words.
  */
object NightsCopy:

  import StatsCopy.duration

  /** How many of the latest nights the chat lists one by one; the card and the Mini App show all 30. */
  val RecentNights = 7

  /** The way to the nights from `/sleep` and the 30-day `/stats` (BOT_UX sections 11.5 and 12.5). */
  def LastNights: String = tr("Last 30 nights", "Останні 30 ночей")

  def header(window: DateRange, zone: ZoneId): String =
    tr(
      s"Sleep, last 30 nights · ${CompareCopy.dates(window)} · ${zone.getId}",
      s"Сон, останні 30 ночей · ${CompareCopy.dates(window)} · ${zone.getId}"
    )

  def none: String = tr("No night logged in the last 30 nights.", "За останні 30 ночей не записано жодної ночі.")

  /** The `/stats` figures of the 30 nights in its words, and the naps: "22 nights logged · average 7 h 05 min · ...".
    */
  def figuresLine(figures: SleepNightsFigures, keepGates: Boolean): String =
    val stats =
      if keepGates then StatsCopy.sleepFigures(figures.period) else StatsCopy.sleepFiguresOmittingGates(figures.period)
    val nights = if stats.isEmpty then List(tr("no night logged", "ночей не записано")) else stats
    (nights ++ Option.when(figures.naps > 0)(naps(figures.naps)).toList).mkString(" · ").capitalize

  /** "3 naps", the naps of the window. */
  def naps(count: Int): String =
    tr(StatsCopy.count(count, "nap"), s"денний сон: $count")

  /** The usual bedtime and wake time in the words of the rhythm of the day; below the gate, what is still needed while
    * the counts are kept (R-GAM-5), else nothing.
    */
  def usualLine(usual: Stat[UsualNights], keepGates: Boolean): Option[String] =
    usual match
      case Stat.Shown(times, _, _, _)        => Some(usualTimes(times))
      case Stat.Insufficient(n, required, _) => Option.when(keepGates)(usualGate(n, required))
      case Stat.NoVariation(_, _)            => None

  def usualTimes(times: UsualNights): String =
    s"${RhythmCopy.bedtime(times.bedtime).capitalize} · ${RhythmCopy.wake(times.wake)}"

  private def usualGate(n: Int, required: Int): String =
    tr(
      s"Usual times show from $required nights; ${StatsCopy.more(required - n, "night")} needed.",
      s"Звичний час видно від ${UkNouns.Nights.count(required)}; потрібно ще ${UkNouns.Nights.count(required - n)}."
    )

  def recentHead: String = tr(s"Last $RecentNights nights:", s"Останні $RecentNights ночей:")

  /** One sleep day: "Thu 26 Nov: 23:30 to 07:10, 7 h 40 min · nap 30 min", or that no night was logged. */
  def dayLine(day: NightDay): String =
    val label = s"${DateTimeFormatter.ofPattern("EEE", Formats.locale).format(day.date)} ${Formats.dayMonth
        .format(day.date)}"
    val night = day.night.fold(tr("no night logged", "ніч не записано"))(span)
    val naps = Option.when(day.naps.nonEmpty):
      val lengths = day.naps.map(nap => duration(nap.minutes)).mkString(", ")
      tr(s"${StatsCopy.plural(day.naps.size, "nap")} $lengths", s"денний сон $lengths")
    s"$label: ${(night :: naps.toList).mkString(" · ")}"

  /** "23:30 to 07:10, 7 h 40 min". */
  def span(night: NightSpan): String =
    val bedtime = RhythmCopy.clock(night.bedtimeMinute)
    val wake = RhythmCopy.clock(night.wakeMinute)
    tr(s"$bedtime to $wake, ${duration(night.minutes)}", s"з $bedtime до $wake, ${duration(night.minutes)}")

  /** Every line of `/sleep history` and the API's `lines`: the figures first, then the latest nights one by one. */
  def lines(figures: SleepNightsFigures, zone: ZoneId, keepGates: Boolean): List[String] =
    val head = header(figures.window, zone)
    if !figures.hasRecords then List(head, none)
    else
      val recent = figures.days.reverse.take(RecentNights).map(dayLine)
      (head :: figuresLine(figures, keepGates) :: usualLine(figures.usual, keepGates).toList) ++ (recentHead :: recent)

  /** The text equivalent of the card: the figures it draws, with the counts kept whatever the switch says, since the
    * card draws them (VA-PR-01).
    */
  def cardText(figures: SleepNightsFigures, zone: ZoneId): String =
    (header(figures.window, zone) :: figuresLine(figures, keepGates = true) ::
      usualLine(figures.usual, keepGates = true).toList).mkString("\n")

  // ---------- the short lines under the card's plot ----------

  /** "22 of 30 nights recorded · 3 naps". */
  def cardCount(figures: SleepNightsFigures): String =
    val nights = tr(
      s"${figures.nights} of ${figures.window.days} nights recorded",
      s"Записано ночей: ${figures.nights} з ${figures.window.days}"
    )
    (nights :: Option.when(figures.naps > 0)(naps(figures.naps)).toList).mkString(" · ")

  /** "Usually: bedtime 23:35, wake 06:50", or what the usual times need. */
  def cardUsual(usual: Stat[UsualNights]): String =
    usual.shown match
      case Some(times) =>
        val bedtime = RhythmCopy.clock(times.bedtime.typicalMinute)
        val wake = RhythmCopy.clock(times.wake.typicalMinute)
        tr(s"Usually: bedtime $bedtime, wake $wake", s"Звично: сон $bedtime, підйом $wake")
      case None =>
        tr(
          s"Usual times from ${SleepNights.Gate.required} nights",
          s"Звичний час — від ${UkNouns.Nights
              .count(SleepNights.Gate.required)}"
        )

  /** "Average 7 h 05 min a night", absent below the mean gate. */
  def cardAverage(figures: SleepNightsFigures): Option[String] =
    figures.period.averageMinutes.shown.map: minutes =>
      val night = duration(Math.round(minutes).toInt)
      tr(s"Average $night a night", s"У середньому $night за ніч")

  def entries: List[CopyEntry] = Samples.entries

  private object Samples:
    private val kyiv = ZoneId.of("Europe/Kyiv")
    private val today = LocalDate.parse("2026-11-26")
    private val window = SleepNights.window(today)

    private def episode(back: Int, bed: LocalTime, wake: LocalTime, kind: SleepKind): SleepEpisode =
      val wakeDay = today.minusDays(back.toLong)
      val wakeAt = wakeDay.atTime(wake).atZone(kyiv).toInstant
      val onsetAt = (if bed.isAfter(wake) then wakeDay.minusDays(1) else wakeDay).atTime(bed).atZone(kyiv).toInstant
      SleepEpisode(
        UUID.fromString(f"00000000-0000-7000-8000-${back * 2 + kind.ordinal}%012d"),
        UUID.fromString("00000000-0000-7000-8000-000000000999"),
        kind,
        SleepInterval(SleepEdge(onsetAt, kyiv, EdgeSource.CheckIn), SleepEdge(wakeAt, kyiv, EdgeSource.CheckIn)),
        SleepOrigin.CheckIn,
        SleepTier.Explicit,
        Confidence.BothExplicit,
        None,
        EntrySource.Bot,
        None,
        None,
        wakeAt,
        None
      )

    private val typical = (0 until 30).toList
      .filter(_ % 4 != 1)
      .map(back =>
        episode(back, LocalTime.of(23, 10 + back % 4 * 10), LocalTime.of(7, back % 3 * 10), SleepKind.Main)
      ) :+ episode(0, LocalTime.of(14, 0), LocalTime.of(14, 30), SleepKind.Nap)

    private val few = typical.filter(_.sleepDay.isAfter(today.minusDays(10)))

    def entries: List[CopyEntry] =
      val figures = SleepNights.of(typical, window)
      val sparse = SleepNights.of(few, window)
      List(
        CopyEntry("sleep.history", lines(figures, kyiv, keepGates = true).mkString("\n")),
        CopyEntry("sleep.history.omitting_gates", lines(sparse, kyiv, keepGates = false).mkString("\n")),
        CopyEntry("sleep.history.gate", lines(sparse, kyiv, keepGates = true).mkString("\n")),
        CopyEntry("sleep.history.none", none),
        CopyEntry("sleep.history.button", LastNights),
        CopyEntry("sleep.history.card.text", cardText(figures, kyiv)),
        CopyEntry("sleep.history.card.count", cardCount(figures)),
        CopyEntry("sleep.history.card.usual", cardUsual(figures.usual)),
        CopyEntry("sleep.history.card.usual_gate", cardUsual(sparse.usual)),
        CopyEntry("sleep.history.card.average", cardAverage(figures).getOrElse("")),
        CopyEntry("sleep.history.naps", naps(1))
      )
  end Samples
end NightsCopy
