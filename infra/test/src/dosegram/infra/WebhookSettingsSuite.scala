package dosegram.infra

/** ROADMAP G1.7: the webhook settings, required exactly when `TELEGRAM_UPDATES_MODE=webhook`. */
class WebhookSettingsSuite extends munit.FunSuite:

  private val pathSecret = "CANARY-path-secret-0123456789"
  private val headerSecret = "CANARY-header-secret-0123456789"

  private val webhook = Map(
    "ENABLED_ADAPTERS" -> "telegram",
    "DATABASE_URL" -> "jdbc:postgresql://localhost:5432/dosegram",
    "CALLBACK_KEYS" -> "0:MDEyMzQ1Njc4OWFiY2RlZg",
    "TELEGRAM_TOKEN" -> "42:token",
    "TELEGRAM_BOT_ID" -> "42",
    "TELEGRAM_UPDATES_MODE" -> "webhook",
    "TELEGRAM_ALLOWED_USER_IDS" -> "7001",
    "PUBLIC_BASE_URL" -> "https://bot.example.com/",
    "TELEGRAM_WEBHOOK_PATH_SECRET" -> pathSecret,
    "TELEGRAM_WEBHOOK_SECRET_TOKEN" -> headerSecret,
    "KEK" -> "test:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
  )

  private def parse(env: Map[String, String]) = Settings.parse(env, path => sys.error(s"no secret file $path"))

  test("webhook mode parses its URL and both secrets"):
    val Right(settings) = parse(webhook): @unchecked
    val parsed = settings.telegram.flatMap(_.webhook).getOrElse(fail("no webhook settings"))
    assertEquals(parsed.url, s"https://bot.example.com/tg/webhook/$pathSecret")
    assertEquals(parsed.pathSecret, pathSecret)
    assertEquals(parsed.secretToken, headerSecret)

  test("webhook mode needs both secrets and an https PUBLIC_BASE_URL; all are reported together"):
    val Left(errors) = parse(
      webhook - "TELEGRAM_WEBHOOK_PATH_SECRET" - "TELEGRAM_WEBHOOK_SECRET_TOKEN" + ("PUBLIC_BASE_URL" -> "http://x")
    ): @unchecked
    assert(errors.contains("TELEGRAM_WEBHOOK_PATH_SECRET is required when TELEGRAM_UPDATES_MODE=webhook"), errors.toString)
    assert(errors.contains("TELEGRAM_WEBHOOK_SECRET_TOKEN is required when TELEGRAM_UPDATES_MODE=webhook"), errors.toString)
    assert(errors.contains("PUBLIC_BASE_URL must be an https address when TELEGRAM_UPDATES_MODE=webhook"), errors.toString)

  test("a PUBLIC_BASE_URL without a host is refused in webhook mode: setWebhook would get a URL Telegram rejects"):
    for base <- List("https://", "https:///path", "https:x") do
      val Left(errors) = parse(webhook + ("PUBLIC_BASE_URL" -> base)): @unchecked
      assert(errors.contains("PUBLIC_BASE_URL must be an https address when TELEGRAM_UPDATES_MODE=webhook"), base)

  test("a secret shorter than 16 characters or with characters Telegram refuses is rejected, and never quoted"):
    val Left(errors) = parse(
      webhook ++ Map("TELEGRAM_WEBHOOK_PATH_SECRET" -> "CANARY-short", "TELEGRAM_WEBHOOK_SECRET_TOKEN" -> "CANARY secret/with space")
    ): @unchecked
    val rule = "must be 16 to 256 characters of A-Z, a-z, 0-9, _ and -"
    assert(errors.contains(s"TELEGRAM_WEBHOOK_PATH_SECRET $rule"), errors.toString)
    assert(errors.contains(s"TELEGRAM_WEBHOOK_SECRET_TOKEN $rule"), errors.toString)
    assert(!errors.exists(_.contains("CANARY")), errors.toString)

  test("poll mode needs no webhook settings and ignores them"):
    val Right(settings) = parse(
      webhook - "TELEGRAM_WEBHOOK_PATH_SECRET" - "TELEGRAM_WEBHOOK_SECRET_TOKEN" + ("TELEGRAM_UPDATES_MODE" -> "poll")
    ): @unchecked
    assertEquals(settings.telegram.flatMap(_.webhook), None)

  test("no text form of the settings shows a webhook secret"):
    val Right(settings) = parse(webhook): @unchecked
    assert(!settings.toString.contains("CANARY"), settings.toString)

  // ---------- The Bot API base URL of a start test (the start incident of 2026-11-29) ----------

  private val poll = webhook - "TELEGRAM_WEBHOOK_PATH_SECRET" - "TELEGRAM_WEBHOOK_SECRET_TOKEN" +
    ("TELEGRAM_UPDATES_MODE" -> "poll")

  test("without TELEGRAM_API_BASE_URL the adapter talks to Telegram"):
    val Right(settings) = parse(poll): @unchecked
    assertEquals(settings.telegram.flatMap(_.apiBaseUrl), None)

  test("outside production TELEGRAM_API_BASE_URL points the adapter at a local fake Bot API"):
    val Right(settings) =
      parse(poll ++ Map("ENVIRONMENT" -> "test", "TELEGRAM_API_BASE_URL" -> "http://127.0.0.1:41234")): @unchecked
    assertEquals(settings.telegram.flatMap(_.apiBaseUrl), Some("http://127.0.0.1:41234"))

  test("TELEGRAM_API_BASE_URL is refused in production, and must be an http or https address with a host"):
    val Left(production) = parse(poll + ("TELEGRAM_API_BASE_URL" -> "http://127.0.0.1:41234")): @unchecked
    assertEquals(production, List("TELEGRAM_API_BASE_URL is refused while ENVIRONMENT=production"))
    for bad <- List("ftp://x", "http://", "127.0.0.1:41234", "http://host/path/") do
      val Left(errors) = parse(poll ++ Map("ENVIRONMENT" -> "test", "TELEGRAM_API_BASE_URL" -> bad)): @unchecked
      assertEquals(errors, List("TELEGRAM_API_BASE_URL must be an http or https address of a host, without a path"), bad)
