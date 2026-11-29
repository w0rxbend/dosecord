package dosegram.app

import dosegram.infra.crypto.DataKeys
import dosegram.core.ports.Clock
import dosegram.core.scheduling.Materialiser
import dosegram.core.scheduling.ReminderLoop
import dosegram.infra.db.PgNotifyWake
import dosegram.infra.db.PgSuite
import dosegram.infra.db.PgUnitOfWork
import ox.fork
import ox.supervised

import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicReference

/** The stability review of 2026-11-14: a worker kept alive across a failed pass must still end when its scope is
  * cancelled, wherever the interrupt lands: in the database work of a pass, or in the wait for a wake.
  */
class WorkerLoopCancelPgSuite extends PgSuite:

  private val Rounds = 200

  /** The logger of the pool's warning about a connection that a failed statement broke. */
  private val BrokenConnectionLogger = "com.zaxxer.hikari.pool.ProxyConnection"

  test("cancelling the scope ends the reminder loop wherever the interrupt lands in its pass"):
    // One wake and one unit of work for every round: an interrupt that lands in the wake's read breaks its connection,
    // and the next round's first wait opens a new one, as in production. A fresh wake per round cost a connection and
    // its password exchange each time, and under the gate's load the 200 rounds outran the suite's time limit.
    val clock = Clock.system
    val log = ConcurrentLinkedQueue[String]()
    val passes = WorkerLoop.standard(line => log.add(line): Unit)
    val wake = PgNotifyWake(pg.jdbcUrl, pg.username, pg.password)
    val uow = PgUnitOfWork(dataSource, clock, DataKeys.development)
    val loop = ReminderLoop(uow, Materialiser(uow, clock), wake, clock, instance = "cancel-pg", pollInterval = Duration.ofMillis(2))
    // An interrupt that lands in a statement breaks its connection, and the pool warns about it with a stack trace on
    // the worker's own thread. On the console that warning is a native write no interrupt ends: with a slow reader of
    // the test output (the gate's load, or a reader that pauses) the worker sat in it past its scope (2026-11-29).
    // The expected warnings go nowhere during this test.
    val pool = scribe.Logger(BrokenConnectionLogger)
    pool.orphan().clearHandlers().replace(): Unit
    try
      (1 to Rounds).foreach: round =>
        val worker = AtomicReference[Thread]()
        val scope = Thread
          .ofVirtual()
          .start: () =>
            supervised:
              val _ = fork:
                worker.set(Thread.currentThread())
                passes.repeat("reminder loop")(() => { loop.step(); true })
              Thread.sleep(ThreadLocalRandom.current().nextLong(1, 40))
        scope.join(10000)
        // Where the worker is when it outlives its scope, so a failure names the call that kept it.
        def where: String = Option(worker.get()).fold("not started")(_.getStackTrace.take(40).mkString("\n  at "))
        assert(!scope.isAlive, s"round $round: the scope ended after its body; worker log: ${log.toArray.toList}; worker: $where")
    finally
      pool.replace(): Unit
      wake.close()

  test("cancelling the scope ends a wait for a wake that the interrupt never reached"):
    // The hang of 2026-11-14: a scope joined the reminder loop for more than ten minutes while the loop's fork sat in
    // the wake's blocking read. Here the pass loses the interrupt on purpose before it waits, as any code that catches
    // an InterruptedException would; only closing the wake on cancel can end the wait.
    val wake = PgNotifyWake(pg.jdbcUrl, pg.username, pg.password)
    val passes = WorkerLoop.standard(_ => ())
    val swallowing = CountDownLatch(1)
    val scope = Thread
      .ofVirtual()
      .start: () =>
        supervised:
          Workers.closeOnCancel(wake)
          val _ = fork:
            passes.repeat("reminder loop"): () =>
              swallowing.countDown()
              try Thread.sleep(Long.MaxValue)
              catch case _: InterruptedException => () // the interrupt is lost here
              wake.awaitOrTimeout(Duration.ofMinutes(10))
              true
          swallowing.await()
    try
      scope.join(10000)
      assert(!scope.isAlive, "the scope ended within 10 s of its body")
    finally wake.close()
