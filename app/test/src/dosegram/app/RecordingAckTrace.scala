package dosegram.app

import dosegram.adapter.telegram.AckTrace

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

/** Records every mark of the adapter's callback answers with its wall-clock time and thread. */
final class RecordingAckTrace extends AckTrace:
  private final case class Mark(queryId: String, event: String, nanos: Long, thread: String)
  private val marks = ConcurrentLinkedQueue[Mark]()

  override def mark(queryId: String, event: String): Unit =
    marks.add(Mark(queryId, event, System.nanoTime(), Thread.currentThread().getName))
    ()

  /** Whether `queryId` has a mark that starts with `event`. */
  def has(queryId: String, event: String): Boolean =
    marks.asScala.exists(m => m.queryId == queryId && m.event.startsWith(event))

  /** The timeline of `queryId`, each mark in milliseconds after its first. */
  def of(queryId: String): String =
    val own = marks.asScala.filter(_.queryId == queryId).toList.sortBy(_.nanos)
    own.headOption.fold(s"no marks for $queryId"): first =>
      own.map(m => f"+${(m.nanos - first.nanos) / 1e6}%.1f ms ${m.event} [${m.thread}]").mkString(s"trace of $queryId: ", "; ", "")
