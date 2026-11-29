package dosegram.app

import dosegram.adapter.telegram.AccessPolicy
import dosegram.adapter.telegram.AckTrace
import dosegram.adapter.telegram.BotApi
import dosegram.adapter.telegram.BotToken
import dosegram.adapter.telegram.HttpTelegramTransport
import dosegram.adapter.telegram.OxTimer
import dosegram.adapter.telegram.TelegramAdapter
import dosegram.adapter.telegram.TelegramConfig
import dosegram.adapter.telegram.TelegramMetrics
import dosegram.adapter.telegram.TelegramTransport
import dosegram.adapter.telegram.UpdatesMode
import dosegram.adapter.telegram.WebhookRegistration
import dosegram.core.ports.Clock
import dosegram.core.ports.InboundInbox
import dosegram.infra.Environment
import dosegram.infra.Metrics
import dosegram.infra.Settings
import dosegram.infra.TelegramSettings
import dosegram.infra.TelegramUpdates
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Timer
import ox.Ox
import ox.useCloseableInScope

import java.time.Duration

/** Builds the Telegram adapter from the settings (ROADMAP G1.6). The token is read here, from the settings, and goes
  * nowhere but into the HTTP transport. A launch-path test calls [[adapter]] with the fake wire in place of the
  * transport, so the test and the executable assemble the same adapter.
  */
object TelegramAssembly:

  /** The production adapter: the HTTP transport, closed with the scope. `images` holds the bytes of attachments and the
    * file ids of the uploads; `inbox` holds every update between its receipt and its processing (ROADMAP G1.7).
    */
  def production(settings: Settings, telegram: TelegramSettings, clock: Clock)(
      images: StatusImages,
      inbox: InboundInbox
  )(using Ox): TelegramAdapter =
    val baseUrl = telegram.apiBaseUrl.getOrElse(HttpTelegramTransport.ProductionBaseUrl)
    val transport = useCloseableInScope(HttpTelegramTransport(BotToken(telegram.token), baseUrl))
    adapter(settings, telegram, transport, clock)(images, Some(inbox))

  def adapter(settings: Settings, telegram: TelegramSettings, transport: TelegramTransport, clock: Clock)(
      images: StatusImages,
      inbox: Option[InboundInbox],
      ackTrace: AckTrace = AckTrace.Off
  )(using Ox): TelegramAdapter =
    val adapter = TelegramAdapter(
      BotApi(transport),
      config(settings, telegram),
      TelegramAdapter.Runtime(
        clock = clock,
        timer = OxTimer(),
        // An attachment whose bytes the store does not hold is sent as its text equivalent.
        media = images.store,
        fileIds = images.fileIds,
        log = line => scribe.info(line),
        metrics = MicrometerTelegramMetrics,
        inbox = inbox,
        ackTrace = ackTrace
      )
    )
    // The report worker publishes "My mood stickers" and the dispatcher deletes them through this bot.
    images.stickers.attach(TelegramAdapter.Vendor, adapter.stickerSets)
    adapter

  /** The adapter configuration the settings stand for. */
  def config(settings: Settings, telegram: TelegramSettings): TelegramConfig =
    TelegramConfig(
      updates = telegram.updates match
        case TelegramUpdates.Poll    => UpdatesMode.Poll
        case TelegramUpdates.Webhook => UpdatesMode.Webhook
      ,
      access =
        if telegram.allowedUserIds.isEmpty then AccessPolicy.Open else AccessPolicy.Allowlist(telegram.allowedUserIds),
      expectedBotId = Some(telegram.botId),
      developmentBot = settings.environment == Environment.Development,
      miniAppUrl = settings.miniAppUrl,
      webhook = telegram.webhook.map(hook => WebhookRegistration(hook.url, hook.secretToken))
    )

/** The adapter's metrics on the shared registry: `dosegram_interaction_ack_latency_seconds` (ARCHITECTURE TG-12),
  * `dosegram_callback_expired_total` (section 7.10) and `dosegram_inbox_quarantined_total` (TG-09).
  */
object MicrometerTelegramMetrics extends TelegramMetrics:

  private val ackLatencyTimer: Timer =
    Timer.builder("dosegram_interaction_ack_latency").publishPercentileHistogram().register(Metrics.registry)

  private val callbackExpiredCounter: Counter =
    Counter.builder("dosegram_callback_expired_total").register(Metrics.registry)

  private val inboxQuarantinedCounter: Counter =
    Counter.builder("dosegram_inbox_quarantined_total").register(Metrics.registry)

  override def ackLatency(waited: Duration): Unit = ackLatencyTimer.record(waited)

  override def callbackExpired(): Unit = callbackExpiredCounter.increment()

  override def inboxQuarantined(): Unit = inboxQuarantinedCounter.increment()
