package dosegram.infra.db

import java.time.Duration
import dosegram.core.chat.SessionSweeper
import dosegram.core.domain.copy.OnboardingCopy
import dosegram.core.domain.Region
import dosegram.infra.crypto.DataKeys
import dosegram.contracts.*
import dosegram.core.application.CommandRegistry
import dosegram.core.application.FirstFlows
import dosegram.core.chat.*
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.ports.Clock
import dosegram.core.ports.InboundEventRepository
import dosegram.core.ports.NewInboundEvent
import dosegram.core.ports.StoredInboundEvent
import dosegram.core.ports.Tx
import dosegram.core.ports.UnitOfWork

import java.sql.Connection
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
          "TRUNCATE inbound_events, domain_events, auth_audit_log, rendered_messages, outbox_messages, " +
            "conversation_sessions, form_runs, callback_slots, delivery_channels, " +
            "platform_identities, users CASCADE"
        )
      finally st.close()
    }

  private final class FixedClock(at: Instant) extends Clock:
    override def now(): Instant = at

  /** The rig's clock: one second per line, so the messages of a long transcript keep their order by `sent_at` (the fake
    * adapter's message ids do not sort past `m9`).
    */
  private final class LineClock(start: Instant) extends Clock:
    @volatile var at: Instant = start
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

  /** A fixture-only FIFO fence, as in core's `MedicationWizardRig`: its private event is reported as already seen with
    * no stored reply, so the mediator reaches its replay lookup only after every earlier delivery of the chat has
    * finished. It inserts no row and calls no handler.
    */
  private final class DeliveryBarrier(inner: UnitOfWork):
    private val pending = ConcurrentHashMap[String, CountDownLatch]()

    val uow: UnitOfWork = new UnitOfWork:
      override def transaction[A](f: Tx => A): A = inner.transaction: tx =>
        val inbound = tx.inboundEvents
        val fenced = new Tx:
          export tx.{inboundEvents as _, *}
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

  private final class Rig(regions: Set[Region] = Region.all)(using ox.Ox):
    val clock = LineClock(t0)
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
      FirstFlows.handler(uow, adapters, codec, clock, regions),
      clock,
      commands = CommandRegistry.byName
    )
    private var seq = 0

    /** Feeds one console-grammar line through the mediator and returns the newly printed chunks. */
    def line(input: String): List[String] =
      seq += 1
      clock.at = t0.plusSeconds(seq)
      val body =
        if input.length > 1 && input.startsWith("/") then
          Inbound.CommandInvoked(input.drop(1).takeWhile(c => !c.isWhitespace), Map.empty, input)
        else Inbound.MessageReceived(input, None, truncated = false)
      val event = InboundEvent(
        EventId(UUID.randomUUID()),
        "fake",
        s"fake:msg:pg:$seq",
        clock.at,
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
      assert(age.exists(_.contains("Are you 18 or older?")), s"the attestation is the first card: $age")
      rig.line("1") // I am 18 or older
      val notice = rig.line("2") // Ukraine
      assert(notice.exists(_.contains("health data")), s"the notice follows the region: $notice")
      rig.line("1") // Medication
      rig.line("1") // I agree
      assertEquals(countSql("SELECT count(*) FROM users"), 0L, "no account before the confirming tap")
      val discreet = rig.line("1") // Confirm
      assert(
        discreet.exists(_.contains(OnboardingCopy.discreet)),
        s"the discreet choice follows the consent: $discreet"
      )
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
      assert(
        welcome.exists(w => w.contains("Consent recorded on") && w.contains("medication records")),
        s"receipt: $welcome"
      )

      // PRODUCT_SPEC R-IDC-8, BOT_UX step C2: the account comes with its consent, and the ledger row has the purpose
      // the user chose, both taps and the locale of the statement.
      withConnection { conn =>
        given Connection = conn
        val ledger = sql"""SELECT purpose || '|' || action || '|' || coalesce(locale, '-') || '|' ||
                                  coalesce((agreed_at <= occurred_at)::text, '-') || '|' || region
                           FROM consent_events ORDER BY purpose""".query[String]()
        // ROADMAP G2.8: the attestation is an event of the same ledger, and each row carries the declared region.
        assertEquals(ledger, List("attestation|attested|-|-|ua", "medication|granted|en|true|ua"))
        assertEquals(sql"SELECT purpose FROM consent_state WHERE granted".query[String](), List("medication"))
        assertEquals(sql"SELECT region || '|' || discreet_default::text FROM users".query[String](), List("ua|true"))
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
            .queryOne[Long]()
            .get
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

  /** 18 or older, Ukraine, Medication, I agree, Confirm, Show names, Kyiv, Yes. */
  private def onboard(rig: Rig): Unit =
    rig.line("/start")
    List("1", "2", "1", "1", "1", "1", "13", "1").foreach(rig.line)

  private def nothingStored(): Unit =
    List("users", "consent_events", "consent_state", "conversation_sessions", "domain_events", "callback_slots")
      .foreach: table =>
        assertEquals(countSql(s"SELECT count(*) FROM $table"), 0L, s"$table after the stop")

  // ROADMAP G2.8 acceptance 2, AC-IDC-4, BUX-ONB-04: "I am under 18" ends set-up, says nothing was stored, and the set-up
  // session is deleted at once.
  test("I am under 18 ends set-up and stores nothing, not even the set-up session"):
    ox.supervised:
      val rig = Rig()
      rig.line("/start")
      val stopped = rig.line("2") // I am under 18
      assert(stopped.exists(_.contains(OnboardingCopy.underAgeStopped)), s"stop message: $stopped")
      nothingStored()

  // AC-IDC-15: a region the deployment does not serve, and "Other", end set-up the same way.
  test("a region that is not served, and Other, end set-up and store nothing"):
    ox.supervised:
      val rig = Rig(regions = Set(Region.Ukraine))
      rig.line("/start")
      rig.line("1") // I am 18 or older
      val notServed = rig.line("1") // EU or EEA
      assert(notServed.exists(_.contains(OnboardingCopy.regionStopped)), s"stop message: $notServed")
      nothingStored()
      rig.line("/start")
      rig.line("1")
      val other = rig.line("3") // Other
      assert(other.exists(_.contains(OnboardingCopy.regionStopped)), s"stop message: $other")
      nothingStored()

  // AC-IDC-1, BOT_UX step W: an abandoned set-up session is the only row about the person, and it is gone 24 hours after
  // the last tap: the sweeper leaves it at 23 hours, prompts at 23.5 and deletes it at 24.
  test("an abandoned set-up session is the only row and is deleted 24 hours after the last tap"):
    ox.supervised:
      val rig = Rig()
      rig.line("/start")
      List("1", "2", "1", "1").foreach(rig.line) // 18 or older, Ukraine, Medication, I agree
      assertEquals(countSql("SELECT count(*) FROM conversation_sessions"), 1L)
      assertEquals(countSql("SELECT count(*) FROM users"), 0L)
      def sweepAt(after: Duration) =
        SessionSweeper(rig.uow, rig.adapters, codec, FixedClock(t0.plus(after))).sweepOnce()
      assertEquals(sweepAt(Duration.ofHours(23)), SessionSweeper.Report(0, 0, 0))
      assertEquals(countSql("SELECT count(*) FROM conversation_sessions"), 1L, "kept for 23 hours")
      assertEquals(sweepAt(Duration.ofMinutes(23 * 60 + 31)).graced, 1)
      assertEquals(sweepAt(Duration.ofMinutes(24 * 60 + 1)).aborted, 1)
      nothingStored()

  // Acceptance 4: a second create from an already-linked identity replies with the catalogue error and writes no row.
  test("a second create is refused with the catalogue error and writes nothing"):
    ox.supervised:
      val rig = Rig()
      onboard(rig)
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

  // Acceptance 7: /help lists every registered command including itself, rendered from the CommandSpec registry.
  test("/help lists every registered command including itself"):
    ox.supervised:
      val rig = Rig()
      onboard(rig)
      val help = rig.line("/help")
      CommandRegistry.all.foreach: spec =>
        assert(help.exists(_.contains(s"/${spec.name}")), s"/help lists /${spec.name}")
      assert(help.exists(_.contains("/help")), "/help lists itself")
end FirstFlowsPgSuite
