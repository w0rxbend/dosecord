package dosegram.infra.db

import dosegram.infra.crypto.DataKeys
import dosegram.contracts.*
import dosegram.core.application.Application
import dosegram.core.application.exports.ExportChat
import dosegram.core.application.exports.ExportMessages
import dosegram.core.application.exports.ExportOrder
import dosegram.core.application.exports.ExportWorker
import dosegram.core.application.exports.RecordSummaries
import dosegram.core.application.insights.RollupService
import dosegram.core.chat.*
import dosegram.core.domain.copy.ExportCopy
import dosegram.core.domain.copy.ForbiddenPhrases
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.MedicationStats
import dosegram.core.domain.insights.RollupDomain
import dosegram.core.domain.insights.RollupMetrics
import dosegram.core.ports.ExportStatus
import dosegram.core.ports.IdSource
import dosegram.core.ports.RecordSummaryRenderer
import dosegram.core.ports.SummaryBlock

import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.random.RandomGenerator
import scala.language.implicitConversions

/** `/export` on Testcontainers Postgres 18 (BOT_UX section 20.2, ROADMAP G3.10 and G10.4): the tap in the chat is the
  * confirmation; the worker makes the file and tells the chat; "I understand" records the per-export consent and sends
  * the file; an older "Send the file" button still sends; a button of another account's export is stale; the record
  * summary holds the figures of the statistics and no forbidden phrase.
  */
