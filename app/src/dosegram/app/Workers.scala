package dosegram.app

import dosegram.contracts.ChatAdapter
import dosegram.contracts.ChatRef
import dosegram.core.application.Application
import dosegram.core.application.exports.ExportMessages
import dosegram.core.application.exports.ExportRequests
import dosegram.core.application.exports.ExportWorker
import dosegram.core.application.exports.RecordSummaries
import dosegram.core.application.exports.SummaryCharts
import dosegram.core.application.hydration.HydrationService
import dosegram.core.application.insights.ReportComposer
import dosegram.core.application.insights.RollupService
import dosegram.core.application.insights.StatsQueryService
import dosegram.core.application.reminders.PromptMessages
import dosegram.core.application.reports.ReportWorker
import dosegram.core.chat.CallbackCodec
import dosegram.core.chat.SessionSweeper
import dosegram.core.ports.Clock
import dosegram.core.ports.IdSource
import dosegram.core.ports.LoopMetrics
import dosegram.core.ports.UnitOfWork
import dosegram.core.ports.Wake
import dosegram.core.scheduling.CatalogueOutboxRenderer
import dosegram.core.scheduling.Materialiser
import dosegram.core.scheduling.MedicationDepthLoop
import dosegram.core.scheduling.OutboxDispatcher
import dosegram.core.scheduling.OutboxRenderer
import dosegram.core.scheduling.PromptLoop
import dosegram.core.scheduling.PromptOutboxRenderer
import dosegram.core.scheduling.ReminderLoop
import dosegram.core.scheduling.ReportPrerender
import dosegram.core.scheduling.ScheduleLifecycle
import dosegram.core.scheduling.TokenBuckets
import dosegram.infra.Metrics
import dosegram.infra.MicrometerImageMetrics
import dosegram.infra.MicrometerLoopMetrics
import dosegram.infra.MicrometerOutboxMetrics
import dosegram.infra.Settings
import dosegram.infra.crypto.DataKeys
import dosegram.infra.db.PgInboundInbox
import dosegram.infra.db.PgNotifyWake
import dosegram.infra.db.PgOpsHealth
import dosegram.infra.db.PgRenderAssets
import dosegram.infra.db.PgTelegramFileCache
import dosegram.infra.db.PgUnitOfWork
import dosegram.infra.db.PgVendorLocks
import ox.Ox
import ox.fork
import ox.never
import ox.useCloseableInScope

import java.time.Duration
import javax.sql.DataSource

/** The worker half of the process (docs/dosegram/ARCHITECTURE.md section 4.1): the wake listener, the materialiser, the
  * reminder loop, one outbox dispatcher per vendor under that vendor's ownership lock, the session sweeper, the rollup
  * worker and the purge of the image stores. Each runs in a fork of the root scope. A failed pass of a worker is logged
  * and retried after a backoff ([[WorkerLoop]]), so a database blip does not stop the process; a failure of a step the
  * start depends on (the wake connection, the first materialiser pass, the ownership lock) still fails the scope and
  * the process restarts (DESIGN.md section 3).
  *
  * Only the forks that call a vendor go through the [[ClaimGate]]: the reminder loop, the materialiser, the rollup
  * worker and the purge write to the database alone, one transaction per unit, so cancelling them with the scope loses
  * nothing.
  */
