package dosegram.app

import dosegram.adapter.telegram.FakeTelegramTransport
import dosegram.core.domain.Region
import dosegram.core.domain.copy.ConsentCopy
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Labels
import dosegram.core.domain.copy.PromptCopy
import dosegram.core.domain.copy.WaterCopy
import dosegram.core.domain.copy.WizardCopy
import dosegram.core.domain.reminders.PromptKind
import dosegram.core.domain.reminders.PromptPresets
import dosegram.core.ports.ConsentPurpose
import dosegram.infra.Adapter
import dosegram.infra.Environment
import dosegram.infra.LogFormat
import dosegram.infra.LogLevel
import dosegram.infra.Role
import dosegram.infra.Settings
import dosegram.infra.TelegramSettings
import dosegram.infra.TelegramUpdates
import dosegram.infra.crypto.DataKeys
import dosegram.infra.crypto.KekRing
import dosegram.infra.db.Database
import dosegram.infra.db.PgInboundInbox
import ox.supervised

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import javax.sql.DataSource

/** A database like the owner's live one (the start incident of 2026-11-29), made through the chat of the production
  * assembly on the fake wire: onboarding with the medication consent, a daily medication, water with the hourly plan,
  * mood, sleep and meals with their consents, the morning summary and the weekly and monthly reports, then two weeks of
  * use. The stepped clock stops `gap` before `wallNow`, so a process started at `wallNow` on the real clock finds a
  * dose due and a morning summary to draw ahead, as the live process found its own work at its start.
  */
