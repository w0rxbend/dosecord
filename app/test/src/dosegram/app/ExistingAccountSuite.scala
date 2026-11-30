package dosegram.app

import dosegram.adapter.telegram.FakeTelegramTransport
import dosegram.contracts.PlatformIdentity
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Lang
import dosegram.core.domain.copy.SettingsCopy
import dosegram.infra.Adapter
import dosegram.infra.Environment
import dosegram.infra.LogFormat
import dosegram.infra.LogLevel
import dosegram.infra.Role
import dosegram.infra.Settings
import dosegram.infra.TelegramSettings
import dosegram.infra.TelegramUpdates
import dosegram.infra.crypto.DataKeys
import dosegram.infra.db.PgInboundInbox
import dosegram.infra.db.PgSuite
import dosegram.infra.db.PgUnitOfWork
import dosegram.infra.db.SchemaUpgrade
import org.flywaydb.core.Flyway
import ox.supervised

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** ROADMAP G2.8 on a database like the owner's live one: an account onboarded before the age, region and discreet steps
  * existed is never asked them. The database is migrated to V28, the live version, and the owner's account is written
  * with the statements the V28 release ran for it (`createAccount`, its settings, and its two consents with both tap
  * times); then the head starts as `Main` starts it, `SchemaUpgrade` included, with the region list empty, as a
  * deployment that sets none has it. The owner's `/start`, `/settings` and a typed amount go through the production
  * assembly on the fake wire.
  */