final class Workers(settings: Settings, dataSource: DataSource, parts: Launch.Parts):

  private val clock = parts.clock
  private val keys = DataKeys(settings.kek, clock)
  private val uow = PgUnitOfWork(dataSource, clock, keys)
  private val codec = CallbackCodec(settings.callbackKeys)

  /** Starts every worker fork in the order of DESIGN.md section 12: wake listener, materialiser, reminder loop, outbox
    * dispatchers, session sweeper.
    */
  def start(gate: ClaimGate, log: String => Unit)(using Ox): Unit =
    val passes = WorkerLoop.standard(log)
    val wake = useCloseableInScope(PgNotifyWake(settings.databaseUrl))
    Workers.closeOnCancel(wake)
    val loopMetrics = MicrometerLoopMetrics()
    val materialiser = Materialiser(uow, clock, loopMetrics)
    startMaterialiser(materialiser, passes)
    startReminderLoop(materialiser, wake, loopMetrics, passes)
    parts.adapters.foreach((vendor, adapter) => startDispatcher(vendor, adapter, gate, passes))
    startSessionSweeper(gate, passes)
    startRollupWorker(log, passes)
    startImagePurge(passes)
    startPromptLoop(log, passes)
    startMedicationDepthLoop(log, passes)
    startInboxPurge(passes)
    startExportWorker(log, passes)
    startReportWorkers(log, passes)
    startOwnerAlerts(gate, log, passes)
    log(s"workers started: outbox vendors=${parts.adapters.keys.mkString(",")}")

  /** The first pass finishes before the reminder loop starts, so rows that an outage swallowed exist before anything is
    * claimed (DESIGN.md section 7.5); later passes follow the materialiser period.
    */
  private def startMaterialiser(materialiser: Materialiser, passes: WorkerLoop)(using Ox): Unit =
    materialiser.runOnce()
    fork:
      passes.repeat("materialiser"): () =>
        Thread.sleep(parts.cadence.materialiserPeriod.toMillis)
        materialiser.runOnce()
        true
    ()

  private def startReminderLoop(materialiser: Materialiser, wake: Wake, metrics: LoopMetrics, passes: WorkerLoop)(using
      Ox
  ): Unit =
    val loop = ReminderLoop(
      uow,
      materialiser,
      wake,
      clock,
      instance = settings.instanceId,
      role = settings.role.envName,
      pollInterval = parts.cadence.reminderPoll,
      metrics = metrics
    )
    Metrics.registerSchedulerTickAge(settings.instanceId, clock, loop.lastTickCompletedAt)
    fork:
      passes.repeat("reminder loop"): () =>
        loop.step()
        true
    ()

  private def startDispatcher(vendor: String, adapter: ChatAdapter, gate: ClaimGate, passes: WorkerLoop)(using
      Ox
  ): Unit =
    val dispatcher = OutboxDispatcher(
      uow,
      Map(vendor -> adapter),
      Workers.outboxRenderer(uow, codec, clock),
      clock,
      metrics = MicrometerOutboxMetrics(),
      buckets = Some(TokenBuckets(clock, TokenBuckets.defaults)),
      stickers = parts.images.stickers
    )
    fork:
      // Ownership before the first claim (ADR-009): a second process that hosts this vendor waits here.
      useCloseableInScope(PgVendorLocks(dataSource, Seq(vendor))).lockAll()
      passes.repeat(s"outbox dispatcher $vendor"):
        Workers.whileClaiming(gate, parts.cadence.outboxIdlePoll)(() => dispatcher.dispatchOnce())
    ()

  private def startSessionSweeper(gate: ClaimGate, passes: WorkerLoop)(using Ox): Unit =
    val sweeper = SessionSweeper(uow, parts.adapters, codec, clock)
    fork:
      passes.repeat("session sweeper"):
        Workers.whileClaiming(gate, parts.cadence.sessionSweepPeriod): () =>
          val report = sweeper.sweepOnce()
          report.graced + report.aborted
    ()

  /** Drains the rollup queue (ARCHITECTURE section 11.1, INS-01): a day a write made dirty is recomputed here, so a
    * read finds it ready. A read still refreshes the days of its own range, so it never shows a stale one either way.
    * Before the first pass the start queues every rollup an earlier release stored under another definition.
    */
  private def startRollupWorker(log: String => Unit, passes: WorkerLoop)(using Ox): Unit =
    val rollups = RollupService(uow, clock)
    val stale = rollups.queueStale()
    if stale > 0 then log(s"rollups: queued $stale day(s) stored by an earlier version")
    fork:
      passes.repeat("rollup worker"): () =>
        if rollups.drain(Workers.RollupBatch) == 0 then Thread.sleep(parts.cadence.rollupIdlePoll.toMillis)
        true
    ()

  /** The deleting jobs of the image stores (ROADMAP G1.10): the bytes of an image one hour after it was drawn, and a
    * file id that no send has used for [[Workers.FileIdUnusedFor]].
    */
  private def startImagePurge(passes: WorkerLoop)(using Ox): Unit =
    val assets = PgRenderAssets(dataSource, keys)
    // Pruning is by last use, whichever bot the file id belongs to.
    val fileIds = PgTelegramFileCache(dataSource, botId = 0L, keys)
    fork:
      passes.repeat("image purge"): () =>
        val now = clock.now()
        assets.purge(now)
        fileIds.forgetUnusedSince(now.minus(Workers.FileIdUnusedFor))
        uow.transaction(ReportWorker.purge(_, now))
        Thread.sleep(parts.cadence.imagePurgePeriod.toMillis)
        true
    ()

  /** The deleting job of the inbound stores (ROADMAP G1.7, ARCHITECTURE section 15.6): inbox bodies after 24 hours,
    * inbox and `inbound_events` rows after 7 days. A processed body is deleted when it is processed.
    */
  private def startInboxPurge(passes: WorkerLoop)(using Ox): Unit =
    val inbox = PgInboundInbox(dataSource, keys)
    fork:
      passes.repeat("inbox purge"): () =>
        inbox.purge(clock.now())
        Thread.sleep(parts.cadence.inboxPurgePeriod.toMillis)
        true
    ()

  /** The prompt loop (ADR-023): water, mood and sleep prompts through the outbox, at the reminder poll. A plan that
    * fails is logged by id and error class only, and the others go on.
    */
  private def startPromptLoop(log: String => Unit, passes: WorkerLoop)(using Ox): Unit =
    val reports = ReportComposer(
      StatsQueryService(RollupService(uow, clock), clock),
      parts.images.cards,
      parts.images.drawing,
      codec,
      MicrometerImageMetrics.textFallback
    )
    val loop = PromptLoop(
      uow,
      clock,
      IdSource.uuidV7(java.security.SecureRandom()),
      PromptMessages(codec),
      HydrationService(clock, IdSource.uuidV7(java.security.SecureRandom())),
      Application.reminderSettings(clock),
      reports,
      (plan, error) => log(s"prompt plan $plan failed: ${error.getClass.getSimpleName}")
    )
    fork:
      passes.repeat("prompt loop"): () =>
        loop.tick()
        loop.offerReports()
        Thread.sleep(parts.cadence.reminderPoll.toMillis)
        true
    startReportPrerender(reports, log, passes)

  /** The pre-render of the scheduled reports (VISUALS VA-PS-08), apart from the prompt loop so that a drawing never
    * delays a prompt. It writes the asset store only, so cancelling it with the scope loses nothing.
    */
  private def startReportPrerender(reports: ReportComposer, log: String => Unit, passes: WorkerLoop)(using Ox): Unit =
    val prerender = ReportPrerender(
      uow,
      clock,
      Application.reminderSettings(clock),
      reports,
      parts.images.drawing,
      (plan, error) => log(s"report pre-render of plan $plan failed: ${error.getClass.getSimpleName}")
    )
    fork:
      passes.repeat("report pre-render"): () =>
        prerender.tick()
        Thread.sleep(parts.cadence.reminderPoll.toMillis)
        true
    ()

  /** The resume dates of paused medications and the refill notices (ROADMAP G9.10, G9.12), at the reminder poll. A row
    * that fails is logged by id and error class only.
    */
  private def startMedicationDepthLoop(log: String => Unit, passes: WorkerLoop)(using Ox): Unit =
    val loop = MedicationDepthLoop(
      uow,
      clock,
      IdSource.uuidV7(java.security.SecureRandom()),
      codec,
      ScheduleLifecycle(uow, clock),
      (id, error) => log(s"medication depth row $id failed: ${error.getClass.getSimpleName}")
    )
    fork:
      passes.repeat("medication depth loop"): () =>
        loop.tick()
        Thread.sleep(parts.cadence.reminderPoll.toMillis)
        true
    ()

  /** The export worker and its deleting job (ROADMAP G3.10): builds the confirmed exports one by one, and empties every
    * file 15 minutes after it was ready. The record summary needs the font pack of the image settings, and draws its
    * charts with the process's rasteriser when it has one.
    */
  private def startExportWorker(log: String => Unit, passes: WorkerLoop)(using Ox): Unit =
    val rollups = RollupService(uow, clock)
    val worker = ExportWorker(
      uow,
      clock,
      IdSource.uuidV7(java.security.SecureRandom()),
      RecordSummaries(rollups, Some(SummaryCharts(StatsQueryService(rollups, clock), parts.images.cards))),
      PdfRecordSummaryRenderer.from(settings.render, parts.images.figures),
      ExportMessages(codec),
      log
    )
    fork:
      passes.repeat("export worker"): () =>
        worker.sweep()
        if !worker.runOnce() then Thread.sleep(parts.cadence.exportIdlePoll.toMillis)
        true
    ()

  /** The report workers of ROADMAP G4.3: two forks, one per raster process of ARCHITECTURE RND-07, each drawing one
    * request at a time outside every transaction. They write the database and hand messages to the outbox, never to a
    * vendor, so cancelling them with the scope loses nothing: a claimed request is taken again after its lease.
    */
  private def startReportWorkers(log: String => Unit, passes: WorkerLoop)(using Ox): Unit =
    val worker = ReportWorker(
      uow,
      parts.images.drawing,
      clock,
      IdSource.uuidV7(java.security.SecureRandom()),
      log,
      MicrometerImageMetrics.textFallback,
      parts.images.stickers,
      MicrometerImageMetrics.dropped
    )
    (1 to Workers.ReportWorkers).foreach: n =>
      fork:
        passes.repeat(s"report worker $n"): () =>
          if !worker.runOnce() then Thread.sleep(parts.cadence.reportIdlePoll.toMillis)
          true
    ()

  /** The owner alerts of OPS-A2 ([[OwnerAlerts]]), when the settings name an owner chat and the Telegram adapter runs
    * in this process. They call the vendor, so they stop with the other claiming forks.
    */
  private def startOwnerAlerts(gate: ClaimGate, log: String => Unit, passes: WorkerLoop)(using Ox): Unit =
    val target = for
      chat <- settings.ownerChat
      adapter <- parts.adapters.get(Workers.AlertVendor)
    yield (chat, adapter)
    target match
      case None                  => log("owner alerts off: no owner chat or no telegram adapter")
      case Some((chat, adapter)) =>
        val alerts =
          OwnerAlerts(PgOpsHealth(dataSource), adapter, ChatRef(Workers.AlertVendor, chat), clock, log)
        fork:
          passes.repeat("owner alerts")(Workers.whileClaiming(gate, parts.cadence.ownerAlertPeriod)(alerts.checkOnce))
        ()