object LiveLikeSeed:

  val Owner: NewUserWalk.User = NewUserWalk.User(7001L, "Owner", Some("en"), 1_000L)
  val BotToken = "555000111:fake-wire-token"

  private val Days = 14
  private val gap = Duration.ofHours(2)

  private val cadence = Workers.Cadence(
    reminderPoll = Duration.ofMillis(50),
    materialiserPeriod = Duration.ofMinutes(15),
    outboxIdlePoll = Duration.ofMillis(20),
    sessionSweepPeriod = Duration.ofSeconds(1),
    rollupIdlePoll = Duration.ofMillis(200),
    imagePurgePeriod = Duration.ofSeconds(1),
    ownerAlertPeriod = Duration.ofSeconds(1)
  )

  /** Seeds `dataSource`, already migrated, whose JDBC URL with credentials is `databaseUrl`, sealed under `kek`. */
  def seed(dataSource: DataSource, databaseUrl: String, kek: KekRing, wallNow: Instant): Unit =
    val end = wallNow.minus(gap)
    val clock = SteppedClock(end.minus(Duration.ofDays(Days.toLong)).truncatedTo(ChronoUnit.MINUTES))
    val wire = FakeTelegramTransport(clock)
    val telegram = TelegramSettings(BotToken, FakeTelegramTransport.Bot.id, TelegramUpdates.Poll, Set(Owner.id))
    val settings = Settings(
      enabledAdapters = List(Adapter.Telegram),
      databaseUrl = databaseUrl,
      callbackKeys = Settings.parseCallbackKeys(CallbackKeys).fold(error => sys.error(error), identity),
      role = Role.All,
      instanceId = "live-like-seed",
      logLevel = LogLevel.Info,
      logFormat = LogFormat.Plain,
      consoleUserId = None,
      telegram = Some(telegram),
      publicBaseUrl = None,
      healthPort = freePort(),
      environment = Environment.Development,
      kek = kek,
      onboardingRegions = Region.values.toSet
    )
    val queries = Queries(dataSource)
    supervised:
      val keys = DataKeys(kek, clock)
      val adapter = TelegramAssembly.adapter(settings, telegram, wire, clock)(
        StatusImages.textOnly,
        Some(PgInboundInbox(dataSource, keys))
      )
      Launch.start(settings, dataSource, Launch.Parts(clock, Map("telegram" -> adapter), cadence), log = _ => ())
      val chat = NewUserWalk(clock, wire, Owner, () => ZoneOffset.UTC, () => queries.behind(clock), () => queries.behind(clock))
      setUp(chat, wallNow)
      (1 to Days).foreach: _ =>
        val next = clock.now().plus(Duration.ofDays(1))
        chat.jumpTo(if next.isAfter(end) then end else next, () => true)
        use(chat)
      chat.jumpTo(end, () => true)
    ()

  /** The owner's set-up, through the chat only. The dose falls 20 minutes before `wallNow` and the morning summary 15
    * minutes after it, in UTC, the account's zone.
    */
  private def setUp(chat: NewUserWalk, wallNow: Instant): Unit =
    def hhmm(at: Instant): String = at.atOffset(ZoneOffset.UTC).toLocalTime.truncatedTo(ChronoUnit.MINUTES).toString
    chat.say("/start")
    chat.tap(IdentityCopy.Adult)
    chat.tap(IdentityCopy.regionLabel(Region.Ua))
    chat.tap(ConsentCopy.onboardingLabel(ConsentPurpose.Medication))
    chat.tap(ConsentCopy.Agree)
    chat.tap(ConsentCopy.Confirm)
    chat.tap(IdentityCopy.ShowNames)
    chat.tapWhere("UTC")(_.endsWith("— UTC"))
    chat.tap(Labels.Yes)
    chat.say("/meds")
    chat.tap("Add medication")
    chat.say("Canary-Seed-Medication")
    chat.say("1 tablet")
    chat.say(hhmm(wallNow.minus(Duration.ofMinutes(20))))
    chat.tap(WizardCopy.noInstructions)
    chat.tap(WizardCopy.everyDay)
    chat.tap(Labels.Create)
    chat.say("250 ml")
    chat.tap(ConsentCopy.Agree)
    chat.tap(ConsentCopy.Confirm)
    chat.tap(WaterCopy.goalChoice(2000))
    chat.tap(PromptCopy.presetName(PromptPresets.WaterHourly.id))
    chat.tap(PromptCopy.TurnOn)
    List("mood 4", "slept 23:30 7:10", "lunch: canary-seed-soup").foreach: first =>
      chat.say(first)
      chat.tap(ConsentCopy.Agree)
      chat.tap(ConsentCopy.Confirm)
    chat.say(s"/reminders summary ${hhmm(wallNow.plus(Duration.ofMinutes(15)))}")
    List(PromptKind.WeeklyReport -> PromptPresets.WeeklyReport, PromptKind.MonthlyReport -> PromptPresets.MonthlyReport)
      .foreach: (kind, preset) =>
        chat.say("/reminders")
        chat.tap(PromptCopy.kindName(kind))
        chat.tap(PromptCopy.presetName(preset.id))
        chat.tap(PromptCopy.TurnOn)

  /** One day of use: water, a mood check-in, the night and a meal, typed. */
  private def use(chat: NewUserWalk): Unit =
    List("250 ml", "mood 4", "slept 23:30 7:10", "lunch: canary-seed-soup").foreach(chat.say)

  val CallbackKeys = "0:MDEyMzQ1Njc4OWFiY2RlZg"

  private final class Queries(dataSource: DataSource):
    /** Whether an update waits for the inbox, or a message due by the clock for its worker. */
    def behind(clock: SteppedClock): Boolean =
      val connection = dataSource.getConnection()
      try
        val statement = connection.prepareStatement(
          """SELECT (SELECT count(*) FROM inbound_inbox WHERE status = 'pending')
            |  + (SELECT count(*) FROM outbox_messages WHERE status IN ('queued', 'sending', 'failed_retry')
            |       AND next_attempt_at <= ?)""".stripMargin
        )
        statement.setObject(1, clock.now().atOffset(ZoneOffset.UTC))
        val rows = statement.executeQuery()
        rows.next()
        rows.getLong(1) > 0
      finally connection.close()

/** Seeds a throwaway database like the live one, never one that holds real data. Run:
  * `./mill app.test.runMain dosegram.app.seedLiveLike <jdbc url> <user> <password> <KEK>`; the database must be
  * migrated first (`dosegram migrate`).
  */
@main def seedLiveLike(url: String, user: String, password: String, kek: String): Unit =
  val ring = KekRing.parse(kek).fold(problem => sys.error(problem), identity)
  val dataSource = Database.pooled(url, user, password)
  val separator = if url.contains("?") then "&" else "?"
  try LiveLikeSeed.seed(dataSource, s"$url${separator}user=$user&password=$password", ring, Instant.now())
  finally dataSource.close()
  println("seeded a live-like database")
