package dosegram.app

import dosegram.adapter.telegram.FakeTelegramTransport
import dosegram.core.domain.Region
import dosegram.core.application.Application
import dosegram.core.domain.copy.ConsentCopy
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Labels
import dosegram.core.domain.copy.PromptCopy
import dosegram.core.domain.copy.ReportCopy
import dosegram.core.domain.copy.WaterCopy
import dosegram.core.domain.reminders.NudgeSlot
import dosegram.core.domain.reminders.NudgeSlots
import dosegram.core.domain.reminders.PromptKind
import dosegram.core.domain.reminders.PromptPresets
import dosegram.core.application.reminders.ReminderSettings
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.PromptSchedule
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
import ox.supervised

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Sixty days of the owner's set-up on the production assembly and the fake wire (supervisor decision, 2026-11-28;
  * the open finding of OPERATIONS section 31): the water plan "Work hours, every 30 min" with work from 08:30 to
  * 12:00 (a short day keeps the run short; the slots that meet the reports are the same), so a nudge falls at 09:00
  * and 10:00, the morning summary at 09:00, the weekly report on Monday at 09:00 and the monthly
  * report on the 1st at 10:00. Everything is set up through the chat; the user drinks once a day through the chat, so
  * every period has records and every report is followed by a use. Every report must arrive, and the nudge yields.
  */