class ExportChatPgSuite extends PgSuite:

  private val now = Instant.parse("2026-11-12T18:00:00Z")
  private val zone = ZoneId.of("Europe/Kyiv")
  private val ids = IdSource.uuidV7(RandomGenerator.getDefault)
  private val codec =
    CallbackCodec(CallbackKeys(CallbackKey(1, Array.tabulate[Byte](16)(i => (i + 1).toByte)), None))
  private val messages = ExportMessages(codec)

  private final class Rig(val account: UUID, renderer: RecordSummaryRenderer = _ => Right("%PDF".getBytes)):
    val clock = MutableClock(now)
    val uow = PgUnitOfWork(dataSource, clock, DataKeys.development)
    val requests = Application.exportRequests(clock, codec)
    val handler = ExportChat(clock, requests, messages, inner = (_, _, _) => Reply(toast = Some("inner")))
    val summaries = RecordSummaries(RollupService(uow, clock))
    val worker = ExportWorker(uow, clock, ids, summaries, renderer, messages, _ => ())
    private val principal = Principal(IdentityId(UUID.randomUUID()), Some(AccountId(account)), linked = true)
    private val source = MessageHandle("fake", "chat", "m1")
    private var seq = 0

    private def event(body: Inbound): InboundEvent =
      seq += 1
      InboundEvent(
        EventId(UUID.randomUUID()),
        "fake",
        s"export-$account-$seq",
        clock.now(),
        actor = PlatformIdentity("fake", "owner", None),
        chat = ChatRef("fake", "chat"),
        principal = None,
        body = body
      )

    def command(): Reply =
      uow.transaction(handler.handle(event(Inbound.CommandInvoked("export", Map.empty, "/export")), principal, _))

    def tap(action: String, subject: UUID, value: Long): Reply =
      val entry = ActionRegistry.byName(action).get
      val ref = CallbackRef(entry.id, subject, value, slot = false, raw = codec.encode(CallbackMode.Direct, entry, subject, value).wire)
      uow.transaction(handler.handle(event(Inbound.InteractionSubmitted(ref, Some(source))), principal, _))

    def jobs: List[dosegram.core.ports.ExportJob] = uow.transaction(_.exports.recent(account, 10))

    /** The worker takes the queue of every account in the shared database: it runs until the queue is empty. */
    def drain(): Int = Iterator.continually(worker.runOnce()).takeWhile(identity).size

  private def seeded(): ExportFixture = ExportFixture(dataSource, now, zone).seed()

  private def text(reply: Reply): String =
    (reply.replace.toList ++ reply.followUps).flatMap(_.body).map(_.toString).mkString("\n")

  private def labels(reply: Reply): List[String] =
    (reply.replace.toList ++ reply.followUps).flatMap(_.blocks).flatMap:
      case Block.Choices(set) => set.choices.map(_.label)
      case _                  => Nil

  private def outboxPayloads(account: UUID): List[String] =
    withConnection: conn =>
      given Connection = conn
      OutboxPayloads.open(
        sql"""SELECT id, account_id, payload, payload_enc FROM outbox_messages
              WHERE account_id = $account AND kind = 'export' ORDER BY created_at"""
      )

  test("/export offers the full export and the record summary; nothing is made before a tap"):
    val rig = Rig(seeded().account)
    val card = rig.command()
    assert(text(card).contains(ExportCopy.confirm), text(card))
    assertEquals(labels(card), List("Export my data", "Record summary (PDF)"))
    assertEquals(rig.jobs, Nil)

  test("the tap is the confirmation: the worker makes the archive and the chat hears that it is ready"):
    val rig = Rig(seeded().account)
    val preparing = rig.tap("export.start", rig.account, 0L)
    assert(text(preparing).contains(ExportCopy.preparing), text(preparing))
    assertEquals(rig.jobs.map(_.status), List(ExportStatus.Queued))
    assert(rig.drain() >= 1)
    val job = rig.jobs.head
    assertEquals(job.status, ExportStatus.Ready)
    assertEquals(job.expiresAt, Some(now.plus(Duration.ofMinutes(15))))
    val ready = outboxPayloads(rig.account).map(OutboundMessage.fromJson)
    assertEquals(ready.size, 1)
    assert(ready.head.silent, "BUX-EXP-03: one silent message")
    val buttons = ready.head.blocks.collect { case Block.Choices(set) => set.choices }.flatten
    assertEquals(buttons.map(_.label), List("Download in the app", "Send the file to this chat"))
    assertEquals(buttons.head.action, ChoiceAction.OpenApp(AppRoute("reports")))

  test("I understand records the consent and sends the file"):
    val rig = Rig(seeded().account)
    rig.tap("export.start", rig.account, 0L)
    rig.drain()
    val id = rig.jobs.head.id
    val warning = rig.tap("export.send_ask", id, 0L)
    assert(text(warning).contains("stores all your records in Telegram's cloud"), text(warning))
    assertEquals(labels(warning), List("I understand"))
    rig.clock.advance(Duration.ofMinutes(1))
    val sent = rig.tap("export.send_agree", id, 0L)
    assert(text(sent).contains(ExportCopy.sending), text(sent))
    val document = sent.followUps.flatMap(_.attachment)
    assertEquals(document.map(_.kind), List(MediaKind.Document))
    assertEquals(document.map(_.assetKey), List(ExportMessages.assetKey(id)))
    assertEquals(document.map(_.mimeType), List("application/zip"))
    assert(document.head.altText.contains("Contains health records."))
    assertEquals(rig.jobs.head.status, ExportStatus.Downloaded)
    withConnection: conn =>
      given Connection = conn
      val consent = sql"""SELECT subject_ref::text || '|' || (agreed_at = occurred_at)::text
                          FROM consent_events
                          WHERE account_id = ${rig.account} AND purpose = 'export_to_chat'""".query[String]()
      assertEquals(consent, List(s"$id|true"))

  test("an older Send the file button still sends and records the consent"):
    val rig = Rig(seeded().account)
    rig.tap("export.start", rig.account, 0L)
    rig.drain()
    val id = rig.jobs.head.id
    val agreedMinute = rig.clock.now().getEpochSecond / 60
    rig.clock.advance(Duration.ofSeconds(20))
    val sent = rig.tap("export.send", id, agreedMinute)
    assertEquals(sent.followUps.flatMap(_.attachment).map(_.kind), List(MediaKind.Document))
    assertEquals(rig.jobs.head.status, ExportStatus.Downloaded)

  test("after 15 minutes the file is gone and its buttons say so"):
    val rig = Rig(seeded().account)
    rig.tap("export.start", rig.account, 0L)
    rig.drain()
    val id = rig.jobs.head.id
    rig.clock.advance(Duration.ofMinutes(15))
    assert(rig.worker.sweep() >= 1)
    assert(text(rig.tap("export.send_ask", id, 0L)).contains(ExportCopy.gone))
    assertEquals(rig.uow.transaction(_.exports.fileForDelivery(id, rig.clock.now())), None)

  test("a button of another account's export is stale and does nothing"):
    val owner = Rig(seeded().account)
    owner.tap("export.start", owner.account, 0L)
    owner.drain()
    val id = owner.jobs.head.id
    val stranger = Rig(Fixtures(dataSource).account())
    assertEquals(stranger.tap("export.send", id, now.getEpochSecond / 60).toast, Some("This button no longer works. Open /today."))
    assertEquals(stranger.tap("export.start", owner.account, 0L).toast, Some("This button no longer works. Open /today."))
    assertEquals(owner.jobs.head.status, ExportStatus.Ready)

  test("a request from the app is made only after its confirming tap; Not now ends it"):
    val rig = Rig(seeded().account)
    val made = rig.uow.transaction(rig.requests.fromApp(_, rig.account, ExportOrder.FullArchive)).toOption.get
    val dropped = rig.uow.transaction(rig.requests.fromApp(_, rig.account, ExportOrder.FullArchive)).toOption.get
    rig.drain()
    assertEquals(rig.jobs.map(_.status).toSet, Set(ExportStatus.AwaitingConfirmation), "nothing is made before the tap")
    val confirmation = OutboundMessage.fromJson(outboxPayloads(rig.account).head)
    assert(confirmation.body.toString.contains("The app asked for an export"), confirmation.body.toString)
    assert(text(rig.tap("export.confirm", made.id, 0L)).contains(ExportCopy.preparing))
    assert(text(rig.tap("export.cancel", dropped.id, 0L)).contains(ExportCopy.cancelled))
    assertEquals(rig.tap("export.confirm", dropped.id, 0L).toast, Some("This button no longer works. Open /today."))
    rig.drain()
    assertEquals(rig.uow.transaction(_.exports.find(rig.account, made.id)).map(_.status), Some(ExportStatus.Ready))
    assertEquals(rig.uow.transaction(_.exports.find(rig.account, dropped.id)).map(_.status), Some(ExportStatus.Expired))

  test("the fourth request within 24 hours is refused with the time of the next one"):
    val rig = Rig(seeded().account)
    (1 to 3).foreach(_ => rig.tap("export.start", rig.account, 0L))
    val refused = rig.tap("export.start", rig.account, 0L)
    assert(text(refused).contains("You can export 3 times in 24 hours. The next export is possible at 20:00 on 13 Nov."), text(refused))
    assertEquals(rig.jobs.size, 3)

  test("the record summary holds the dose figures of the statistics, names the medication and no forbidden phrase"):
    val fixture = seeded()
    val rig = Rig(fixture.account)
    val period = DateRange.endingOn(LocalDate.ofInstant(now, zone), 30)
    val document = rig.uow.transaction(rig.summaries.document(_, fixture.account, period, zone, now))
    val words = document.cover ++ document.sections.flatMap(section =>
      section.heading :: section.blocks.flatMap:
        case SummaryBlock.Paragraph(text)            => List(text)
        case SummaryBlock.Subheading(text)           => List(text)
        case SummaryBlock.Table(header, rows, _) => header ++ rows.flatten
        case SummaryBlock.Figure(page)           => List(page.altText)
    )
    assertEquals(document.title, "Record summary")
    assertEquals(document.notice, "Recorded entries only. Not medical advice.")
    assert(words.exists(_.contains(fixture.medicationName)), words)
    words.foreach(line => assertEquals(ForbiddenPhrases.violations(line), Nil, line))
    assert(!words.exists(_.contains(fixture.account.toString)), "no account identifier (VA-DOC-01c)")
    val days = rig.uow.transaction(_.tracking.rollups.list(fixture.account, RollupDomain.Medication, period))
      .collect { case (date, RollupMetrics.Medication(day)) => date -> day }
    val total = MedicationStats.total(days.values)
    val taken = total.takenOnTime + total.takenLate
    val resolved = taken + total.skipped + total.missed
    assert(resolved > 0, "the fixture has resolved doses")
    assert(words.exists(_.startsWith(s"Taken: $taken of $resolved resolved doses")), words.filter(_.startsWith("Taken")))
    val food = document.sections.find(_.heading == ExportCopy.sectionFood).getOrElse(fail("no food section"))
    val logged = food.blocks.collect { case SummaryBlock.Table(header, rows, _) if header == ExportCopy.foodHeader =>
      rows.map(row => row(2).toInt).sum
    }
    assertEquals(logged, List(ExportFixture.MealsLogged), "the meals logged of the period, from the statistics' rollup")
    assert(!words.exists(_.contains(fixture.mealWords)), "meal words are not part of the record summary")

  test("a record summary of a domain without its consent shows nothing of it"):
    val rig = Rig(Fixtures(dataSource).account())
    val period = DateRange.endingOn(LocalDate.ofInstant(now, zone), 30)
    val document = rig.uow.transaction(rig.summaries.document(_, rig.account, period, zone, now))
    val bodies = document.sections.dropRight(1).map(_.blocks)
    assert(bodies.forall(_ == List(SummaryBlock.Paragraph(ExportCopy.notShownWithoutConsent))), bodies)

  test("the worker makes a record summary as a PDF named for its day"):
    val rig = Rig(seeded().account)
    rig.tap("export.start", rig.account, 90L)
    rig.drain()
    val job = rig.jobs.head
    assertEquals(job.status, ExportStatus.Ready)
    assertEquals(job.fileName, Some("dosegram-report-20261112.pdf"))
    assertEquals(job.period.map(_.days), Some(90))
  // ---------- version 2 of the record summary (supervisor decision, 2026-11-28) ----------

  private def discreet(account: UUID): Unit =
    PgUnitOfWork(dataSource, () => now, DataKeys.development).transaction: tx =>
      val settings = tx.accounts.settingsOf(account).get
      tx.accounts.saveSettings(account, settings.copy(isDiscreet = true), now)

  private def actions(reply: Reply): List[String] =
    (reply.replace.toList ++ reply.followUps).flatMap(_.blocks).flatMap:
      case Block.Choices(set) =>
        set.choices.flatMap(choice => codec.decode(choice.action match
          case ChoiceAction.Callback(data) => data
          case other                       => fail(s"not a callback: $other")
        ).toOption).map(_.action.name)
      case _ => Nil

  test("the record summary offers 30, 90 and 365 days and a month of the last twelve; a month is made whole"):
    val rig = Rig(seeded().account)
    val choice = rig.tap("export.summary", rig.account, 0L)
    assertEquals(labels(choice), List("Last 30 days", "Last 90 days", "Last 12 months", "Pick a month"))
    assert(choice.replace.isDefined, "the choice replaces the /export card")
    val months = rig.tap("export.summary_month", rig.account, 0L)
    assert(text(months).contains(ExportCopy.monthChoice), text(months))
    assertEquals(labels(months).size, 12)
    assertEquals(labels(months).take(2), List("Nov 2026", "Oct 2026"))
    val made = rig.tap("export.summary_make", rig.account, 202610L)
    assert(text(made).contains(ExportCopy.preparing), text(made))
    val job = rig.jobs.head
    assertEquals(job.period, Some(DateRange.between(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31"))))
    assertEquals(job.withNames, false)
    rig.clock.advance(Duration.ofMinutes(1))
    val current = rig.tap("export.summary_make", rig.account, 202611L)
    assert(text(current).contains(ExportCopy.preparing), text(current))
    assertEquals(rig.jobs.head.period, Some(DateRange.between(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-12"))),
      "the current month ends today")
    assertEquals(rig.tap("export.summary_make", rig.account, 202510L).toast, Some(dosegram.core.domain.copy.ReminderCopy.staleControlToast),
      "a month the picker does not offer")
    assertEquals(rig.jobs.size, 2)

  test("from /stats the period choice comes as a new message under the statistics"):
    val rig = Rig(seeded().account)
    val choice = rig.tap("export.summary", rig.account, 1L)
    assertEquals(choice.replace, None)
    assertEquals(labels(choice), List("Last 30 days", "Last 90 days", "Last 12 months", "Pick a month"))

  test("with discreet reminders on, a period asks about the names, and the answer is kept, sealed, with the job"):
    val rig = Rig(seeded().account)
    assertEquals(actions(rig.tap("export.summary", rig.account, 0L)).take(3).distinct, List("export.summary_make"))
    discreet(rig.account)
    val choice = rig.tap("export.summary", rig.account, 0L)
    assertEquals(actions(choice).take(3).distinct, List("export.summary_names"))
    assertEquals(actions(rig.tap("export.summary_month", rig.account, 0L)).distinct, List("export.summary_names"))
    val question = rig.tap("export.summary_names", rig.account, 30L)
    assert(text(question).contains(ExportCopy.namesChoice), text(question))
    assertEquals(labels(question), List("Leave names out", "Include names"))
    assertEquals(rig.tap("export.summary_names", rig.account, 31L).toast,
      Some(dosegram.core.domain.copy.ReminderCopy.staleControlToast), "not a period")
    rig.tap("export.summary_make", rig.account, 30L + (1L << 32))
    assertEquals(rig.jobs.map(_.withNames), List(true))
    rig.clock.advance(Duration.ofMinutes(1))
    rig.tap("export.summary_make", rig.account, 30L)
    assertEquals(rig.jobs.map(_.withNames), List(false, true))
    assertEquals(withConnection { conn =>
      given Connection = conn
      sql"SELECT count(*) FROM export_jobs WHERE account_id = ${rig.account} AND params IS NOT NULL".queryOne[Long]()
    }, Some(0L), "the choice is sealed with the period")

  test("in discreet mode the record summary numbers the medications and leaves their instructions out, unless named"):
    val instructions = "Canary-with-breakfast"
    val fixture = ExportFixture(dataSource, now, zone, instructions = Some(instructions)).seed()
    val rig = Rig(fixture.account)
    val period = DateRange.endingOn(LocalDate.ofInstant(now, zone), 30)
    def words(withNames: Boolean): List[String] =
      val document = rig.uow.transaction(rig.summaries.document(_, fixture.account, period, zone, now, withNames))
      document.cover ++ document.sections.flatMap(section =>
        section.heading :: section.blocks.flatMap:
          case SummaryBlock.Paragraph(text)        => List(text)
          case SummaryBlock.Subheading(text)       => List(text)
          case SummaryBlock.Table(header, rows, _) => header ++ rows.flatten
          case SummaryBlock.Figure(page)           => List(page.altText)
      )
    val plain = words(withNames = false)
    assert(plain.exists(_.contains(fixture.medicationName)) && plain.exists(_.contains(instructions)),
      "without discreet reminders the names are shown")
    discreet(fixture.account)
    val numbered = words(withNames = false)
    assert(!numbered.exists(_.contains(fixture.medicationName)), numbered)
    assert(!numbered.exists(_.contains(instructions)), numbered)
    assert(numbered.contains("Item 1"), numbered)
    assert(numbered.contains("Item 1 10 mg"), numbered)
    assert(numbered.contains(ExportCopy.namesLeftOut), "the cover says why")
    assert(!numbered.contains("Instructions"), "the instructions column is left out")
    val named = words(withNames = true)
    assert(named.exists(_.contains(fixture.medicationName)) && named.exists(_.contains(instructions)), named)
    assert(!named.contains(ExportCopy.namesLeftOut))

  // ---------- The drawing outside the transaction (ARCHITECTURE section 9.7, verification of 2026-11-29) ----------

  /** What another session sees while the renderer draws: the transactions left open on the database, and whether the
    * queued job's row can be locked at once.
    */
  private def whileDrawing(): (Int, Boolean) =
    withConnection: conn =>
      val st = conn.createStatement()
      try
        val open = st.executeQuery(
          """SELECT count(*) FROM pg_stat_activity
            |WHERE datname = current_database() AND pid <> pg_backend_pid() AND state LIKE 'idle in transaction%'""".stripMargin
        )
        open.next()
        val transactions = open.getInt(1)
        val free =
          try
            st.executeQuery("SELECT id FROM export_jobs WHERE status = 'queued' FOR UPDATE NOWAIT").next()
          catch case e: java.sql.SQLException if e.getSQLState == "55P03" => false
        (transactions, free)
      finally st.close()

  test("the worker draws the record summary outside every transaction: its job's row is free while it draws"):
    val seen = java.util.concurrent.atomic.AtomicReference(Option.empty[(Int, Boolean)])
    val rig = Rig(seeded().account, _ => { seen.set(Some(whileDrawing())); Right("%PDF".getBytes) })
    rig.tap("export.start", rig.account, 30L)
    rig.drain()
    assertEquals(seen.get(), Some((0, true)), "(open transactions, the job's row free) while drawing")
    assertEquals(rig.jobs.head.status, ExportStatus.Ready)
    assertEquals(outboxPayloads(rig.account).size, 1, "the chat hears once that the file is ready")

  test("a job that is no longer queued when its drawing ends is neither stored nor announced"):
    val rig = Rig(
      seeded().account,
      _ =>
        // A lock timeout: a worker that drew inside its transaction would hold the row, and wait for this forever.
        withConnection: conn =>
          conn.createStatement().execute("SET lock_timeout = '2s'")
          conn.createStatement().executeUpdate("UPDATE export_jobs SET status = 'failed' WHERE status = 'queued'")
        Right("%PDF".getBytes)
    )
    rig.tap("export.start", rig.account, 30L)
    rig.drain()
    assertEquals(rig.jobs.head.status, ExportStatus.Failed)
    assertEquals(rig.jobs.head.fileName, None)
    assertEquals(outboxPayloads(rig.account), Nil)
end ExportChatPgSuite
