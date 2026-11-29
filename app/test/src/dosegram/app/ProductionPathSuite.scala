package dosegram.app

import dosegram.adapter.telegram.FakeTelegramTransport
import dosegram.core.domain.Region
import dosegram.contracts.CapabilityProfile
import dosegram.contracts.DigestItem
import dosegram.contracts.Inline
import dosegram.contracts.LoopDispatch
import dosegram.contracts.Node
import dosegram.contracts.OutboundMessage
import dosegram.core.application.exports.ExportRequests
import dosegram.core.chat.ActionRegistry
import dosegram.core.chat.CallbackCodec
import dosegram.core.chat.CallbackKey
import dosegram.core.chat.CallbackKeys
import dosegram.core.chat.CallbackMode
import dosegram.core.chat.CapabilityProfiles
import dosegram.core.domain.copy.ConsentCopy
import dosegram.core.domain.copy.ExportCopy
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Labels
import dosegram.core.domain.copy.PrivacyCopy
import dosegram.core.domain.copy.PromptCopy
import dosegram.core.domain.copy.ReminderCopy
import dosegram.core.domain.copy.SettingsCopy
import dosegram.core.domain.copy.WaterCopy
import dosegram.core.domain.copy.WizardCopy
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.IdSource
import dosegram.core.ports.NewOutboxMessage
import dosegram.core.ports.OutboxOp
import dosegram.core.scheduling.PromptLoop
import dosegram.infra.Adapter
import dosegram.infra.Environment
import dosegram.infra.LogFormat
import dosegram.infra.LogLevel
import dosegram.infra.Role
import dosegram.infra.Settings
import dosegram.infra.TelegramSettings
import dosegram.infra.TelegramUpdates
import dosegram.infra.crypto.DataKeys
import dosegram.infra.db.CanaryScan
import dosegram.infra.db.PgInboundInbox
import dosegram.infra.db.PgSuite
import dosegram.infra.db.PgUnitOfWork
import dosegram.infra.db.SchemaUpgrade
import dosegram.infra.db.WalScan
import ox.supervised

import java.time.Duration
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.DurationInt

/** The production path end to end (the live defect of 2026-11-14: fake-wire tests seeded `platform_identities` by hand
  * while production never wrote `dm_channel_id`, so no scheduled message reached the user). Nothing here is seeded:
  * the account, its identity and its delivery channel come from `/start` on the fake wire, the schedule from the
  * add-medication form, the water plan from the offer after the water consent. Then the clock moves and the test reads
  * what reached the user's chat.
  */
