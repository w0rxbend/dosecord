package dosegram.core.domain.insights

import dosegram.core.domain.sleep.SleepEdge
import dosegram.core.domain.sleep.SleepEpisode
import dosegram.core.domain.sleep.SleepKind

import java.time.LocalDate

/** One recorded sleep on the 30-night timeline (VISUALS IMG-32): its bedtime and wake time as clock minutes after local
  * midnight, each in the zone in force at that edge, its true length (a difference of instants), and its place on the
  * axis in minutes after 18:00 of the evening before its sleep day, as IMG-12 places it.
  */
final case class NightSpan(bedtimeMinute: Int, wakeMinute: Int, minutes: Int, axisFrom: Int, axisTo: Int)

/** One sleep day of the window: its main sleep, absent for a night without a record, and its naps in wake order. */
final case class NightDay(date: LocalDate, night: Option[NightSpan], naps: List[NightSpan])

/** The usual bedtime and wake time of the main nights: the circular median and spread of VISUALS section 7.7. */
final case class UsualNights(bedtime: ClockSpread, wake: ClockSpread)

/** The last 30 nights at a glance (supervisor decision, 2026-11-28): every sleep day of the window, the period figures
  * of `/stats` over the same days, and the usual times behind the 14-night gate the rhythm of the day uses.
  */
final case class SleepNightsFigures(
    window: DateRange,
    days: List[NightDay],
    period: SleepPeriod,
    usual: Stat[UsualNights]
):
  def nights: Int = period.nights
  def naps: Int = days.map(_.naps.size).sum
  def hasRecords: Boolean = days.exists(day => day.night.isDefined || day.naps.nonEmpty)

/** The sleep days of a window as the user recorded them. A sleep day without a main sleep is a gap and enters no
  * figure; a nap is drawn on its day and never counted as a night. Nothing here scores, rates or compares a night with
  * anything but the user's own nights (BOT_UX BUX-SLEEP-07).
  */
object SleepNights:
  val WindowDays = 30

  /** The usual times need a main night on 14 of the 30 days, as the rhythm of the day states them (VISUALS 6.28). */
  val Gate: MinimumSample = MinimumSample.MonthlyReportDays

  /** The last 30 local days, today included. */
  def window(today: LocalDate): DateRange = DateRange.endingOn(today, WindowDays)

  def of(episodes: List[SleepEpisode], window: DateRange): SleepNightsFigures =
    val shown = episodes.filter(episode => episode.isLive && window.contains(episode.sleepDay))
    val mains = mainsOf(shown, window)
    val nightOf = mains.map(episode => episode.sleepDay -> spanOf(episode)).toMap
    val napsOf = shown.filter(_.kind == SleepKind.Nap).groupBy(_.sleepDay)
    val days = window.dates.map: date =>
      NightDay(date, nightOf.get(date), napsOf.getOrElse(date, Nil).sortBy(_.interval.wake.at).map(spanOf))
    SleepNightsFigures(
      window,
      days,
      SleepStats.period(SleepStats.byDay(shown), window),
      Stat.gated(mains.size, Gate, window, Basis.SelfReported)(usualOf(mains))
    )

  /** The main sleep of each sleep day of the window: the one that ended last (VISUALS section 7.7). */
  def mainsOf(episodes: List[SleepEpisode], window: DateRange): List[SleepEpisode] =
    episodes
      .filter(episode => episode.isLive && episode.kind == SleepKind.Main && window.contains(episode.sleepDay))
      .groupBy(_.sleepDay)
      .values
      .map(_.maxBy(_.interval.wake.at))
      .toList
      .sortBy(_.sleepDay.toEpochDay)

  /** The circular median and standard deviation of the bedtimes and wake times of `mains`, which is not empty. */
  def usualOf(mains: List[SleepEpisode]): UsualNights =
    def spread(edge: SleepEpisode => SleepEdge): ClockSpread =
      val minutes = mains.map(episode => clockMinute(edge(episode)))
      ClockSpread(SleepRegularity.circularMedian(minutes), Math.round(SleepRegularity.circularSd(minutes)).toInt)
    UsualNights(spread(_.interval.onset), spread(_.interval.wake))

  private def spanOf(episode: SleepEpisode): NightSpan =
    val bar = SleepRegularity.barOf(episode)
    NightSpan(
      clockMinute(episode.interval.onset),
      clockMinute(episode.interval.wake),
      episode.duration.toMinutes.toInt,
      bar.fromMinute,
      bar.toMinute
    )

  private def clockMinute(edge: SleepEdge): Int =
    val local = edge.at.atZone(edge.zone).toLocalTime
    local.getHour * 60 + local.getMinute
end SleepNights