class ReportDeliverySimulationSuite extends PgSuite:

  override val munitTimeout = scala.concurrent.duration.Duration(900, "s")

  private val zone = ZoneId.of("Europe/London")
  // A Sunday; the sixty days cross the end of summer time on Sunday 25 October and two month ends.
  private val firstDay = LocalDate.parse("2026-09-13")
  private val days = (0 until 60).map(i => firstDay.plusDays(i.toLong)).toList
  private val user = NewUserWalk.User(8201L, "CanarySimUser", Some("en"), 30_000L)

  override def beforeEach(context: BeforeEach): Unit =
    withConnection { conn =>
      val st = conn.createStatement()
      try
        st.execute("SET session_replication_role = replica")
        val rs = st.executeQuery(
          "SELECT string_agg(quote_ident(tablename), ', ') FROM pg_tables " +
            "WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'"
        )
        rs.next()
        st.execute(s"TRUNCATE ${rs.getString(1)} CASCADE")
        st.execute("SET session_replication_role = DEFAULT")
      finally st.close()
    }

  // The prompt loop and the dispatcher run fast; the upkeep forks, which nothing here waits for, keep out of their way.
  private val fast = Workers.Cadence(
    reminderPoll = Duration.ofMillis(50),
    materialiserPeriod = Duration.ofMinutes(15),
    outboxIdlePoll = Duration.ofMillis(20),
    sessionSweepPeriod = Duration.ofSeconds(1),
    rollupIdlePoll = Duration.ofSeconds(1),
    imagePurgePeriod = Duration.ofSeconds(1),
    ownerAlertPeriod = Duration.ofSeconds(1)
  )

  private val telegram =
    TelegramSettings("555000111:fake-wire-token", FakeTelegramTransport.Bot.id, TelegramUpdates.Poll, Set(user.id))

  private def settings: Settings =
    val separator = if pg.jdbcUrl.contains("?") then "&" else "?"
    Settings(
      enabledAdapters = List(Adapter.Telegram),
      databaseUrl = s"${pg.jdbcUrl}${separator}user=${pg.username}&password=${pg.password}",
      callbackKeys = Settings.parseCallbackKeys("0:MDEyMzQ1Njc4OWFiY2RlZg").fold(error => fail(error), identity),
      role = Role.All,
      instanceId = "report-simulation",
      logLevel = LogLevel.Info,
      logFormat = LogFormat.Plain,
      consoleUserId = None,
      telegram = Some(telegram),
      publicBaseUrl = None,
      healthPort = freePort(),
      environment = Environment.Development,
      onboardingRegions = Region.values.toSet
    )

  private def strings(query: String): List[String] = withConnection { conn =>
    val st = conn.createStatement()
    try
      val rs = st.executeQuery(query) // a query of this suite, never input
      Iterator.continually(rs).takeWhile(_.next()).map(_.getString(1)).toList
    finally st.close()
  }

  private def count(query: String): Int = strings(query).head.toInt

  /** Whether a message due by the clock waits for its worker, or an update for the inbox. */
  private def behind(clock: SteppedClock): Boolean =
    count(
      s"""SELECT (SELECT count(*) FROM inbound_inbox WHERE status = 'pending')
         |  + (SELECT count(*) FROM outbox_messages WHERE status IN ('queued', 'sending', 'failed_retry')
         |       AND next_attempt_at <= '${clock.now()}'::timestamptz)""".stripMargin
    ) > 0

  /** Whether every slot in `due` has its decision recorded. */
  private def decided(due: List[(PromptSchedule, NudgeSlot)]): Boolean =
    due.forall: (plan, slot) =>
      count(
        s"""SELECT count(*) FROM prompt_occurrences
           |WHERE schedule_id = '${plan.id}' AND local_date = '${slot.planDate}' AND slot_key = '${slot.slotKey}'""".stripMargin
      ) == 1

  /** The set-up, through the chat only: onboarding with the water consent, the work-hours plan, work from 08:30 to
    * 12:00, and the three reports from `/reminders`.
    */
  private def setUp(chat: NewUserWalk): Unit =
    chat.say("/start")
    chat.tap(IdentityCopy.Adult)
    chat.tap(IdentityCopy.regionLabel(Region.Eu))
    chat.tap(ConsentCopy.onboardingLabel(ConsentPurpose.Medication))
    chat.tap(ConsentCopy.Agree)
    chat.tap(ConsentCopy.Confirm)
    chat.tap(IdentityCopy.ShowNames)
    if !chat.newestButtons.contains(Labels.Yes) then chat.tapWhere(zone.getId)(_.contains(zone.getId))
    chat.tap(Labels.Yes)
    chat.say("250 ml")
    chat.tap(ConsentCopy.Agree)
    chat.tap(ConsentCopy.Confirm)
    chat.tap(WaterCopy.goalChoice(2000))
    chat.tap(PromptCopy.presetName(PromptPresets.WaterWorkHours.id))
    chat.tap(PromptCopy.TurnOn)
    chat.say("/reminders work mon-fri 08:30-12:00")
    chat.say("/reminders summary 09:00")
    List(PromptKind.WeeklyReport -> PromptPresets.WeeklyReport, PromptKind.MonthlyReport -> PromptPresets.MonthlyReport)
      .foreach: (kind, preset) =>
        chat.say("/reminders")
        chat.tap(PromptCopy.kindName(kind))
        chat.tap(PromptCopy.presetName(preset.id))
        chat.tap(PromptCopy.TurnOn)

  test("60 days with the work-hours water plan and every report on: every report arrives, the nudge yields"):
    val clock = SteppedClock(NewUserWalk.at(firstDay, "10:00", zone))
    val wire = FakeTelegramTransport(clock)
    val uow = PgUnitOfWork(dataSource, clock, DataKeys.development)
    val reminders = Application.reminderSettings(clock)
    supervised:
      val config = settings
      val adapter = TelegramAssembly.adapter(config, telegram, wire, clock)(
        StatusImages.textOnly,
        Some(PgInboundInbox(dataSource, DataKeys.development))
      )
      Launch.start(config, dataSource, Launch.Parts(clock, Map("telegram" -> adapter), fast), log = _ => ())
      val chat = NewUserWalk(clock, wire, user, () => zone, () => behind(clock), () => behind(clock))
      setUp(chat)
      val accountId = UUID.fromString(strings("SELECT id::text FROM users").head)
      val (plans, profile) = uow.transaction(tx =>
        (tx.reminders.prompts.schedules(accountId).filter(_.enabled), reminders.profile(tx, accountId))
      )
      assertEquals(
        plans.map(_.kind).toSet,
        Set(PromptKind.Water, PromptKind.DailyReport, PromptKind.WeeklyReport, PromptKind.MonthlyReport),
        "every plan was turned on through the chat"
      )
      val seed = ReminderSettings.seedOf(accountId)
      for day <- days do
        val slots = plans
          .flatMap(plan => NudgeSlots.on(plan.plan, profile, day, zone, seed).map(plan -> _))
          .filter((plan, slot) => slot.at.isAfter(plan.activeFrom) && slot.at.isAfter(clock.now()))
        val ticks = slots.groupBy(_._2.at).toList.sortBy(_._1)
        val (morning, afternoon) = ticks.partition(_._1.isBefore(NewUserWalk.at(day, "12:10", zone)))
        def pass(tick: (Instant, List[(PromptSchedule, NudgeSlot)])): Unit =
          val (at, due) = tick
          assert(chat.jumpTo(at.plusSeconds(5), () => decided(due)), s"the slots of $at were not decided: $due")
        morning.foreach(pass)
        // Once a day the user drinks: every period has records, and every report is followed by a use (VA-PS-06).
        if clock.now().isBefore(NewUserWalk.at(day, "12:10", zone)) then
          chat.jumpTo(NewUserWalk.at(day, "12:10", zone), () => true)
        chat.say("250 ml")
        afternoon.foreach(pass)

      def occurrences(kind: PromptKind): List[(LocalDate, String, String)] =
        strings(
          s"""SELECT local_date || '|' || status || '|' || coalesce(reason, '') FROM prompt_occurrences
             |WHERE account_id = '$accountId' AND kind = '${kind.id}' ORDER BY local_date""".stripMargin
        ).map(_.split('|').padTo(3, "")).map(row => (LocalDate.parse(row(0)), row(1), row(2)))
      val wasSent = Set("sent", "answered", "expired")
      def sentDays(kind: PromptKind): List[LocalDate] = occurrences(kind).filter(o => wasSent(o._2)).map(_._1)

      val mondays = days.filter(_.getDayOfWeek == DayOfWeek.MONDAY)
      val firsts = days.filter(_.getDayOfMonth == 1)
      assertEquals(occurrences(PromptKind.WeeklyReport).filterNot(o => wasSent(o._2)), Nil, "no weekly report held")
      assertEquals(sentDays(PromptKind.WeeklyReport), mondays)
      assertEquals(occurrences(PromptKind.MonthlyReport).filterNot(o => wasSent(o._2)), Nil, "no monthly report held")
      assertEquals(sentDays(PromptKind.MonthlyReport), firsts)
      assertEquals(occurrences(PromptKind.DailyReport).filterNot(o => wasSent(o._2)), Nil, "no morning summary held")
      assertEquals(sentDays(PromptKind.DailyReport), days.tail, "a summary every morning after the first day")

      // What reached the chat: each report's text, once per period.
      val texts = wire.calls.filter(_.method == "sendMessage").flatMap(_.text("text"))
      assertEquals(texts.count(_.contains(ReportCopy.weeklyTitle)), mondays.size)
      assertEquals(texts.count(_.contains(ReportCopy.monthlyTitle)), firsts.size)
      days.tail.foreach: day =>
        assertEquals(texts.count(_.contains(ReportCopy.dailyTitle(day.minusDays(1)))), 1, s"the summary of ${day.minusDays(1)}")

      // The nudges met the reports and yielded: each work day at 09:00, and at 10:00 on a work day that is the 1st.
      val crowded = strings(
        s"""SELECT local_date || ' ' || slot_key FROM prompt_occurrences
           |WHERE account_id = '$accountId' AND kind = 'water' AND reason = 'crowded' ORDER BY 1""".stripMargin
      )
      val workDays = days.filter(_.getDayOfWeek.getValue <= 5)
      val expected = workDays.map(d => s"$d 0900") ++ workDays.filter(_.getDayOfMonth == 1).map(d => s"$d 1000")
      assertEquals(crowded, expected.sorted)
      assertEquals(strings("SELECT status FROM outbox_messages WHERE status IN ('dead', 'failed_permanent')"), Nil)
      assertEquals(strings("SELECT status FROM inbound_inbox WHERE status = 'quarantined'"), Nil)
