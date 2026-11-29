package dosegram.core.application.insights

import dosegram.core.application.FakeConsent
import dosegram.core.application.InMemoryTracking
import dosegram.core.application.ManualClock
import dosegram.core.application.SequentialIds
import dosegram.core.application.TrackingTxDouble
import dosegram.core.application.hydration.HydrationService
import dosegram.core.application.hydration.LogWater
import dosegram.core.domain.EntryDay
import dosegram.core.domain.EntrySource
import dosegram.core.domain.hydration.WaterAmount
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.RollupDomain
import dosegram.core.domain.insights.RollupKey
import dosegram.core.domain.insights.RollupMetrics
import dosegram.core.ports.DoseHistoryRepository
import dosegram.core.ports.HydrationRepository
import dosegram.core.ports.MealRepository
import dosegram.core.ports.MoodRepository
import dosegram.core.ports.RollupRepository
import dosegram.core.ports.SleepRepository
import dosegram.core.ports.TrackingRepositories

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** A read of the rollups while another transaction holds a day's key (ARCHITECTURE INS-03): the read cannot take the
  * key, and the holder may commit at any moment between the read's statements.
  */
class RollupServiceSuite extends munit.FunSuite:

  private val account = UUID.fromString("00000000-0000-7000-8000-0000000000d1")
  private val now = Instant.parse("2026-11-01T12:10:00Z")
  private val today = LocalDate.parse("2026-11-01")
  private val day = DateRange.single(today)

  test("a day whose holder commits between the read's look at the queue and at the stored rollups is still shown"):
    // The 60-day report simulation on a loaded host (verification of 2026-11-29): the morning summary read yesterday
    // while the rollup worker held its key; the worker committed after the read had listed the stored rollups and
    // before it looked at the queue, so the read saw neither and recorded "no records".
    val clock = ManualClock(now)
    val tables = InMemoryTracking(Map(account -> ZoneId.of("Europe/London")))
    val consent = FakeConsent.all(account)
    val tx = TrackingTxDouble(tables, consent)
    val amount = WaterAmount.ofMillilitres(700).toOption.get
    assert(HydrationService(clock, SequentialIds()).log(tx, LogWater(account, amount, EntryDay.Today, EntrySource.Bot, "k")).isRight)
    val holder = RollupService(tx, clock)
    var committed = false
    // The holder's commit: the key leaves the queue and the day's rollup is stored, both at once.
    def commitOnce(): Unit =
      if !committed then
        committed = true
        holder.refresh(tx, account, RollupDomain.Hydration, day)
    val held: RollupRepository = new RollupRepository:
      private val real = tables.rollups
      override def claimDirty(limit: Int): List[RollupKey] = real.claimDirty(limit)
      // The holder has the key locked: the read skips it.
      override def claimDirtyIn(accountId: UUID, domain: RollupDomain, range: DateRange): List[LocalDate] = Nil
      override def dirtyIn(accountId: UUID, domain: RollupDomain, range: DateRange): List[LocalDate] =
        val seen = real.dirtyIn(accountId, domain, range)
        commitOnce()
        seen
      override def list(accountId: UUID, domain: RollupDomain, range: DateRange): Map[LocalDate, RollupMetrics] =
        val seen = real.list(accountId, domain, range)
        commitOnce()
        seen
      override def put(key: RollupKey, metrics: RollupMetrics, computedAt: Instant): Unit = real.put(key, metrics, computedAt)
      override def remove(key: RollupKey): Unit = real.remove(key)
      override def markDirty(accountId: UUID, domain: RollupDomain, range: DateRange, at: Instant): Unit =
        real.markDirty(accountId, domain, range, at)
      override def markStale(): Int = real.markStale()
    val view = new TrackingRepositories:
      override def hydration: HydrationRepository = tables.hydration
      override def mood: MoodRepository = tables.mood
      override def rollups: RollupRepository = held
      override def doseHistory: DoseHistoryRepository = tables.doseHistory
      override def sleep: SleepRepository = tables.sleep
      override def meals: MealRepository = tables.meals
    val reader = TrackingTxDouble(tables, consent, trackingView = Some(view))
    val shown = RollupService(reader, clock).days(reader, account, RollupDomain.Hydration, day)
    assert(committed, "the holder committed during the read")
    shown.get(today) match
      case Some(RollupMetrics.Hydration(water)) => assertEquals(water.totalMl, 700)
      case other                                => fail(s"the day is missing from the read: $other")
