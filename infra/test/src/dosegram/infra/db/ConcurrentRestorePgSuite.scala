package dosegram.infra.db

import dosegram.core.application.hydration.HydrationService
import dosegram.core.application.hydration.LogWater
import dosegram.core.application.mood.CheckIn
import dosegram.core.application.mood.MoodService
import dosegram.core.application.nutrition.LogMeal
import dosegram.core.application.nutrition.MealInput
import dosegram.core.application.nutrition.NutritionService
import dosegram.core.application.sleep.EnterSleep
import dosegram.core.application.sleep.SleepInput
import dosegram.core.application.sleep.SleepService
import dosegram.core.domain.EntryDay
import dosegram.core.domain.EntrySource
import dosegram.core.domain.hydration.WaterAmount
import dosegram.core.domain.mood.Valence
import dosegram.core.domain.nutrition.MealType
import dosegram.core.domain.sleep.SleepKind
import dosegram.core.ports.IdSource
import dosegram.core.ports.Tx
import dosegram.infra.crypto.DataKeys

import java.security.SecureRandom
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import scala.language.implicitConversions

/** Two restorations of one deleted entry with two idempotency keys (the Undo of a delete in two Mini App tabs, or a
  * retry that lost its key; verification of 2026-11-28, fifth round): the first locks the deleted entry, so the second
  * waits for it, sees the entry back and restores nothing. One live copy names the deleted entry, in every domain.
  */
class ConcurrentRestorePgSuite extends PgSuite:

  private val now = Instant.parse("2026-06-30T15:00:00Z")
  private lazy val fixtures = Fixtures(dataSource)
  private val ids = IdSource.uuidV7(SecureRandom())
  private val clock = MutableClock(now)
  private lazy val uow = TransactionalTracking.everyPurposeGranted(PgUnitOfWork(dataSource, clock, DataKeys.development))

  /** One domain's record, delete and restore; `restore` is true when it brought the entry back. */
  private final case class Domain(
      table: String,
      record: (Tx, UUID) => UUID,
      delete: (Tx, UUID, UUID) => Unit,
      restore: (Tx, UUID, UUID, String) => Boolean
  )

  private val water = HydrationService(clock, ids)
  private val moods = MoodService(clock, ids)
  private val meals = NutritionService(clock, ids)
  private val sleep = SleepService(clock, ids)

  private def right[A](result: Either[?, A]): A = result.fold(refusal => fail(s"refused: $refusal"), identity)

  private val domains = List(
    Domain(
      "hydration_entries",
      (tx, account) =>
        val amount = WaterAmount.ofMillilitres(250).toOption.get
        right(water.log(tx, LogWater(account, amount, EntryDay.Today, EntrySource.Bot, "drink"))).entry.id,
      (tx, account, id) => right(water.delete(tx, account, id)),
      (tx, account, id, key) => water.restore(tx, account, id, key).isRight
    ),
    Domain(
      "mood_checkins",
      (tx, account) =>
        val command = CheckIn(account, Valence.of(4).get, None, Nil, EntryDay.Today, EntrySource.Bot, "feel")
        right(moods.checkIn(tx, command)).checkin.id,
      (tx, account, id) => right(moods.delete(tx, account, id)),
      (tx, account, id, key) => moods.restore(tx, account, id, key).isRight
    ),
    Domain(
      "meals",
      (tx, account) =>
        val command = LogMeal(account, MealInput(MealType.Lunch, None, None), EntrySource.Bot, "eat")
        right(meals.log(tx, command)).entry.id,
      (tx, account, id) => right(meals.delete(tx, account, id)),
      (tx, account, id, key) => meals.restore(tx, account, id, key).isRight
    ),
    Domain(
      "sleep_episodes",
      (tx, account) =>
        val night = EnterSleep(
          SleepInput(account, EntrySource.Bot, "night"),
          SleepKind.Main,
          now.minus(Duration.ofHours(9)),
          now.minus(Duration.ofHours(1))
        )
        right(sleep.enter(tx, night)).episode.id,
      (tx, account, id) => right(sleep.delete(tx, account, id)),
      (tx, account, id, key) => sleep.restore(tx, SleepInput(account, EntrySource.Bot, key), id).isRight
    )
  )

  /** Whether another transaction of the database waits for a row lock. */
  private def lockWaiter(): Boolean = withConnection: conn =>
    given Connection = conn
    sql"""SELECT count(*) FROM pg_stat_activity
          WHERE datname = current_database() AND wait_event_type = 'Lock'""".queryOne[Int]().exists(_ > 0)

  domains.foreach: domain =>
    test(s"two concurrent restorations of one deleted entry with two keys bring it back once: ${domain.table}"):
      val account = fixtures.account("Europe/Kyiv")
      val id = uow.transaction(domain.record(_, account))
      uow.transaction(domain.delete(_, account, id))
      val restored = CountDownLatch(1)
      val release = CountDownLatch(1)
      val first = CompletableFuture[Boolean]()
      val second = CompletableFuture[Boolean]()
      // The first restoration has written its copy and holds its transaction open.
      Thread.ofVirtual().start: () =>
        try
          first.complete(uow.transaction: tx =>
            val done = domain.restore(tx, account, id, "restore-a")
            restored.countDown()
            release.await()
            done)
        catch case e: Throwable => first.completeExceptionally(e)
        finally restored.countDown()
      restored.await()
      Thread.ofVirtual().start: () =>
        try second.complete(uow.transaction(domain.restore(_, account, id, "restore-b")))
        catch case e: Throwable => second.completeExceptionally(e)
      // Without a lock the second one commits its own copy now; with it, it waits for the first.
      val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos
      while !second.isDone && !lockWaiter() && System.nanoTime() < deadline do Thread.sleep(10)
      release.countDown()
      assertEquals((first.get(), second.get()), (true, false), "the first restores, the second finds it back")
      val copies = withConnection: conn =>
        // The table name is one of this suite's four constants, never input.
        val st = conn.prepareStatement(s"SELECT count(*) FROM ${domain.table} WHERE account_id = ? AND supersedes_id = ?")
        try
          st.setObject(1, account)
          st.setObject(2, id)
          val rs = st.executeQuery()
          rs.next()
          rs.getInt(1)
        finally st.close()
      assertEquals(copies, 1, s"${domain.table}: one copy names the deleted entry")