object Workers:

  /** The vendor whose chat receives the owner alerts. */
  private val AlertVendor = "telegram"

  /** The renderer every outbox dispatcher of the process uses: the finished messages of the prompt loop and the
    * exports, then the catalogue for the loop rows and the safety rows of replies.
    */
  def outboxRenderer(uow: UnitOfWork, codec: CallbackCodec, clock: Clock): OutboxRenderer =
    PromptOutboxRenderer(
      uow,
      CatalogueOutboxRenderer(uow, codec, clock),
      Set(PromptLoop.OutboxKind, ExportRequests.OutboxKind)
    )

  /** One report worker per raster process (ARCHITECTURE RND-07). */
  private val ReportWorkers = 2

  /** Closes `wake` as soon as the scope is cancelled, not only after every fork has ended: the scope interrupts this
    * fork together with the others, and closing the wake ends a blocking wait for a NOTIFY even when the interrupt of
    * the waiting fork was lost (the shutdown hang of 2026-11-14).
    */
  private[app] def closeOnCancel(wake: AutoCloseable)(using Ox): Unit =
    fork:
      try never
      finally wake.close()
    ()

  /** The dirty keys one rollup step takes. */
  private val RollupBatch = 100

  /** A file id that nothing has sent for this long is forgotten; the next send uploads the image again. */
  val FileIdUnusedFor: Duration = Duration.ofDays(30)

  /** How long each worker fork waits between passes that found no work. The reminder loop also wakes on NOTIFY. */
  final case class Cadence(
      reminderPoll: Duration,
      materialiserPeriod: Duration,
      outboxIdlePoll: Duration,
      sessionSweepPeriod: Duration,
      rollupIdlePoll: Duration,
      imagePurgePeriod: Duration,
      // The 24-hour and 7-day limits of the inbound stores hold to within this.
      inboxPurgePeriod: Duration = Duration.ofMinutes(1),
      // An export is ready within 10 minutes (AC-IMX-2); its file is deleted to within this after 15 minutes.
      exportIdlePoll: Duration = Duration.ofSeconds(5),
      // A queued image waits at most this long for a free report worker, well inside its 5-second deadline (VA-FB-01).
      reportIdlePoll: Duration = Duration.ofMillis(250),
      // A dead row or a quarantined update is reported to the owner within this, at most once an hour per condition.
      ownerAlertPeriod: Duration = Duration.ofMinutes(1)
  )

  object Cadence:

    /** The reminder poll and the 15-minute materialiser are DESIGN.md sections 7.4 and 7.2. No document fixes the other
      * two: one second bounds the delay between a committed outbox row and its send, one minute is the granularity of
      * the 30-minute session idle limit. The rollup poll and the image purge are explained at their values.
      */
    val Production: Cadence = Cadence(
      reminderPoll = ReminderLoop.PollInterval,
      materialiserPeriod = Duration.ofMinutes(15),
      outboxIdlePoll = Duration.ofSeconds(1),
      sessionSweepPeriod = Duration.ofMinutes(1),
      // A read refreshes its own days, so the worker only keeps the queue short; the purge keeps the one-hour promise
      // of the image bytes to within a minute.
      rollupIdlePoll = Duration.ofSeconds(5),
      imagePurgePeriod = Duration.ofMinutes(1)
    )

  /** One pass for [[WorkerLoop.repeat]]: runs `pass` (which returns the number of units it worked on) as one claimed
    * unit and waits `idle` after a pass that found nothing. False once claiming has stopped, which ends the loop.
    */
  private def whileClaiming(gate: ClaimGate, idle: Duration)(pass: () => Int): () => Boolean = () =>
    gate.whileClaiming(pass()) match
      case None         => false
      case Some(worked) =>
        if worked == 0 then Thread.sleep(idle.toMillis)
        true