class ExistingAccountSuite extends PgSuite:

  override protected def migrateOnStart: Boolean = false
  override val munitTimeout = scala.concurrent.duration.Duration(180, "s")

  private val owner = NewUserWalk.User(7001L, "Owner", Some("uk"), 1_000L)
  private val zone = ZoneId.of("Europe/Kyiv")
  private val day = LocalDate.parse("2026-11-16")
  private val onboardedAt = NewUserWalk.at(day.minusDays(14), "08:00", zone)

  private val telegram =
    TelegramSettings("555000111:fake-wire-token", FakeTelegramTransport.Bot.id, TelegramUpdates.Poll, Set(owner.id))

  private val cadence = Workers.Cadence(
    reminderPoll = Duration.ofMillis(100),
    materialiserPeriod = Duration.ofMinutes(15),
    outboxIdlePoll = Duration.ofMillis(50),
    sessionSweepPeriod = Duration.ofMillis(100),
    rollupIdlePoll = Duration.ofMillis(100),
    imagePurgePeriod = Duration.ofMillis(100),
    ownerAlertPeriod = Duration.ofMillis(100)
  )

  private def settings: Settings =
    val separator = if pg.jdbcUrl.contains("?") then "&" else "?"
    Settings(
      enabledAdapters = List(Adapter.Telegram),
      databaseUrl = s"${pg.jdbcUrl}${separator}user=${pg.username}&password=${pg.password}",
      callbackKeys = Settings.parseCallbackKeys("0:MDEyMzQ1Njc4OWFiY2RlZg").fold(error => fail(error), identity),
      role = Role.All,
      instanceId = "existing-account",
      logLevel = LogLevel.Info,
      logFormat = LogFormat.Plain,
      consoleUserId = None,
      telegram = Some(telegram),
      publicBaseUrl = None,
      healthPort = freePort(),
      environment = Environment.Development
    )

  private def strings(query: String): List[String] = withConnection { conn =>
    val st = conn.createStatement()
    try
      val rs = st.executeQuery(query) // a query of this suite, never input
      Iterator.continually(rs).takeWhile(_.next()).map(_.getString(1)).toList
    finally st.close()
  }

  private def execute(statement: String): Unit = withConnection { conn =>
    val st = conn.createStatement()
    try st.execute(statement) // a statement of this suite, never input
    finally st.close()
  }

  private def busy(clock: SteppedClock): Boolean =
    strings(
      s"""SELECT (SELECT count(*) FROM inbound_inbox WHERE status = 'pending')
         |  + (SELECT count(*) FROM outbox_messages WHERE status IN ('queued', 'sending', 'failed_retry')
         |       AND next_attempt_at <= '${clock.now().plusSeconds(120)}'::timestamptz)""".stripMargin
    ).head.toInt > 0

  private def behind(clock: SteppedClock): Boolean =
    strings(
      s"""SELECT count(*) FROM outbox_messages WHERE status IN ('queued', 'sending', 'failed_retry')
         |  AND next_attempt_at <= '${clock.now()}'::timestamptz""".stripMargin
    ).head.toInt > 0

  /** The owner's account as the V28 release wrote it: the identity, `users`, the link and the delivery channel through
    * the repository (its statements are unchanged since), the language through V28's `saveSettings`, and the medication
    * and water consents through V28's `PgConsentLedger.grant`, whose events have no region column.
    */
  private def seedV28Account(): UUID =
    val uow = PgUnitOfWork(dataSource, SteppedClock(onboardedAt), DataKeys.development)
    val account = uow.transaction: tx =>
      val principal = tx.identities.resolve(PlatformIdentity("telegram", owner.id.toString, None), onboardedAt)
      tx.identities.recordDirectChat(principal.identityId, owner.id.toString)
      tx.accounts.createAccount(principal.identityId, zone.getId, onboardedAt).uuid
    execute(s"UPDATE users SET locale = 'uk', discreet_default = false, updated_at = '$onboardedAt' WHERE id = '$account'")
    List("medication", "hydration").foreach: purpose =>
      val hash = MessageDigest.getInstance("SHA-256").digest(s"the $purpose statement".getBytes(UTF_8))
      val hex = hash.map(b => f"$b%02x").mkString
      execute(
        s"""INSERT INTO consent_state (account_id, purpose, granted, policy_version, updated_at)
           |VALUES ('$account', '$purpose', true, 2, '$onboardedAt')""".stripMargin
      )
      execute(
        s"""INSERT INTO consent_events (id, account_id, purpose, action, policy_version, notice_hash, locale, agreed_at,
           |                            channel, occurred_at)
           |VALUES ('${UUID.randomUUID()}', '$account', '$purpose', 'granted', 2, decode('$hex', 'hex'), 'uk',
           |        '${onboardedAt.minusSeconds(5)}', 'bot', '$onboardedAt')""".stripMargin
      )
    account

  test("an account onboarded before G2.8 is never asked the age, the region or the names, even with no region enabled"):
    Flyway.configure().dataSource(dataSource).target("28").load().migrate()
    assertEquals(strings("SELECT max(version::int)::text FROM flyway_schema_history WHERE success"), List("28"))
    val account = seedV28Account()
    // The head starts as Main starts it: the schema upgrade first, then the assembly.
    SchemaUpgrade.run(dataSource, DataKeys.development, _ => ())
    assertEquals(strings("SELECT coalesce(region, '-') FROM users"), List("-"), "the migration declares no region")
    assertEquals(strings("SELECT count(*)::text FROM consent_events WHERE region IS NOT NULL"), List("0"))
    assertEquals(settings.onboardingRegions, Set.empty, "no region enabled, as a deployment that sets none")

    val clock = SteppedClock(NewUserWalk.at(day, "09:00", zone))
    val wire = FakeTelegramTransport(clock)
    supervised:
      val config = settings
      val adapter = TelegramAssembly.adapter(config, telegram, wire, clock)(
        StatusImages.textOnly,
        Some(PgInboundInbox(dataSource, DataKeys.development))
      )
      Launch.start(config, dataSource, Launch.Parts(clock, Map("telegram" -> adapter), cadence), log = _ => ())
      val chat = NewUserWalk(clock, wire, owner, () => zone, () => busy(clock), () => behind(clock))
      def uk(text: => String): String = Lang.within(Lang.Uk)(text)
      chat.say("/start")
      chat.say("/settings")
      chat.say("250 мл")
      val lines = chat.transcript
      val said = lines.mkString("\n")
      assert(said.contains(uk(IdentityCopy.alreadyLinked)), s"/start answers the linked account:\n$said")
      List(IdentityCopy.welcome, IdentityCopy.ageQuestion, IdentityCopy.regionQuestion, IdentityCopy.regionClosed,
        IdentityCopy.discreetQuestion).foreach: question =>
        assert(!said.contains(uk(question)) && !said.contains(question), s"'$question' was asked:\n$said")
      val regionLine = uk(SettingsCopy.line(SettingsCopy.regionName, SettingsCopy.regionValue(None)))
      assert(said.contains(regionLine), s"/settings shows '$regionLine':\n$said")
      assertEquals(strings("SELECT count(*)::text FROM hydration_entries"), List("1"), "the typed amount is recorded")
      // Nothing about the account changed: no attestation, no region, no set-up session and no settings audit.
      assertEquals(strings("SELECT purpose FROM consent_events ORDER BY purpose"), List("hydration", "medication"))
      assertEquals(strings(s"SELECT coalesce(region, '-') || ':' || discreet_default::text FROM users WHERE id = '$account'"),
        List("-:false"))
      assertEquals(strings("SELECT count(*)::text FROM conversation_sessions"), List("0"))
      assertEquals(strings("SELECT count(*)::text FROM audit_log WHERE event_type IN ('age.attested', 'record.updated')"),
        List("0"))
