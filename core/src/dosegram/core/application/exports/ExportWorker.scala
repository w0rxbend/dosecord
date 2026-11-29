package dosegram.core.application.exports

import dosegram.core.domain.copy.Lang
import dosegram.core.domain.insights.DateRange
import dosegram.core.ports.AuditActor
import dosegram.core.ports.AuditChannel
import dosegram.core.ports.AuditEvent
import dosegram.core.ports.AuditEventType
import dosegram.core.ports.Clock
import dosegram.core.ports.ExportFile
import dosegram.core.ports.ExportJob
import dosegram.core.ports.ExportKind
import dosegram.core.ports.ExportRepository
import dosegram.core.ports.IdSource
import dosegram.core.ports.RecordSummaryRenderer
import dosegram.core.ports.SummaryDocument
import dosegram.core.ports.Tx
import dosegram.core.ports.UnitOfWork

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import scala.util.control.NonFatal

/** The background half of the export (PRODUCT_SPEC R-IMX-2, ROADMAP G3.10): builds the oldest confirmed export, keeps
  * its file for 15 minutes, and tells the account's chat that it is ready, or that it could not be made. The deleting
  * job empties every file past its lifetime. A failure is logged by the job and the kind of failure only.
  *
  * A job takes two transactions with the drawing between them (ARCHITECTURE section 9.7): the first claims it and reads
  * what the file is made of, the record summary is drawn outside every transaction, and the second stores the file only
  * while the job is still queued. A second worker process could draw the same job meanwhile; only the first to finish
  * stores it and tells the chat.
  */
final class ExportWorker(
    uow: UnitOfWork,
    clock: Clock,
    ids: IdSource,
    summaries: RecordSummaries,
    renderer: RecordSummaryRenderer,
    messages: ExportMessages,
    log: String => Unit
):
  import ExportWorker.*

  /** Builds one queued export; `false` when none was queued. */
  def runOnce(): Boolean =
    uow.transaction(claim) match
      case None        => false
      case Some(claim) =>
        // The file and its message are in the account's language (ROADMAP G2.22).
        Lang.within(claim.lang):
          val built = claim.contents.flatMap(draw)
          uow.transaction(finish(_, claim.job, built))
        true

  /** The deleting job of ARCHITECTURE section 15.6: returns how many exports it ended. */
  def sweep(): Int = uow.transaction(_.exports.expire(clock.now(), ExportRepository.ConfirmationWindow))

  /** Takes the oldest queued job and reads what its file is made of. A failed read rolls back to the savepoint, so the
    * job is failed in the second transaction instead of claimed again.
    */
  private def claim(tx: Tx): Option[Claim] =
    tx.exports
      .claimQueued()
      .map: job =>
        val lang = tx.accounts.languageOf(job.accountId)
        val now = clock.now()
        val contents =
          try tx.savepoint(Lang.within(lang)(read(tx, job, now)))
          catch case NonFatal(cause) => Left(cause.getClass.getSimpleName)
        Claim(job, lang, contents)

  private def read(tx: Tx, job: ExportJob, now: Instant): Either[String, Contents] =
    (job.kind, job.period) match
      case (ExportKind.FullArchive, _)              => Right(Contents.Made(tx.exports.archive(job.accountId, now)))
      case (ExportKind.RecordSummary, Some(period)) => Right(summary(tx, job, period, now))
      case (ExportKind.RecordSummary, None)         => Left("no period")

  private def summary(tx: Tx, job: ExportJob, period: DateRange, now: Instant): Contents =
    val zone = ZoneId.of(tx.accounts.timezoneOf(job.accountId).getOrElse("UTC"))
    val document = summaries.document(tx, job.accountId, period, zone, now, job.withNames)
    Contents.ToDraw(document, s"dosegram-report-${FileDate.format(now.atZone(zone))}.pdf")

  /** The record summary drawn, outside every transaction; a failure is its class name only. */
  private def draw(contents: Contents): Either[String, ExportFile] =
    contents match
      case Contents.Made(file)             => Right(file)
      case Contents.ToDraw(document, name) =>
        try renderer.render(document).map(ExportFile(name, RecordSummaryRenderer.Mime, _))
        catch case NonFatal(cause) => Left(cause.getClass.getSimpleName)

  /** Stores the file, or the failure, of a job that is still queued, and tells the chat. */
  private def finish(tx: Tx, job: ExportJob, built: Either[String, ExportFile]): Unit =
    if tx.exports.lockQueued(job.id) then
      val now = clock.now()
      built match
        case Right(file) =>
          tx.exports.complete(job.id, file, now, now.plus(ExportRepository.FileLifetime))
          tx.auditLog.record(
            AuditEvent(
              AuditEventType.ExportCompleted,
              AuditActor.System("export_worker"),
              Some(job.accountId),
              "export",
              Some(job.id),
              "export",
              AuditChannel.Scheduler
            )
          )
          ExportRequests.enqueue(tx, ids, job.accountId, messages.ready(job), s"export:${job.id}:ready", now)
        case Left(reason) =>
          log(s"export ${job.id} (${job.kind.db}) failed: $reason")
          tx.exports.fail(job.id, now)
          ExportRequests.enqueue(tx, ids, job.accountId, messages.failed(job), s"export:${job.id}:failed", now)

object ExportWorker:
  private val FileDate = DateTimeFormatter.ofPattern("yyyyMMdd")

  /** A claimed job, its account's language and what its file is made of, or why that could not be read. */
  private final case class Claim(job: ExportJob, lang: Lang, contents: Either[String, Contents])

  /** The full archive is made in the first transaction; the record summary is a document to draw after it. */
  private enum Contents:
    case Made(file: ExportFile)
    case ToDraw(document: SummaryDocument, fileName: String)