class ProductionPathSuite extends PgSuite:

  override val munitTimeout = scala.concurrent.duration.Duration(240, "s")

  // A Monday, two hours before the first dose of the day.
  protected val start = Instant.parse("2026-09-21T07:00:00Z")
  private val owner = 7001L
  // Telegram sends the person's first name with every message; nothing may keep it in a readable form.
  private val OwnerName = "CanaryOwnerName"

  private val fast = Workers.Cadence(
    reminderPoll = Duration.ofMillis(100),
    materialiserPeriod = Duration.ofMinutes(15),
    outboxIdlePoll = Duration.ofMillis(50),
    sessionSweepPeriod = Duration.ofMillis(100),
    rollupIdlePoll = Duration.ofMillis(100),
    imagePurgePeriod = Duration.ofMillis(100),
    ownerAlertPeriod = Duration.ofMillis(100),
    exportIdlePoll = Duration.ofMillis(100)
  )

  override def beforeEach(context: BeforeEach): Unit =
    withConnection { conn =>
      val st = conn.createStatement()
      try
        // The append-only triggers guard the ledgers against the application; the suite owns this database.
        st.execute("SET session_replication_role = replica")
        val rs = st.executeQuery(
          "SELECT string_agg(quote_ident(tablename), ', ') FROM pg_tables " +
            "WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'"
        )
        rs.next()
        val tables = rs.getString(1)
        st.execute(s"TRUNCATE $tables CASCADE")
        st.execute("SET session_replication_role = DEFAULT")
      finally st.close()
    }

  private def databaseUrl: String =
    val separator = if pg.jdbcUrl.contains("?") then "&" else "?"
    s"${pg.jdbcUrl}${separator}user=${pg.username}&password=${pg.password}"

  private val telegram =
    TelegramSettings("555000111:fake-wire-token", FakeTelegramTransport.Bot.id, TelegramUpdates.Poll, Set(owner))

  private def settings: Settings =
    Settings(
      enabledAdapters = List(Adapter.Telegram),
      databaseUrl = databaseUrl,
      callbackKeys = Settings.parseCallbackKeys("0:MDEyMzQ1Njc4OWFiY2RlZg").fold(error => fail(error), identity),
      role = Role.All,
      instanceId = "production-path",
      logLevel = LogLevel.Info,
      logFormat = LogFormat.Plain,
      consoleUserId = None,
      telegram = Some(telegram),
      publicBaseUrl = None,
      healthPort = freePort(),
      environment = Environment.Development,
      onboardingRegions = Region.values.toSet
    )

  private val updateIds = java.util.concurrent.atomic.AtomicLong(500)

  /** The owner's chat on the fake wire: what the owner types and taps, and what the bot wrote back. */
  protected final class Chat(val clock: SteppedClock, val wire: FakeTelegramTransport, val healthPort: Int):
    // A relaunch in the same test keeps counting: the inbox drops an update id it has seen.
    private var updateSeq = updateIds.getAndAdd(1000)
    private val messageMethods = Set("sendMessage", "editMessageText")

    def messages: List[FakeTelegramTransport.RecordedCall] = wire.calls.filter(call => messageMethods(call.method))

    def body(call: FakeTelegramTransport.RecordedCall): String = call.text("text").getOrElse("")

    def buttons(call: FakeTelegramTransport.RecordedCall): List[(String, String)] =
      call.request.params.obj
        .get("reply_markup")
        .toList
        .flatMap(_("inline_keyboard").arr.toList)
        .flatMap(_.arr.toList)
        .flatMap(button => button.obj.get("callback_data").map(data => (button("text").str, data.str)))

    /** Types `text`, then waits until a message from the bot shows `expected`. */
    def say(text: String, expected: String): Unit = step(expected)(() => send(text))

    /** Types `text` and returns at once. */
    def send(text: String): Unit =
      wire.enqueueUpdates(
        ujson.Obj(
          "update_id" -> updateSeq.toDouble,
          "message" -> ujson.Obj(
            "message_id" -> (updateSeq + 9000).toDouble,
            "from" -> ujson.Obj("id" -> owner.toDouble, "is_bot" -> false, "first_name" -> OwnerName),
            "chat" -> ujson.Obj("id" -> owner.toDouble, "type" -> "private"),
            "date" -> clock.now().getEpochSecond.toDouble,
            "text" -> text
          )
        )
      )

    /** Taps the newest button whose label `matches`, then waits until a message from the bot shows `expected`. */
    def tap(matches: String => Boolean, expected: String): Unit =
      val press = pressNewest(matches)
      step(expected)(press)

    /** Taps the newest button whose label `matches` and returns at once: for an answer that is only a toast. */
    def tapOnly(matches: String => Boolean): Unit =
      clock.advance(Duration.ofSeconds(5))
      updateSeq += 1
      pressNewest(matches)()

    /** The id of a new update the owner sends. */
    def nextUpdate(): Long =
      clock.advance(Duration.ofSeconds(5))
      updateSeq += 1
      updateSeq

    /** The inbox key of the last update the owner sent. */
    def lastUpdate: String = s"telegram:update:$updateSeq"

    /** The toasts the bot answered taps with, in order. */
    def toasts: List[String] = wire.calls.filter(_.method == "answerCallbackQuery").flatMap(_.text("text"))

    private def pressNewest(matches: String => Boolean): () => Unit =
      val (card, data) = messages.reverseIterator
        .flatMap(call => buttons(call).collectFirst { case (label, data) if matches(label) => (call, data) })
        .nextOption()
        .getOrElse(fail(s"no such button; messages: ${messages.map(body)}"))
      val messageId = card.sentMessageId.orElse(card.number("message_id")).getOrElse(fail("the card names no message"))
      () =>
        wire.enqueueUpdates(
          ujson.Obj(
            "update_id" -> updateSeq.toDouble,
            "callback_query" -> ujson.Obj(
              "id" -> s"query-$updateSeq",
              "from" -> ujson.Obj("id" -> owner.toDouble, "is_bot" -> false),
              "message" -> ujson.Obj(
                "message_id" -> messageId.toDouble,
                "chat" -> ujson.Obj("id" -> owner.toDouble, "type" -> "private"),
                "date" -> clock.now().getEpochSecond.toDouble,
                "text" -> "x"
              ),
              "data" -> data
            )
          )
        )

    def tapLabel(label: String, expected: String): Unit = tap(_ == label, expected)

    // The adapter allows one message call per chat and second: each step moves the stepped clock past that.
    private def step(expected: String)(send: () => Unit): Unit =
      clock.advance(Duration.ofSeconds(5))
      updateSeq += 1
      val before = messages.size
      send()
      eventually(s"a message showing '$expected'; got ${messages.drop(before).map(call => (body(call), buttons(call).map(_._1)))}"):
        messages.drop(before).exists(call => body(call).contains(expected) || buttons(call).exists(_._1 == expected))

  private def eventually(clue: => String)(condition: => Boolean): Unit =
    val deadline = System.nanoTime() + 60.seconds.toNanos
    while !condition && System.nanoTime() < deadline do Thread.sleep(25)
    assert(condition, s"not within 60 s: $clue")

  /** The timeline of every callback answer of the suite, by query id: a failed wait for a toast prints it. */
  protected val ackTrace: RecordingAckTrace = RecordingAckTrace()

  /** The launched process on the fake wire. `drawing` is the rasteriser and font pack of a process that draws its
    * images and record summaries (`RESVG_PATH`, `RENDER_FONTS_DIR`); `log` receives what the process logs.
    */
  protected def launched[A](
      clock: SteppedClock,
      drawing: Option[(dosegram.render.Rasteriser, String)] = None,
      log: String => Unit = _ => ()
  )(test: Chat => A): A =
    val wire = FakeTelegramTransport(clock)
    supervised:
      val config = settings.copy(render = drawing.map((_, fonts) => dosegram.infra.RenderSettings("resvg", fonts)))
      // As Launch.Parts.production: the adapters send the export files from the same store as the images.
      val images = drawing.fold(StatusImages.textOnly): (rasteriser, _) =>
        val stores = StatusImages.Stores.inMemory
        val files = ExportAssetStore(PgUnitOfWork(dataSource, clock, DataKeys(config.kek, clock)), clock, stores.assets)
        StatusImages.over(rasteriser, stores.copy(assets = files), log)
      val adapter = TelegramAssembly.adapter(config, telegram, wire, clock)(
        images,
        Some(PgInboundInbox(dataSource, DataKeys.development)),
        ackTrace
      )
      Launch.start(config, dataSource, Launch.Parts(clock, Map("telegram" -> adapter), fast, images), log)
      test(Chat(clock, wire, config.healthPort))

  protected def strings(query: String): List[String] = withConnection { conn =>
    val st = conn.createStatement()
    try
      val rs = st.executeQuery(query) // a query of this suite, never input
      Iterator.continually(rs).takeWhile(_.next()).map(_.getString(1)).toList
    finally st.close()
  }

  // ---------- The owner's set-up, through the chat only ----------

  /** `/start`, the age and the region, the medication consent in two stages, names shown, and the timezone: the
    * account exists only after this.
    */
  protected def onboard(chat: Chat): Unit =
    val medication = ConsentPurpose.Medication
    chat.say("/start", IdentityCopy.ageQuestion)
    chat.tapLabel(IdentityCopy.Adult, IdentityCopy.regionQuestion)
    chat.tapLabel(IdentityCopy.regionLabel(Region.Ua), ConsentCopy.notice.head)
    chat.tapLabel(ConsentCopy.onboardingLabel(medication), ConsentCopy.statement(medication))
    chat.tapLabel(ConsentCopy.Agree, ConsentCopy.confirmation(medication))
    chat.tapLabel(ConsentCopy.Confirm, IdentityCopy.discreetQuestion)
    chat.tapLabel(IdentityCopy.ShowNames, IdentityCopy.timezonePrompt)
    chat.tap(_.endsWith("— UTC"), "UTC")
    chat.tapLabel(Labels.Yes, ConsentCopy.receipt(medication, "21 Sep 2026"))
    eventually("the account exists")(strings("SELECT 1 FROM users").size == 1)

  /** `/meds`, Add medication, a name, a dose, 09:00 every day. */
  protected def addDailyMedication(chat: Chat): Unit =
    chat.say("/meds", "Add medication")
    chat.tapLabel("Add medication", WizardCopy.fieldName)
    chat.say("Vitamin D", WizardCopy.fieldDose)
    chat.say("1000 IU", WizardCopy.timesPrompt)
    chat.say("09:00", WizardCopy.instructionsPrompt)
    chat.tapLabel(WizardCopy.noInstructions, WizardCopy.daysPrompt)
    chat.tapLabel(WizardCopy.everyDay, Labels.Create)
    chat.tapLabel(Labels.Create, "")
    eventually("the schedule exists")(strings("SELECT status FROM medication_schedules") == List("active"))

  /** A typed amount, the water consent in two stages, the goal, then the hourly plan from the offer. */
  private def turnOnHourlyWater(chat: Chat): Unit =
    chat.say("250 ml", ConsentCopy.statement(ConsentPurpose.Hydration))
    chat.tapLabel(ConsentCopy.Agree, ConsentCopy.confirmation(ConsentPurpose.Hydration))
    chat.tapLabel(ConsentCopy.Confirm, WaterCopy.goalAsk)
    chat.tapLabel(WaterCopy.goalChoice(2000), PromptCopy.offerWater)
    val hourly = PromptCopy.presetName("water.hourly")
    chat.tapLabel(hourly, PromptCopy.TurnOn)
    chat.tapLabel(PromptCopy.TurnOn, PromptCopy.applied(hourly))

  /** The account, its delivery channel and the chat id that channel sends to, as production wrote them. */
  private def productionAccount(): (UUID, String) =
    val accountId = UUID.fromString(strings("SELECT id::text FROM users").head)
    val chats = strings(
      "SELECT pi.dm_channel_id FROM delivery_channels dc JOIN platform_identities pi ON pi.id = dc.platform_identity_id"
    )
    (accountId, chats.mkString(","))

  /** The kinds whose rows the reminder loop ties to an occurrence and its epoch. */
  private val OccurrenceKinds = Set("reminder", "missed_notice", "reminder_finalize")

  // ---------- Acceptance ----------

  test("an account made by /start gets its 09:00 reminder and its water nudge in the owner's chat"):
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      addDailyMedication(chat)
      turnOnHourlyWater(chat)
      assertEquals(productionAccount()._2, owner.toString, "onboarding recorded the owner's chat on the identity")

      val before = chat.messages.size
      // Time passes as in production: quickly up to 09:01, then slowly, so the per-chat send budget refills.
      eventually(s"the reminder and a water prompt are sent: ${strings("SELECT kind || ':' || status FROM outbox_messages")}"):
        val step = if clock.now().isBefore(Instant.parse("2026-09-21T09:01:00Z")) then 30L else 1L
        clock.advance(Duration.ofSeconds(step))
        val kinds = strings("SELECT kind FROM outbox_messages WHERE status = 'sent'")
        kinds.contains("reminder") && kinds.contains(PromptLoop.OutboxKind)

      val sentAfter = chat.messages.drop(before).filter(_.method == "sendMessage")
      val reminder = sentAfter.find(call => chat.body(call).contains("Vitamin D")).getOrElse(fail("no reminder card"))
      assertEquals(reminder.number("chat_id"), Some(owner), "the reminder reached the owner's chat")
      assert(chat.buttons(reminder).map(_._1).contains("Taken"), chat.buttons(reminder).toString)
      val prompts = strings(
        s"SELECT platform_message_id FROM outbox_messages WHERE kind = '${PromptLoop.OutboxKind}' AND status = 'sent'"
      )
      assert(prompts.nonEmpty && prompts.forall(_.startsWith(s"$owner:")), s"water prompts went to $prompts")
      assertEquals(
        strings("SELECT status FROM outbox_messages WHERE status IN ('dead', 'failed_retry', 'failed_permanent')"),
        Nil,
        "nothing failed on the way"
      )

  test("every outbox kind renders into the owner's chat for an account made by /start"):
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      addDailyMedication(chat)
    val (accountId, _) = productionAccount()
    val uow = PgUnitOfWork(dataSource, clock, DataKeys(settings.kek, clock))
    val codec = CallbackCodec(settings.callbackKeys)
    val renderer = Workers.outboxRenderer(uow, codec, clock)
    val occurrence = UUID.fromString(
      strings("SELECT id::text FROM dose_occurrences ORDER BY scheduled_for LIMIT 1").headOption
        .getOrElse(fail("adding the medication materialised no occurrence"))
    )
    val epoch = strings(s"SELECT epoch::text FROM dose_occurrences WHERE id = '$occurrence'").head.toInt
    val message = OutboundMessage(
      body = List(Node.Paragraph(List(Inline.Text("rendered for the test")))),
      dedupeKey = "production-path",
      correlationId = "production-path"
    )
    val ownerHandle = s"$owner:1"
    val payloads: List[(String, OutboxOp, String, Option[String])] = List(
      ("reminder", OutboxOp.Send, LoopDispatch.toJson(LoopDispatch.Reminder(occurrence, None, "initial", 0, false)), None),
      ("missed_notice", OutboxOp.Send, LoopDispatch.toJson(LoopDispatch.MissedNotice(occurrence, None, false)), None),
      (
        "digest",
        OutboxOp.Send,
        LoopDispatch.toJson(LoopDispatch.Digest(accountId, 0L, List(DigestItem(occurrence, epoch)))),
        None
      ),
      (
        "reminder_finalize",
        OutboxOp.Finalize,
        LoopDispatch.toJson(LoopDispatch.FinalizeControls(occurrence, "resolved")),
        Some(ownerHandle)
      ),
      ("interaction_reply", OutboxOp.Send, OutboundMessage.toJson(message), None),
      (PromptLoop.OutboxKind, OutboxOp.Send, OutboundMessage.toJson(message), None)
    )
    uow.transaction: tx =>
      // The channel lookup of every loop producer.
      val channel = tx.channels.activePrimaryChannels(accountId).headOption.getOrElse(fail("no primary channel"))
      payloads.foreach: (kind, op, payload, target) =>
        tx.outbox.enqueue(
          NewOutboxMessage(
            id = UUID.randomUUID(),
            sendKey = s"production-path:$kind",
            op = op,
            kind = kind,
            vendor = channel.vendor,
            accountId = Some(accountId),
            occurrenceId = Option.when(OccurrenceKinds(kind))(occurrence),
            channelId = Some(channel.channelId),
            epoch = Option.when(OccurrenceKinds(kind))(epoch),
            payload = payload,
            target = target,
            importance = "reminder",
            nextAttemptAt = clock.now()
          )
        )
      // The export producer enqueues through its own production call.
      ExportRequests.enqueue(tx, IdSource.uuidV7(java.security.SecureRandom()), accountId, message, "production-path:export", clock.now())
    val capabilities: CapabilityProfile = CapabilityProfiles.Telegram
    val rows = uow.transaction(_.outbox.claim(clock.now(), Seq("telegram"), 50, Duration.ofSeconds(60)))
    assertEquals(
      rows.map(_.kind).toSet,
      Set("reminder", "missed_notice", "digest", "reminder_finalize", "interaction_reply", "prompt", ExportRequests.OutboxKind)
    )
    rows.foreach: row =>
      val (target, rendered) =
        try renderer.render(row, capabilities)
        catch case error: Exception => fail(s"${row.kind} does not render: ${error.getClass.getSimpleName} ${error.getMessage}")
      assertEquals(target.chatId, owner.toString, s"${row.kind} goes to the owner's chat")
      assert(rendered.chunks.exists(_.nonEmpty), s"${row.kind} renders text")

  /** Moves the clock in 30-second steps until `condition` holds, as in production between taps. */
  private def advanceUntil(clock: SteppedClock, clue: => String)(condition: => Boolean): Unit =
    eventually(clue):
      clock.advance(Duration.ofSeconds(30))
      condition

  test("an 'I took it' tap on the digest sent after an outage is answered and its update is processed"):
    // The live defect of 2026-11-14: the database had been copied with its rows and not its sequences, the process was
    // down over the 09:00 dose and its miss deadline, the restart sent the catch-up digest, and the owner's tap on its
    // button failed on the primary key of domain_events three times and was quarantined by the inbox.
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      addDailyMedication(chat)
    // The copy of 2026-11-13: the events kept their numbers, every number up to the last one was taken, and the
    // sequence was left at its start.
    withConnection(
      _.createStatement().execute(
        """INSERT INTO domain_events (seq, id, type, source, occurred_at, data)
           SELECT n, gen_random_uuid(), 'copied.v1', 'test', now(), '{}'
           FROM generate_series(1, (SELECT max(seq) FROM domain_events)) AS n
           WHERE n NOT IN (SELECT seq FROM domain_events);
           SELECT setval('domain_events_seq_seq', 1, false)"""
      )
    )
    clock.advance(Duration.ofHours(5))
    // The start of the process, as Main runs it before anything serves.
    SchemaUpgrade.run(dataSource, DataKeys(settings.kek, clock), _ => ())
    launched(clock): chat =>
      advanceUntil(clock, s"the digest is sent: ${strings("SELECT kind || ':' || status FROM outbox_messages")}"):
        strings("SELECT status FROM outbox_messages WHERE kind = 'digest'") == List("sent")
      assertEquals(strings("SELECT status::text FROM dose_occurrences ORDER BY scheduled_for LIMIT 1"), List("unknown"))
      chat.tapOnly(_ == Labels.ITookIt)
      val tapStatus = s"SELECT status FROM inbound_inbox WHERE vendor_event_id = '${chat.lastUpdate}'"
      eventually(s"the tap is settled: ${strings(tapStatus)}"):
        strings(tapStatus).exists(_ != "pending")
      assertEquals(strings(tapStatus), List("processed"), "the tap is processed, not quarantined")
      assertEquals(
        strings("SELECT status::text FROM dose_occurrences ORDER BY scheduled_for LIMIT 1"),
        List("taken"),
        s"toasts ${chat.toasts}; messages ${chat.messages.takeRight(2).map(chat.body)}"
      )

  /** Sends a tap with `data` on a message the bot never sent, then waits until the inbox settled it. */
  private def tapRaw(chat: Chat, data: String): String =
    enqueueRawTap(chat, data)
    val status = s"SELECT status FROM inbound_inbox WHERE vendor_event_id = '${chat.lastUpdate}'"
    eventually(s"the tap is settled: ${strings(status)}")(strings(status).exists(_ != "pending"))
    strings(status).head

  private def enqueueRawTap(chat: Chat, data: String): Unit =
    val update = chat.nextUpdate()
    ackTrace.mark(s"query-raw-${chat.lastUpdate}", "enqueued by the test")
    chat.wire.enqueueUpdates(
      ujson.Obj(
        "update_id" -> update.toDouble,
        "callback_query" -> ujson.Obj(
          "id" -> s"query-raw-${chat.lastUpdate}",
          "from" -> ujson.Obj("id" -> owner.toDouble, "is_bot" -> false),
          "message" -> ujson.Obj(
            "message_id" -> 424242.0,
            "chat" -> ujson.Obj("id" -> owner.toDouble, "type" -> "private"),
            "date" -> chat.clock.now().getEpochSecond.toDouble,
            "text" -> "x"
          ),
          "data" -> data
        )
      )
    )

  test("a stale, foreign or malformed button is answered with a toast, and its update is processed"):
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      addDailyMedication(chat)
      val signed = CallbackCodec(settings.callbackKeys)
      val retired = CallbackCodec(CallbackKeys(CallbackKey(5, "retired-key-0123456789".getBytes), None))
      val taken = ActionRegistry.byName("dose.taken").getOrElse(fail("no dose.taken"))
      val occurrence = UUID.fromString(strings("SELECT id::text FROM dose_occurrences ORDER BY scheduled_for").head)
      val taps = List(
        "a key id the bot does not hold" -> retired.encode(CallbackMode.Direct, taken, occurrence, 0).wire,
        "a malformed token" -> "dc:not-a-token",
        "data that is not a token of ours" -> "foreign:42",
        "a subject that no longer exists" -> signed.encode(CallbackMode.Direct, taken, UUID.randomUUID(), 0).wire
      )
      taps.foreach: (clue, data) =>
        val before = chat.toasts.size
        assertEquals(tapRaw(chat, data), "processed", clue)
        val query = s"query-raw-${chat.lastUpdate}"
        eventually(s"$clue is answered with a toast; toasts ${chat.toasts}; ${ackTrace.of(query)}")(chat.toasts.size > before)
        assertEquals(chat.toasts.last, ReminderCopy.staleControlToast, clue)
      assertEquals(strings("SELECT status::text FROM dose_occurrences ORDER BY scheduled_for LIMIT 1"), List("pending"))
      assertEquals(strings("SELECT status FROM inbound_inbox WHERE status = 'quarantined'"), Nil)

  // The verification of 2026-11-29, second round: on a CPU-starved host the 1.5 s watchdog answered a tap with no words
  // before its handler's stale-button toast came. A held-up handler is made here by a lock on the identities, which
  // every chat update reads before its handler runs (supervisor decision, 2026-11-29, BOT_UX BUX-CB-07).
  test("a tap whose processing is held up past 1.5 seconds is still answered with its handler's toast"):
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      val taken = ActionRegistry.byName("dose.taken").getOrElse(fail("no dose.taken"))
      val stale = CallbackCodec(settings.callbackKeys).encode(CallbackMode.Direct, taken, UUID.randomUUID(), 0).wire
      withConnection: conn =>
        conn.setAutoCommit(false)
        try
          val st = conn.createStatement()
          try st.execute("LOCK TABLE platform_identities IN ACCESS EXCLUSIVE MODE")
          finally st.close()
          enqueueRawTap(chat, stale)
          val query = s"query-raw-${chat.lastUpdate}"
          eventually(s"the processing of $query started; ${ackTrace.of(query)}")(ackTrace.has(query, "receipt"))
          // Twice the old watchdog: wall time the handler cannot use.
          Thread.sleep(3000)
        finally conn.commit()
      val query = s"query-raw-${chat.lastUpdate}"
      // The answers of this query only: the toast of the last onboarding tap can still arrive after its message.
      def answers = chat.wire.calls("answerCallbackQuery").filter(_.text("callback_query_id").contains(query))
      eventually(s"the held-up tap is answered; ${ackTrace.of(query)}")(answers.nonEmpty)
      assertEquals(answers.map(_.text("text")), List(Some(ReminderCopy.staleControlToast)), ackTrace.of(query))

  // The rehearsal of 2026-11-28: "7 days" on an unchanged card and "Snooze 10m" on a closed dose stopped the progress
  // indicator with nothing to read. Every tap of every registered action is answered with words, whatever its state.
  test("every registered action, tapped stale or in a state it does not change, is answered with a toast"):
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      addDailyMedication(chat)
      val codec = CallbackCodec(settings.callbackKeys)
      val account = UUID.fromString(strings("SELECT id::text FROM users").head)
      /** The tap's settlement and the words of its answer, if it was answered. */
      def answerTo(data: String): (String, Option[String]) =
        val status = tapRaw(chat, data)
        val query = s"query-raw-${chat.lastUpdate}"
        def answer = chat.wire.calls("answerCallbackQuery").find(_.text("callback_query_id").contains(query))
        eventually(s"the tap $query is answered")(answer.isDefined)
        (status, answer.flatMap(_.text("text")).filterNot(_.isBlank))
      val failures = ActionRegistry.entries.flatMap: action =>
        val mode = if action.requiresSession then CallbackMode.Slot else CallbackMode.Direct
        val stale = codec.encode(mode, action, UUID.randomUUID(), 0).wire
        val own = codec.encode(mode, action, account, 0).wire
        // The second tap on the account's own button finds the state the first one left: it changes nothing.
        List("stale" -> stale, "first" -> own, "unchanged" -> own).flatMap: (state, data) =>
          answerTo(data) match
            case ("processed", Some(_)) => None
            case (status, words) => Some(s"${action.id} ${action.name} ($state): $status, ${words.getOrElse("no words")}")
      assertEquals(failures, Nil, "taps not processed or answered with no words")

  test("after an account deletion through the inbox no row names the owner's chat, the goodbye's included"):
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      addDailyMedication(chat)
      chat.say("/privacy", PrivacyCopy.DeleteData)
      chat.tapLabel(PrivacyCopy.DeleteData, PrivacyCopy.DeleteMyAccount)
      chat.tapLabel(PrivacyCopy.DeleteMyAccount, PrivacyCopy.Continue)
      chat.tapLabel(PrivacyCopy.Continue, "Last step")
      chat.tapLabel(PrivacyCopy.DeleteMyAccount, "Goodbye")
      val deleting = s"SELECT 1 FROM inbound_inbox WHERE vendor_event_id = '${chat.lastUpdate}'"
      eventually("the deleting update is settled")(strings(deleting).isEmpty)
      eventually(s"the goodbye is sent: ${strings("SELECT status FROM outbox_messages WHERE account_id IS NULL")}"):
        clock.advance(Duration.ofSeconds(31))
        strings("SELECT status FROM outbox_messages WHERE account_id IS NULL AND status <> 'sent'").isEmpty
      val chatId = owner.toString
      val naming = List(
        s"SELECT 'inbound_inbox' FROM inbound_inbox WHERE chat_key = '$chatId'",
        s"SELECT 'inbound_events' FROM inbound_events WHERE chat_key = '$chatId'",
        s"SELECT 'outbox chat_key' FROM outbox_messages WHERE chat_key = '$chatId'",
        s"SELECT 'outbox handle' FROM outbox_messages WHERE platform_message_id LIKE '$chatId:%'",
        s"SELECT 'outbox target' FROM outbox_messages WHERE target::text LIKE '%$chatId:%'",
        s"SELECT 'rendered_messages' FROM rendered_messages WHERE chat_id = '$chatId'",
        s"SELECT 'platform_identities' FROM platform_identities WHERE vendor_user_id = '$chatId'"
      )
      assertEquals(naming.flatMap(strings), Nil, "rows that name the chat")

  test("after the production paths no column, no pg_dump and no WAL holds a medication name, words or the person's name"):
    // ROADMAP G2.4b: the chat drives every store that carries content in transit, then the whole database is read, and
    // so is every WAL record the paths wrote.
    val walStart = withConnection(WalScan.flushed)
    val medicationName = "CanaryPillName"
    val instructions = "canary-instructions-words"
    val draftName = "CanaryDraftName"
    val secondName = "CanarySecondPill"
    val mealWords = "canary-meal-words"
    val clock = SteppedClock(start)
    launched(clock): chat =>
      onboard(chat)
      chat.say("/meds", "Add medication")
      chat.tapLabel("Add medication", WizardCopy.fieldName)
      chat.say(medicationName, WizardCopy.fieldDose)
      chat.say("2 tablets", WizardCopy.timesPrompt)
      chat.say("09:00", WizardCopy.instructionsPrompt)
      chat.say(instructions, WizardCopy.daysPrompt)
      chat.tapLabel(WizardCopy.everyDay, Labels.Create)
      chat.tapLabel(Labels.Create, "")
      eventually("the schedule exists")(strings("SELECT status FROM medication_schedules") == List("active"))
      // A second medication: with two rows the `/meds` toggles name each medication ("Pause · <name>"), and those
      // labels are kept with the message so a typed label still resolves (verification of 2026-11-28).
      chat.say("/meds", "Add medication")
      chat.tapLabel("Add medication", WizardCopy.fieldName)
      chat.say(secondName, WizardCopy.fieldDose)
      chat.say("1 tablet", WizardCopy.timesPrompt)
      chat.say("21:00", WizardCopy.instructionsPrompt)
      chat.tapLabel(WizardCopy.noInstructions, WizardCopy.daysPrompt)
      chat.tapLabel(WizardCopy.everyDay, Labels.Create)
      chat.tapLabel(Labels.Create, "")
      eventually("both schedules exist")(strings("SELECT status FROM medication_schedules").size == 2)
      chat.say(s"lunch: $mealWords", ConsentCopy.statement(ConsentPurpose.Nutrition))
      chat.tapLabel(ConsentCopy.Agree, ConsentCopy.confirmation(ConsentPurpose.Nutrition))
      chat.tapLabel(ConsentCopy.Confirm, "")
      eventually("the meal is recorded")(strings("SELECT id::text FROM meals").size == 1)
      // A second wizard is left open with a typed name: its draft stays in the session.
      chat.say("/meds", "Add medication")
      chat.tapLabel("Add medication", WizardCopy.fieldName)
      chat.say(draftName, WizardCopy.fieldDose)
      eventually("every update is settled")(strings("SELECT 1 FROM inbound_inbox WHERE status = 'pending'").isEmpty)
    assert(strings("SELECT id::text FROM conversation_sessions").nonEmpty, "the abandoned draft is kept")
    val canaries = List(medicationName, secondName, instructions, draftName, mealWords, OwnerName)
    assertEquals(withConnection(CanaryScan.columns(_, canaries)), Nil, "a column holds a canary")
    val dump = pg.container.execInContainer("pg_dump", "-U", pg.username, "-d", pg.databaseName, "--no-owner")
    assertEquals(dump.getExitCode, 0, dump.getStderr)
    canaries.foreach(canary => assert(!dump.getStdout.contains(canary), s"the dump holds '$canary'"))
    assertEquals(withConnection(conn => WalScan.between(conn, walStart, WalScan.flushed(conn), canaries)), Nil,
      "the WAL holds a canary")
    assert(strings("SELECT id::text FROM rendered_messages WHERE choice_map_enc IS NOT NULL").nonEmpty,
      "the /meds toggles are kept, sealed")

  // ---------- The record summary, version 2 (VISUALS DOC-01; supervisor decision, 2026-11-28) ----------

  /** The pinned resvg of this machine; absent only where the pixel tests may skip. */
  private def resvgOfThisMachine(): java.nio.file.Path =
    val binary = sys.env
      .get("DOSEGRAM_RESVG")
      .map(java.nio.file.Path.of(_))
      .orElse(sys.env.getOrElse("PATH", "").split(':').iterator.filter(_.nonEmpty).map(java.nio.file.Path.of(_, "resvg"))
        .find(java.nio.file.Files.isExecutable(_)))
    if sys.env.get("DOSEGRAM_REQUIRE_RESVG").contains("true") then assert(binary.isDefined, "no resvg on the PATH")
    else assume(binary.isDefined, "no resvg on the PATH")
    binary.get

  /** Every line logged while `run` runs: the process's own log and every library line through the root logger. */
  private def logged[A](run: (String => Unit) => A): (A, List[String]) =
    val lines = java.util.concurrent.ConcurrentLinkedQueue[String]()
    val writer = new scribe.writer.Writer:
      override def write(record: scribe.LogRecord, output: scribe.output.LogOutput,
          outputFormat: scribe.output.format.OutputFormat): Unit = lines.add(output.plainText)
    val previous = scribe.Logger.root
    scribe.Logger.root.clearHandlers().withMinimumLevel(scribe.Level.Trace)
      .withHandler(dosegram.infra.Telemetry.handler(LogFormat.Plain, writer, scribe.Level.Trace)).replace()
    try
      val result = run(line => lines.add(line))
      (result, scala.jdk.CollectionConverters.IterableHasAsScala(lines).asScala.toList)
    finally previous.replace()

  test("a record summary from /stats in discreet mode: a tagged PDF of the cards, sent as a document, no name logged"):
    // Two medications typed in the chat, discreet reminders turned on in /settings, then "Record summary (PDF)" on
    // /stats: the period, the names question, the export queue, the worker that draws the cards with the pinned
    // resvg, the ready message, the warning and the file in the chat. Nothing is seeded.
    val medicationName = "CanaryPdfPill"
    val instructions = "canary-pdf-instructions"
    val fonts = sys.env("DOSEGRAM_FONTS_DIR")
    val rasteriser = dosegram.render.resvg.ResvgRasteriser(
      dosegram.render.resvg.ResvgConfig
        .standard(resvgOfThisMachine(), java.nio.file.Path.of(fonts), java.nio.file.Files.createTempDirectory("resvg-empty"))
        .copy(timeoutMillis = 60000)
    )
    val clock = SteppedClock(start)
    val (pdf, lines) = logged: log =>
      launched(clock, drawing = Some(rasteriser -> fonts), log = log): chat =>
        onboard(chat)
        chat.say("/meds", "Add medication")
        chat.tapLabel("Add medication", WizardCopy.fieldName)
        chat.say(medicationName, WizardCopy.fieldDose)
        chat.say("2 tablets", WizardCopy.timesPrompt)
        chat.say("09:00", WizardCopy.instructionsPrompt)
        chat.say(instructions, WizardCopy.daysPrompt)
        chat.tapLabel(WizardCopy.everyDay, Labels.Create)
        chat.tapLabel(Labels.Create, "")
        eventually("the schedule exists")(strings("SELECT status FROM medication_schedules") == List("active"))
        turnOnHourlyWater(chat)
        chat.say("/settings", SettingsCopy.DiscreetButton(false))
        chat.tapLabel(SettingsCopy.DiscreetButton(false), SettingsCopy.DiscreetButton(true))
        chat.say("/stats", ExportCopy.RecordSummaryPdf)
        chat.tapLabel(ExportCopy.RecordSummaryPdf, ExportCopy.summaryChoice)
        chat.tapLabel(ExportCopy.Last30Days, ExportCopy.namesChoice)
        chat.tapLabel(ExportCopy.LeaveNamesOut, ExportCopy.preparing)
        eventually(s"the summary is made: ${strings("SELECT status FROM export_jobs")}"):
          clock.advance(Duration.ofSeconds(1))
          strings("SELECT status FROM export_jobs") == List("ready")
        eventually("the ready message is sent"):
          clock.advance(Duration.ofSeconds(1))
          chat.messages.exists(call => chat.body(call).contains(ExportCopy.summaryReady))
        chat.tapLabel(ExportCopy.SendHere, ExportCopy.IUnderstand)
        chat.tapLabel(ExportCopy.IUnderstand, ExportCopy.SendFile)
        chat.tapLabel(ExportCopy.SendFile, ExportCopy.sending)
        eventually("the file is sent as a document"):
          clock.advance(Duration.ofSeconds(1))
          chat.wire.calls("sendDocument").nonEmpty
        val document = chat.wire.calls("sendDocument").head
        val file = document.request.files.headOption.getOrElse(fail("the document carries its file"))
        assertEquals(file.fileName, "record-summary.pdf")
        assertEquals(file.mimeType, "application/pdf")
        assert(document.text("caption").exists(_.startsWith("Your record summary for 23 Aug 2026 to 21 Sep 2026.")),
          document.text("caption").toString)
        // The file lives 15 minutes, then the deleting job empties it, as every export file.
        clock.advance(Duration.ofMinutes(16))
        eventually("the file is purged")(strings("SELECT id::text FROM export_jobs WHERE content_enc IS NOT NULL").isEmpty)
        file.bytes
    sys.env.get("DOSEGRAM_PDF_PREVIEW").foreach(file => java.nio.file.Files.write(java.nio.file.Path.of(file), pdf))
    assert(pdf.length <= PdfRecordSummaryRenderer.MaxBytes, s"${pdf.length} bytes")
    val loaded = org.apache.pdfbox.Loader.loadPDF(pdf)
    try
      assertEquals(loaded.getNumberOfPages, 7, "the cover, a page per chart, the medication pages")
      // The text layer with its line breaks as spaces, as a sentence reads across a wrapped line.
      val text = org.apache.pdfbox.text.PDFTextStripper().getText(loaded).replaceAll("\\s+", " ")
      List(ExportCopy.summaryTitle, "23 Aug 2026 to 21 Sep 2026", ExportCopy.namesLeftOut, ExportCopy.chartWeek,
        ExportCopy.chartMedications, "Item 1", "Page 7 of 7").foreach(expected =>
        assert(text.contains(expected), s"'$expected' in the PDF:\n$text")
      )
      List(medicationName, "Vitamin", instructions, OwnerName).foreach(canary =>
        assert(!text.contains(canary), s"'$canary' in the PDF")
      )
      val catalog = loaded.getDocumentCatalog
      assert(catalog.getMarkInfo.isMarked, "a tagged PDF")
      assertEquals(catalog.getLanguage, "en")
      val images = scala.jdk.CollectionConverters.IterableHasAsScala(loaded.getPages).asScala.toList.flatMap: page =>
        val resources = page.getResources
        scala.jdk.CollectionConverters.IterableHasAsScala(resources.getXObjectNames).asScala.toList.map(resources.getXObject)
      assert(images.size >= 2, s"the week at a glance and the medication strip are drawn: ${images.size}")
    finally loaded.close()
    val canaries = List(medicationName, instructions, OwnerName)
    assert(lines.nonEmpty, "the process logged")
    canaries.foreach(canary => assertEquals(lines.filter(_.contains(canary)), Nil, s"a log line holds '$canary'"))

  // ---------- Operations on the launched process ----------

  private def get(port: Int, path: String): (Int, String) =
    val conn = java.net.URI(s"http://127.0.0.1:$port$path").toURL.openConnection().asInstanceOf[java.net.HttpURLConnection]
    try
      val status = conn.getResponseCode
      val stream = if status < 400 then conn.getInputStream else conn.getErrorStream
      (status, String(stream.readAllBytes()))
    finally conn.disconnect()

  test("/readyz of the launched process is ready with an empty outbox and exposes /metrics"):
    launched(SteppedClock(start)): chat =>
      assertEquals(
        get(chat.healthPort, "/readyz"),
        (200, """{"status":"ready","database":"up","outbox_pending":0,"outbox_oldest_pending_seconds":0}""")
      )
      assertEquals(get(chat.healthPort, "/metrics")._1, 200)

  test("a dead outbox row and a quarantined update each reach the allowlisted owner's chat as one alert"):
    val clock = SteppedClock(start)
    launched(clock): chat =>
      clock.advance(Duration.ofMinutes(1))
      withConnection { conn =>
        val st = conn.prepareStatement(
          "INSERT INTO outbox_messages (id, send_key, op, kind, vendor, importance, payload, status, next_attempt_at, " +
            "attempted_at) VALUES (gen_random_uuid(), 'dead-1', 'send', 'reminder', 'telegram', 'reminder', '{}', " +
            "'dead', ?, ?); " +
            "INSERT INTO inbound_inbox (vendor, vendor_event_id, chat_key, sequence, status, attempts, received_at, " +
            "finished_at) VALUES ('telegram', 'q-1', '7001', 1, 'quarantined', 5, ?, ?)"
        )
        try
          val at = java.sql.Timestamp.from(clock.now())
          (1 to 4).foreach(st.setTimestamp(_, at))
          st.execute()
        finally st.close()
      }
      val dead = dosegram.core.domain.copy.OpsCopy.outboxDead(1)
      val quarantined = dosegram.core.domain.copy.OpsCopy.inboxQuarantined(1)
      eventually("both alerts are sent"):
        clock.advance(Duration.ofSeconds(2))
        Set(dead, quarantined).subsetOf(chat.messages.map(chat.body).toSet)
      val alerts = chat.messages.filter(call => Set(dead, quarantined)(chat.body(call)))
      assertEquals(alerts.map(_.number("chat_id")), List(Some(owner), Some(owner)))
      Thread.sleep(500)
      assertEquals(chat.messages.count(call => Set(dead, quarantined)(chat.body(call))), 2, "one alert per condition")
end ProductionPathSuite
