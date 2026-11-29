package dosegram.app

import dosegram.adapter.telegram.FakeTelegramTransport
import dosegram.infra.crypto.KekRing
import dosegram.infra.db.PgSuite

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import scala.concurrent.duration.DurationInt

/** The start incident of 2026-11-29 (OPERATIONS section 33): the release jar that `./mill app.assembly` builds, started
  * as `.live/run.sh` starts it (`java -jar out.jar run`), with the HTTP transport against a local Bot API
  * ([[FakeBotApiServer]]), on a database made like the live one through the chat ([[LiveLikeSeed]]: a dose due,
  * reports planned, two weeks of records). It must come up within seconds, get its work out, and come up through a
  * transient failure of `getMe` too. The jar, not the test classpath, is what the owner deploys (verification of
  * 2026-11-29, second round).
  */
class TelegramStartSuite extends PgSuite:

  override val munitTimeout = scala.concurrent.duration.Duration(300, "s")

  private val bot = FakeTelegramTransport.Bot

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

  private def databaseUrl: String =
    val separator = if pg.jdbcUrl.contains("?") then "&" else "?"
    s"${pg.jdbcUrl}${separator}user=${pg.username}&password=${pg.password}"

  /** The release jar with the live settings, except the environment (a fake Bot API is refused in production), the
    * development key and the local Bot API. The images are drawn as on live wherever this machine has resvg.
    */
  private def started(api: FakeBotApiServer): ChildJvm =
    val purgeList = Files.createTempFile("dosegram-start-purge", ".txt", PosixFilePermissions.asFileAttribute(
      PosixFilePermissions.fromString("rw-------")
    ))
    purgeList.toFile.deleteOnExit()
    val images = resvg.toList.flatMap(binary =>
      List("RESVG_PATH" -> binary.toString, "RENDER_FONTS_DIR" -> sys.env("DOSEGRAM_FONTS_DIR"))
    )
    ChildJvm.startJar(
      assembly,
      List("run"),
      Map(
        "ENABLED_ADAPTERS" -> "telegram",
        "DATABASE_URL" -> databaseUrl,
        "CALLBACK_KEYS" -> LiveLikeSeed.CallbackKeys,
        "ROLE" -> "all",
        "INSTANCE_ID" -> "telegram-start",
        "ENVIRONMENT" -> "test",
        "TELEGRAM_TOKEN" -> LiveLikeSeed.BotToken,
        "TELEGRAM_BOT_ID" -> bot.id.toString,
        "TELEGRAM_UPDATES_MODE" -> "poll",
        "TELEGRAM_ALLOWED_USER_IDS" -> LiveLikeSeed.Owner.id.toString,
        "TELEGRAM_API_BASE_URL" -> api.baseUrl,
        "MINIAPP_ENABLED" -> "false",
        "HEALTH_PORT" -> freePort().toString,
        "HEALTH_ADDRESS" -> "127.0.0.1",
        "PURGE_LIST_PATH" -> purgeList.toString,
        "LOG_FORMAT" -> "plain",
        "LOG_LEVEL" -> "INFO"
      ) ++ images
    )

  /** The jar of `app.assembly`, which the build passes to this suite and builds before it runs. */
  private def assembly: Path =
    val jar = sys.env.get("DOSEGRAM_APP_ASSEMBLY").map(Path.of(_))
    assert(jar.exists(Files.isRegularFile(_)), s"no release jar: DOSEGRAM_APP_ASSEMBLY=${jar.getOrElse("unset")}")
    jar.get

  private def resvg: Option[Path] =
    val binary = sys.env
      .get("DOSEGRAM_RESVG")
      .map(Path.of(_))
      .orElse(sys.env.getOrElse("PATH", "").split(':').iterator.filter(_.nonEmpty).map(Path.of(_, "resvg")).find(Files.isExecutable(_)))
    if sys.env.get("DOSEGRAM_REQUIRE_RESVG").contains("true") then assert(binary.isDefined, "no resvg on the PATH")
    binary

  private def stopped(child: ChildJvm): Unit =
    child.sigterm()
    assertEquals(child.exitCode(within = 30.seconds), Some(0), child.output.takeRight(4000))

  test("on a database like the live one the process is up within seconds of its workers and sends the due dose"):
    LiveLikeSeed.seed(dataSource, databaseUrl, KekRing.development, Instant.now())
    val api = FakeBotApiServer(bot.id, bot.username.getOrElse("fake_bot"))
    try
      val child = started(api)
      try
        assert(child.awaitOutput("workers started", within = 60.seconds), child.output.takeRight(4000))
        val workersAt = System.nanoTime()
        assert(child.awaitOutput("adapter started: telegram", within = 30.seconds), child.output.takeRight(4000))
        val upAfter = (System.nanoTime() - workersAt) / 1_000_000
        assert(upAfter < 5000, s"the adapter came up $upAfter ms after the workers")
        assertEquals(api.methods.take(2), List("getMe", "setChatMenuButton"), api.methods)
        val deadline = System.nanoTime() + 30.seconds.toNanos
        while !api.methods.contains("sendMessage") && System.nanoTime() < deadline do Thread.sleep(100)
        assert(api.methods.contains("sendMessage"), s"nothing was sent: ${api.methods.distinct}")
        assert(api.methods.contains("getUpdates"), api.methods.distinct)
      finally stopped(child)
    finally api.close()

  test("a getMe that fails twice at start, once with a 502 and once without an answer, is asked again"):
    LiveLikeSeed.seed(dataSource, databaseUrl, KekRing.development, Instant.now())
    val api = FakeBotApiServer(bot.id, bot.username.getOrElse("fake_bot"), failGetMe = 2)
    try
      val child = started(api)
      try
        assert(child.awaitOutput("adapter started: telegram", within = 90.seconds), child.output.takeRight(4000))
        assertEquals(api.methods.filter(_ == "getMe").size, 3)
        val retries = child.output.linesIterator.filter(_.contains("telegram getMe failed at start")).toList
        assertEquals(retries.size, 2, child.output.takeRight(4000))
        assert(retries.forall(line => !line.contains(LiveLikeSeed.BotToken) && !line.contains(api.baseUrl)), retries)
      finally stopped(child)
    finally api.close()
