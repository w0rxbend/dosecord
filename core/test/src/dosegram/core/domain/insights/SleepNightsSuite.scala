package dosegram.core.domain.insights

import dosegram.core.domain.EntrySource
import dosegram.core.domain.sleep.Confidence
import dosegram.core.domain.sleep.EdgeSource
import dosegram.core.domain.sleep.SleepEdge
import dosegram.core.domain.sleep.SleepEpisode
import dosegram.core.domain.sleep.SleepInterval
import dosegram.core.domain.sleep.SleepKind
import dosegram.core.domain.sleep.SleepOrigin
import dosegram.core.domain.sleep.SleepTier

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** The last 30 nights at a glance (VISUALS IMG-32, supervisor decision, 2026-11-28): one day per sleep day of the
  * window, a gap where no main sleep was recorded, naps on their day, and the usual times behind the 14-night gate,
  * the same figures the rhythm of the day states.
  */
class SleepNightsSuite extends munit.FunSuite:

  private val kyiv = ZoneId.of("Europe/Kyiv")
  private val today = LocalDate.of(2026, 11, 26)
  private val window = SleepNights.window(today)

  private def episode(wakeDay: LocalDate, bed: LocalTime, wake: LocalTime, kind: SleepKind = SleepKind.Main) =
    val wakeAt = wakeDay.atTime(wake).atZone(kyiv).toInstant
    val bedDay = if bed.isAfter(wake) then wakeDay.minusDays(1) else wakeDay
    episodeAt(bedDay.atTime(bed).atZone(kyiv).toInstant, wakeAt, kind)

  private def episodeAt(onsetAt: Instant, wakeAt: Instant, kind: SleepKind) =
    SleepEpisode(
      UUID.randomUUID(),
      UUID.randomUUID(),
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

  private def nights(count: Int, bed: LocalTime = LocalTime.of(23, 30), wake: LocalTime = LocalTime.of(7, 0)) =
    (0 until count).toList.map(back => episode(today.minusDays(back.toLong), bed, wake))

  test("every day of the 30 is a row, oldest first; a day without a main sleep has no night"):
    val figures = SleepNights.of(nights(3), window)
    assertEquals(figures.days.size, 30)
    assertEquals(figures.days.head.date, today.minusDays(29))
    assertEquals(figures.days.last.date, today)
    assertEquals(figures.days.count(_.night.isDefined), 3)
    assertEquals(figures.days.head.night, None)
    assertEquals(figures.nights, 3)

  test("a night keeps its clock times, its true length and its place after 18:00 of the evening before"):
    val figures = SleepNights.of(List(episode(today, LocalTime.of(23, 30), LocalTime.of(7, 10))), window)
    assertEquals(figures.days.last.night, Some(NightSpan(23 * 60 + 30, 7 * 60 + 10, 460, 330, 790)))

  test("a nap is drawn on its own day and is neither a night nor part of a figure"):
    val nap = episode(today, LocalTime.of(14, 0), LocalTime.of(14, 30), SleepKind.Nap)
    val figures = SleepNights.of(nap :: nights(1), window)
    assertEquals(figures.days.last.naps.map(_.minutes), List(30))
    assertEquals(figures.naps, 1)
    assertEquals(figures.nights, 1)
    val napOnly = SleepNights.of(List(nap), window)
    assert(napOnly.hasRecords)
    assertEquals(napOnly.nights, 0)
    assertEquals(napOnly.days.last.night, None)

  test("the usual times are withheld below 14 nights and shown from 14, as the rhythm of the day shows them"):
    assertEquals(SleepNights.of(nights(13), window).usual, Stat.Insufficient(13, 14, window))
    val shown = SleepNights.of(nights(14), window).usual.shown
    assertEquals(shown, Some(UsualNights(ClockSpread(23 * 60 + 30, 0), ClockSpread(7 * 60, 0))))
    val rhythm = DayRhythm.of(
      window,
      RhythmSources(
        days = YearSources(None, None, None, Some(SleepStats.byDay(nights(14))), None),
        zone = kyiv,
        sleep = nights(14)
      )
    )
    val detail = rhythm.rows.flatMap(_.pattern.shown).map(_.detail)
    assertEquals(detail, List(RhythmDetail.Nights(ClockSpread(23 * 60 + 30, 0), ClockSpread(7 * 60, 0))))

  test("bedtimes on both sides of midnight have a usual time between them, not a mean near noon"):
    val mixed = (0 until 14).toList.map: back =>
      val bed = if back % 2 == 0 then LocalTime.of(23, 30) else LocalTime.of(0, 30)
      episode(today.minusDays(back.toLong), bed, LocalTime.of(7, 0))
    val usual = SleepNights.of(mixed, window).usual.shown.get
    assert(Set(23 * 60 + 30, 30).contains(usual.bedtime.typicalMinute), usual)
    assertEqualsDouble(usual.bedtime.spreadMinutes.toDouble, 30.0, 1.0)

  test("a voided night and a night outside the window are left out"):
    val voided = episode(today, LocalTime.of(23, 0), LocalTime.of(7, 0)).copy(voidedAt = Some(Instant.EPOCH))
    val old = episode(today.minusDays(30), LocalTime.of(23, 0), LocalTime.of(7, 0))
    val figures = SleepNights.of(List(voided, old), window)
    assert(!figures.hasRecords)
    assertEquals(figures.nights, 0)

  test("the night of a daylight-saving change keeps the hours that passed"):
    // Europe/Kyiv falls back at 04:00 on 25 October 2026: 23:00 to 07:00 on the clock is nine hours.
    val night = episode(LocalDate.of(2026, 10, 25), LocalTime.of(23, 0), LocalTime.of(7, 0))
    val figures = SleepNights.of(List(night), SleepNights.window(LocalDate.of(2026, 10, 25)))
    assertEquals(figures.days.last.night.map(span => (span.bedtimeMinute, span.wakeMinute, span.minutes)),
      Some((23 * 60, 7 * 60, 540)))
end SleepNightsSuite
