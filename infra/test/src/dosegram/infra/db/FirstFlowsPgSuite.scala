package dosegram.infra.db

import dosegram.infra.crypto.DataKeys
import dosegram.contracts.*
import dosegram.core.application.CommandRegistry
import dosegram.core.application.FirstFlows
import dosegram.core.chat.*
import dosegram.core.domain.Region
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.ports.AuditLog
import dosegram.core.ports.Clock
import dosegram.core.ports.InboundEventRepository
import dosegram.core.ports.NewInboundEvent
import dosegram.core.ports.StoredInboundEvent
import dosegram.core.ports.Tx
import dosegram.core.ports.UnitOfWork

import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import scala.language.implicitConversions

/** M0.12d acceptance on Testcontainers Postgres 18 (the core in-memory half is `FirstFlowsSuite`): the `/start` create
  * flow writes `users` (display_name NULL, never the vendor nickname), links `platform_identities` and inserts the
  * `delivery_channels` row in one transaction with `dosegram.identity.account_created.v1`; `/mood` is not a command and
  * records nothing; an invalid zone and a second create write nothing.
  */
class FirstFlowsPgSuite extends PgSuite:

  private val t0 = Instant.parse("2026-09-21T00:00:00Z")
  private val codec =
    CallbackCodec(CallbackKeys(CallbackKey(1, Array.tabulate[Byte](16)(i => (i + 1).toByte)), None))
  // The vendor supplies a display name fixture; users.display_name must never copy it (K8).
  private val actor = PlatformIdentity("fake", "user-1", Some("VendorNick123"))

  override def beforeEach(context: BeforeEach): Unit =
    withConnection { conn =>
      val st = conn.createStatement()
      try
        st.execute(
          "TRUNCATE inbound_events, domain_events, auth_audit_log, audit_log, rendered_messages, outbox_messages, " +
            "conversation_sessions, form_runs, callback_slots, delivery_channels, " +
            "platform_identities, users CASCADE"
        )
      finally st.close()
    }

  private final class FixedClock(at: Instant) extends Clock:
    override def now(): Instant = at

  private final class MovableClock extends Clock:
    var at: Instant = t0
    override def now(): Instant = at

  private final class SyncAdapter(val inner: FakeAdapter) extends ChatAdapter:
    private def around[A](f: => A): A = inner.synchronized(f)
    override def vendor: String = inner.vendor
    override def capabilities: CapabilityProfile = inner.capabilities
    override def start(sink: InboundSink, resumeFrom: Option[String]): Unit = around(inner.start(sink, resumeFrom))
    override def stop(): Unit = around(inner.stop())
    override def send(chat: ChatRef, rendered: RenderedMessage, sendKey: String): MessageHandle = around(
      inner.send(chat, rendered, sendKey)
    )
    override def edit(handle: MessageHandle, rendered: RenderedMessage): MessageHandle = around(
      inner.edit(handle, rendered)
    )
    override def delete(handle: MessageHandle): Unit = around(inner.delete(handle))
    override def registerCommands(specs: List[CommandSpec]): Unit = around(inner.registerCommands(specs))
    override def resolveChat(identity: PlatformIdentity): ChatRef = around(inner.resolveChat(identity))
    override def renderText(text: RichText): List[String] = around(inner.renderText(text))

  /** A fixture-only FIFO fence, as in core's `MedicationWizardRig`: its private event is reported as already seen
    * with no stored reply, so the mediator reaches its replay lookup only after every earlier delivery of the chat has
    * finished. It inserts no row and calls no handler.
    */
  private final class DeliveryBarrier(inner: UnitOfWork):
    private val pending = ConcurrentHashMap[String, CountDownLatch]()

    val uow: UnitOfWork = new UnitOfWork:
      override def transaction[A](f: Tx => A): A = inner.transaction: tx =>
        val inbound = tx.inboundEvents
        val fenced = new Tx:
          export tx.{inboundEvents as _, *}
          // `export` skips the members `Tx` already defines; the audit log is one of them.
          override def auditLog: AuditLog = tx.auditLog
          override val inboundEvents: InboundEventRepository = new InboundEventRepository:
            export inbound.complete
            override def insert(event: NewInboundEvent): Boolean =
              !pending.containsKey(event.vendorEventId) && inbound.insert(event)
            override def find(vendor: String, vendorEventId: String): Option[StoredInboundEvent] =
              Option(pending.get(vendorEventId)) match
                case Some(done) =>
                  done.countDown()
                  None
                case None => inbound.find(vendor, vendorEventId)
        f(fenced)

    def drain(mediator: ChatMediator, previous: InboundEvent): Unit =
      val id = s"fixture-fence:${UUID.randomUUID()}"
      val done = CountDownLatch(1)
      pending.put(id, done)
      try
        val fence = previous.copy(eventId = EventId(UUID.randomUUID()), vendorEventId = id, interaction = None)
        mediator.push(fence.copy(body = Inbound.ConversationStarted(None)))
        if !done.await(15, TimeUnit.SECONDS) then throw TimeoutException("event delivery did not reach its FIFO fence")
      finally pending.remove(id)

  private final class Rig(clock: Clock = FixedClock(t0))(using ox.Ox):
    val uow = PgUnitOfWork(dataSource, clock, DataKeys.development)
    val adapter = SyncAdapter(FakeAdapter(CapabilityProfiles.Console))
    val adapters: Map[String, ChatAdapter] = Map("fake" -> adapter)
    // One event can send several messages (the consent receipt, then the welcome): a reply is complete only when the
    // mediator's FIFO for the chat has reached the fence behind it, not when the first message arrives.
    private val barrier = DeliveryBarrier(uow)
    val mediator = ChatMediator(
      barrier.uow,
      adapters,
      codec,
      FirstFlows.handler(uow, adapters, codec, clock, Set(Region.Eu, Region.Ua)),
      clock,
      commands = CommandRegistry.byName
    )
    val sweeper = SessionSweeper(uow, adapters, codec, clock)
    private var seq = 0

    /** Feeds one console-grammar line through the mediator and returns the newly printed chunks. */
    def line(input: String): List[String] =
      seq += 1
      val body =
        if input.length > 1 && input.startsWith("/") then
          Inbound.CommandInvoked(input.drop(1).takeWhile(c => !c.isWhitespace), Map.empty, input)
        else Inbound.MessageReceived(input, None, truncated = false)
      val event = InboundEvent(
        EventId(UUID.randomUUID()),
        "fake",
        s"fake:msg:pg:$seq",
        t0,
        actor = actor,
        chat = ChatRef("fake", "dm:user-1"),
        body = body
      )
      val before = sends.size
      mediator.push(event)
      barrier.drain(mediator, event)
      assert(sends.size > before, s"'$input' produced a reply")
      sends.drop(before).flatMap(_.message.chunks)

    def sends: List[VendorOp.Send] =
      adapter.inner.synchronized(adapter.inner.ops.collect { case s: VendorOp.Send => s })

  private def countSql(query: String): Long = withConnection { conn =>
    val st = conn.createStatement()
    try
      val rs = st.executeQuery(query)
      rs.next()
      rs.getLong(1)
    finally st.close()
  }

  private final case class UserRow(id: UUID, handle: Option[String], displayName: Option[String], timezone: String)
  private given RowMapper[UserRow] = rs =>
    UserRow(rs.uuid("id"), rs.optString("handle"), rs.optString("display_name"), rs.getString("timezone"))

  // Acceptance 1: /start -> timezone pick -> confirm -> one account, one domain event.
  // Acceptance 3: an invalid zone re-shows the picker and writes no row.
  // Acceptance 5: users.display_name is NULL and never the vendor nickname.
  // Acceptance 6: one account_created.v1 and one checkin_recorded.v1 with account_id = principal.
  test("create flow, the refused /mood, domain events"):
    ox.supervised:
      val rig = Rig()

      val age = rig.line("/start")
      assert(age.exists(_.contains(IdentityCopy.ageQuestion)), s"the age question is the first card: $age")
      rig.line("1") // I am 18 or older
      val notice = rig.line("2") // Ukraine
      assert(notice.exists(_.contains("health data")), s"the notice follows the region: $notice")
      rig.line("1") // Medication
      rig.line("1") // I agree
      assertEquals(countSql("SELECT count(*) FROM users"), 0L, "no account before the confirming tap")
      val discreet = rig.line("1") // Confirm
      assert(discreet.exists(_.contains(IdentityCopy.discreetQuestion)), s"the discreet choice: $discreet")
      assertEquals(countSql("SELECT count(*) FROM users"), 0L, "no account before the time zone")
      assertEquals(countSql("SELECT count(*) FROM consent_events"), 0L, "no ledger row before the account")
      val picker = rig.line("2") // Hide names
      assert(picker.exists(_.contains("Pick your timezone:")), s"picker shown: $picker")
      assert(picker.exists(_.contains("Europe/Kyiv")), "the picker lists zones grouped by current offset")

      val customPrompt = rig.line("22") // Other — type your timezone
      assert(customPrompt.exists(_.contains(IdentityCopy.timezoneCustomPrompt)), s"text step: $customPrompt")

      // Acceptance 3: an invalid zone re-shows the picker and writes no row.
      val repicker = rig.line("Mars/Olympus_Mons")
      assert(repicker.exists(_.contains(IdentityCopy.invalidZone)), s"the note is shown: $repicker")
      assert(repicker.exists(_.contains("Pick your timezone:")), "the picker is re-shown")
      assertEquals(countSql("SELECT count(*) FROM users"), 0L, "no row for an invalid zone")
      assertEquals(countSql("SELECT count(*) FROM domain_events"), 0L, "no event for an invalid zone")

      val confirm = rig.line("13") // UTC+03:00 — Europe/Kyiv
      assert(confirm.exists(_.contains("It is 03:00 in Europe/Kyiv now. Correct?")), s"confirm echo: $confirm")

      val welcome = rig.line("1") // Yes
      assert(welcome.exists(_.contains(IdentityCopy.accountCreated)), s"welcome: $welcome")
      assert(welcome.exists(w => w.contains("Consent recorded on") && w.contains("medication records")), s"receipt: $welcome")

      // PRODUCT_SPEC R-IDC-8, BOT_UX step C2: the account comes with its consent, and the ledger row has the purpose
      // the user chose, both taps and the locale of the statement.
      withConnection { conn =>
        given Connection = conn
        val ledger = sql"""SELECT concat_ws('|', purpose, action, locale, region, (agreed_at <= occurred_at)::text,
                             (notice_hash IS NOT NULL)::text)
                           FROM consent_events ORDER BY purpose""".query[String]()
        // ROADMAP G2.8: the attestation is a ledger event of its own (no first tap), and every event records the
        // region the person declared (PRODUCT_SPEC R-IDC-8).
        assertEquals(ledger, List("attestation|attested|en|ua|true", "medication|granted|en|ua|true|true"))
        assertEquals(
          sql"SELECT concat_ws('|', region, discreet_default::text, locale) FROM users".query[String](),
          List("ua|true|en"),
          "the region and the discreet choice are the account's settings"
        )
        // Audited by codes only: the attestation with the region code, the settings with their field names.
        assertEquals(
          sql"""SELECT concat_ws('|', event_type, action, coalesce(reason_code, '-'), array_to_string(changed_fields, ','))
                FROM audit_log ORDER BY event_type""".query[String](),
          List(
            "age.attested|attest|ua|",
            "consent.granted|grant|medication|",
            "key.dek.created|create|-|",
            "record.updated|update|-|locale,discreet,region"
          )
        )
        assertEquals(sql"SELECT purpose FROM consent_state WHERE granted".query[String](), List("medication"))
      }

      // The create transaction: users + platform_identities link + delivery_channels.
      val users = withConnection { conn =>
        given Connection = conn
        sql"SELECT id, handle, display_name, timezone FROM users".query[UserRow]()
      }
      assertEquals(users.size, 1, "one users row")
      val user = users.head
      assertEquals(user.timezone, "Europe/Kyiv")
      assertEquals(user.displayName, None, "display_name stays NULL")
      assertEquals(user.handle, None, "the generated handle is asked lazily (M4.1)")
      assert(!user.displayName.contains("VendorNick123"), "never the vendor nickname (K8)")
      withConnection { conn =>
        given Connection = conn
        val linked =
          sql"""SELECT count(*) FROM platform_identities
                WHERE user_id = ${user.id} AND vendor = 'fake' AND vendor_user_id = 'user-1'
                  AND linked_at IS NOT NULL""".queryOne[Long]().get
        assertEquals(linked, 1L, "the platform identity is linked")
        val channels =
          sql"""SELECT count(*) FROM delivery_channels
                WHERE account_id = ${user.id} AND role = 'primary' AND state = 'healthy'"""
            .queryOne[Long]().get
        assertEquals(channels, 1L, "the delivery channel row exists")
      }
      // The loops send to the channel's chat: the direct chat the account was created in.
      assertEquals(
        rig.uow.transaction(_.channels.activePrimaryChannels(user.id)).map(_.chatId),
        List(Some("dm:user-1")),
        "the primary channel resolves to the user's direct chat"
      )

      // BOT_UX BUX-CMD-08: /mood is not a command before the mood slice ships; it records nothing.
      val moodReply = rig.line("/mood 8")
      assert(moodReply.exists(_.contains(dosegram.core.domain.copy.HelpCopy.unknownCommand)), s"got: $moodReply")

      // Acceptance 6: domain events with account_id = the created account (the mediator re-resolves after the create).
      withConnection { conn =>
        given Connection = conn
        val events = sql"SELECT type, source, account_id FROM domain_events"
          .query[(String, String, UUID)]()
        // occurred_at is the fixed clock for all rows, so compare as a multiset.
        assertEquals(
          events.map((t, s, _) => (t, s)).groupBy(identity).view.mapValues(_.size).toMap,
          Map((Event.AccountCreatedType, "dosegram.identity") -> 1)
        )
        events.foreach((_, _, account) => assertEquals(account, user.id, "account_id = principal"))
        // The stored reply of the confirming event carries the created account id too (C2).
        val confirmAccount =
          sql"SELECT account_id FROM inbound_events WHERE vendor_event_id = 'fake:msg:pg:11'".queryOne[UUID]()
        assertEquals(confirmAccount, Some(user.id), "the confirm event's stored reply carries the new account")
      }

  private given RowMapper[(String, String, UUID)] = rs =>
    (rs.getString("type"), rs.getString("source"), rs.uuid("account_id"))

  // ROADMAP G2.8 (AC-IDC-15, BUX-ONB-04): "I am under 18" and a region the region list does not enable end the flow
  // and leave no account, no ledger or audit row and no set-up session.
  test("under 18, or a region that is not enabled, ends onboarding and stores nothing"):
    ox.supervised:
      val rig = Rig()
      def nothingStored(): Unit =
        List("users", "consent_events", "consent_state", "audit_log", "conversation_sessions").foreach: table =>
          assertEquals(countSql(s"SELECT count(*) FROM $table"), 0L, s"no row in $table")
      rig.line("/start")
      val minor = rig.line("2") // I am under 18
      assert(minor.exists(_.contains(IdentityCopy.under18)), s"the end of the flow: $minor")
      nothingStored()
      rig.line("/start")
      rig.line("1") // I am 18 or older
      val closed = rig.line("3") // Other: not in the region list
      assert(closed.exists(_.contains(IdentityCopy.regionClosed)), s"the end of the flow: $closed")
      nothingStored()

  // Acceptance 4: a second create from an already-linked identity replies with the catalogue error and writes no row.
  test("a second create is refused with the catalogue error and writes nothing"):
    ox.supervised:
      val rig = Rig()
      rig.line("/start")
      (1 to 6).foreach(_ => rig.line("1")) // 18 or older, EU or EEA, Medication, I agree, Confirm, Show names
      rig.line("13")
      rig.line("1")
      assertEquals(countSql("SELECT count(*) FROM users"), 1L)

      val refused = rig.line("/start")
      assert(refused.exists(_.contains(IdentityCopy.alreadyLinked)), s"catalogue error: $refused")
      assertEquals(countSql("SELECT count(*) FROM users"), 1L, "no second account")
      assertEquals(countSql("SELECT count(*) FROM conversation_sessions"), 0L, "no session row written")
      assertEquals(
        countSql(s"SELECT count(*) FROM domain_events WHERE type = '${Event.AccountCreatedType}'"),
        1L,
        "still one account_created event"
      )

  // BOT_UX step W: a setup session outlives the 30-minute wizard idle and is deleted 24 hours after the last step.
  test("an abandoned setup stays past the wizard idle and is deleted 24 hours later (AC-IDC-1)"):
    ox.supervised:
      val clock = MovableClock()
      val rig = Rig(clock)
      rig.line("/start")
      assertEquals(countSql("SELECT count(*) FROM users"), 0L, "starting stores no account")
      assertEquals(countSql("SELECT count(*) FROM conversation_sessions"), 1L)

      val pastWizard = WizardEngine.IdleAfter.plus(WizardEngine.GracePeriod).plusMinutes(1)
      clock.at = t0.plus(pastWizard)
      assertEquals(rig.sweeper.sweepOnce(), SessionSweeper.Report(0, 0, 0), "the 30-minute grace does not apply")
      assertEquals(countSql("SELECT count(*) FROM conversation_sessions"), 1L, "the setup is still there an hour later")

      clock.at = t0.plus(Duration.ofHours(24)).minusSeconds(1)
      assertEquals(rig.sweeper.sweepOnce().aborted, 0)
      assertEquals(countSql("SELECT count(*) FROM conversation_sessions"), 1L)
      assert(
        countSql(
          "SELECT count(*) FROM callback_slots WHERE expires_at > TIMESTAMP WITH TIME ZONE '2026-09-21 23:59:58Z'"
        ) > 0L,
        "the age buttons still work the next evening"
      )

      clock.at = t0.plus(Duration.ofHours(24)).plusSeconds(1)
      val gone = rig.sweeper.sweepOnce()
      assertEquals(gone.aborted, 1)
      assertEquals(countSql("SELECT count(*) FROM conversation_sessions"), 0L, "gone 24 hours after the last step")
      assertEquals(countSql("SELECT count(*) FROM callback_slots"), 0L)
      assertEquals(countSql("SELECT count(*) FROM users"), 0L)

  // Acceptance 7: /help lists every registered command including itself, rendered from the CommandSpec registry.
  test("/help lists every registered command including itself"):
    ox.supervised:
      val rig = Rig()
      rig.line("/start")
      (1 to 6).foreach(_ => rig.line("1")) // 18 or older, EU or EEA, Medication, I agree, Confirm, Show names
      rig.line("13")
      rig.line("1")
      val help = rig.line("/help")
      CommandRegistry.all.foreach: spec =>
        assert(help.exists(_.contains(s"/${spec.name}")), s"/help lists /${spec.name}")
      assert(help.exists(_.contains("/help")), "/help lists itself")
end FirstFlowsPgSuite
