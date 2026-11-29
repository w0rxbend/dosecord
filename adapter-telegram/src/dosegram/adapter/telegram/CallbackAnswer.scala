package dosegram.adapter.telegram

import dosegram.contracts.InteractionHandle
import dosegram.contracts.MessageHandle
import dosegram.contracts.RenderedMessage

import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/** The timing of the single callback answer (ARCHITECTURE TG-11, TG-12). All configuration. */
final case class AckTiming(
    /** If nothing answered by then, the watchdog sends the neutral answer. */
    watchdog: Duration,
    /** The watchdog of a tap the inbox settles, from the start of its processing: that tap is answered when processing
      * ends, so this only bounds a handler that does not return (supervisor decision, 2026-11-29).
      */
    inboxWatchdog: Duration,
    /** How long a neutral answer is held back so that a toast that follows can take its place, when no inbox settles
      * the tap (an update from the inbox holds it until the mediator has processed it).
      */
    neutralGrace: Duration,
    /** A query received longer ago than this is not answered at all: the API would reject the answer. */
    maxAge: Duration
)

object AckTiming:
  val Default: AckTiming =
    AckTiming(
      watchdog = Duration.ofMillis(1500),
      inboxWatchdog = Duration.ofSeconds(10),
      neutralGrace = Duration.ofMillis(300),
      maxAge = Duration.ofSeconds(30)
    )

/** A test-only view of each callback answer's timeline: the receipt, the requests, the watchdog and the one answer on
  * the wire, by query id, in wall-clock nanoseconds. Production passes [[AckTrace.Off]].
  */
trait AckTrace:
  def mark(queryId: String, event: String): Unit

object AckTrace:
  val Off: AckTrace = (_, _) => ()

/** What a [[CallbackAnswer]] needs from the adapter that created it. */
private[telegram] trait AnswerPort:
  def now(): Instant
  def schedule(delay: Duration)(task: () => Unit): Unit
  def trace: AckTrace = AckTrace.Off

  /** Puts the answer on the wire; reports a failure itself and never throws. */
  def answerQuery(queryId: String, toast: Option[String], waited: Duration): Unit
  def editMessage(handle: MessageHandle, rendered: RenderedMessage): Unit

/** The live handle of one callback query (ADR-015, ADR-019): exactly one `answerCallbackQuery` goes on the wire.
  *
  * The mediator answers with no toast before database work (ADR-013), and a handler's toast comes after it. Telegram
  * shows one answer only, so a neutral answer is held back for [[AckTiming.neutralGrace]]: a toast that arrives inside
  * that time is sent in its place, otherwise the neutral answer goes out. `acked` therefore reports whether the answer
  * is spent on the wire. The watchdog started at receipt sends the neutral answer at [[AckTiming.watchdog]] whatever
  * happened (TG-12); the first wire answer wins.
  *
  * A tap from the inbox (`settledByInbox`) holds the neutral answer until [[settle]], called once the mediator has
  * processed the tap, in place of the grace time: a toast that a slow handler gives still rides the answer, bounded by
  * [[AckTiming.inboxWatchdog]] (ADR-019 addenda of 2026-11-28 and 2026-11-29). Its age (TG-11) is judged when its
  * processing starts, so a tap taken in time is answered however long its handler ran.
  */
private[telegram] final class CallbackAnswer(
    queryId: String,
    source: Option[MessageHandle],
    timing: AckTiming,
    port: AnswerPort,
    /** When the update arrived: the inbox's receipt time for an update processed from the inbox (TG-11). */
    receivedAt: Instant,
    settledByInbox: Boolean = false
) extends InteractionHandle:

  private val spent = AtomicBoolean(false)
  private val neutralRequested = AtomicBoolean(false)
  private val tooOldAtStart = settledByInbox && isTooOld(Duration.between(receivedAt, port.now()))

  port.trace.mark(queryId, s"receipt inbox=$settledByInbox")
  port.schedule(if settledByInbox then timing.inboxWatchdog else timing.watchdog): () =>
    port.trace.mark(queryId, "watchdog")
    sendOnce(None)

  override def answer(toast: Option[String]): Unit =
    port.trace.mark(queryId, s"answer toast=${toast.isDefined} spent=${spent.get()}")
    toast match
      case Some(_) => sendOnce(toast)
      case None    =>
        if !settledByInbox && !spent.get() && neutralRequested.compareAndSet(false, true) then
          port.schedule(timing.neutralGrace)(() => sendOnce(None))

  override def editSource(rendered: RenderedMessage): Unit = source.foreach(port.editMessage(_, rendered))

  override def acked: Boolean = spent.get()

  /** The mediator has processed the tap: the answer goes now, with no toast, unless one is already spent. */
  def settle(): Unit =
    port.trace.mark(queryId, s"settle spent=${spent.get()}")
    sendOnce(None)

  /** Claims the single answer and sends it. A query older than `maxAge` (for a tap from the inbox: when its processing
    * started) is claimed and not sent (TG-11).
    */
  private def sendOnce(toast: Option[String]): Unit =
    if spent.compareAndSet(false, true) then
      val waited = Duration.between(receivedAt, port.now())
      port.trace.mark(queryId, s"send toast=${toast.isDefined} waited=${waited.toMillis}ms")
      val tooOld = if settledByInbox then tooOldAtStart else isTooOld(waited)
      if !tooOld then port.answerQuery(queryId, toast, waited)
      port.trace.mark(queryId, "sent")

  private def isTooOld(age: Duration): Boolean = age.compareTo(timing.maxAge) > 0
