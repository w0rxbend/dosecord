package dosegram.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import scala.jdk.CollectionConverters.*

/** A Bot API on a local HTTP port for a process started on its own (`TELEGRAM_API_BASE_URL`): it answers the methods
  * of the start-up and the sends the way Telegram does (research brief 02), holds an empty `getUpdates` for its
  * `timeout` up to [[FakeBotApiServer.LongestPoll]], and records the method of every call it got. `failGetMe` first
  * answers that many `getMe` calls with a 502 or by closing the connection, in turn, as a network blip does.
  */
final class FakeBotApiServer(botId: Long, botUsername: String, failGetMe: Int = 0) extends AutoCloseable:

  private val server = HttpServer.create(InetSocketAddress("127.0.0.1", freePort()), 0)
  private val received = ConcurrentLinkedQueue[String]()
  private val failuresLeft = AtomicInteger(failGetMe)
  private val messageIds = AtomicLong(1000L)

  server.setExecutor(Executors.newVirtualThreadPerTaskExecutor())
  server.createContext("/", exchange => answer(exchange))
  server.start()

  /** What `TELEGRAM_API_BASE_URL` names. */
  val baseUrl: String = s"http://127.0.0.1:${server.getAddress.getPort}"

  /** The method of every call, in the order the calls arrived. */
  def methods: List[String] = received.asScala.toList

  override def close(): Unit = server.stop(0)

  private def answer(exchange: HttpExchange): Unit =
    try
      val body = String(exchange.getRequestBody.readAllBytes(), UTF_8)
      val method = exchange.getRequestURI.getPath.split('/').last
      received.add(method)
      if method == "getMe" && failuresLeft.getAndDecrement() > 0 then blip(exchange)
      else reply(exchange, 200, ujson.Obj("ok" -> true, "result" -> result(method, body)))
    finally exchange.close()

  /** With an odd number of failures left after this one the call is answered 502, as a proxy in front of the API does;
    * with an even number the connection closes without an answer.
    */
  private def blip(exchange: HttpExchange): Unit =
    if failuresLeft.get() % 2 == 0 then exchange.getResponseBody.close()
    else reply(exchange, 502, ujson.Obj("ok" -> false, "error_code" -> 502, "description" -> "Bad Gateway"))

  private def result(method: String, body: String): ujson.Value =
    lazy val params: Map[String, ujson.Value] = if body.startsWith("{") then ujson.read(body).obj.toMap else Map.empty
    method match
      case "getMe" =>
        ujson.Obj("id" -> botId.toDouble, "is_bot" -> true, "first_name" -> "Fake", "username" -> botUsername)
      case "getUpdates" =>
        val timeout = params.get("timeout").flatMap(_.numOpt).getOrElse(0.0)
        Thread.sleep((timeout * 1000).toLong.min(FakeBotApiServer.LongestPoll.toMillis))
        ujson.Arr()
      case sent if sent.startsWith("send") || sent.startsWith("edit") =>
        val chat = params.get("chat_id").flatMap(_.numOpt).getOrElse(1.0)
        ujson.Obj(
          "message_id" -> messageIds.incrementAndGet().toDouble,
          "date" -> (System.currentTimeMillis() / 1000).toDouble,
          "chat" -> ujson.Obj("id" -> chat, "type" -> "private")
        )
      case _ => ujson.True

  private def reply(exchange: HttpExchange, status: Int, json: ujson.Value): Unit =
    val bytes = ujson.write(json).getBytes(UTF_8)
    exchange.getResponseHeaders.add("Content-Type", "application/json")
    exchange.sendResponseHeaders(status, bytes.length.toLong)
    exchange.getResponseBody.write(bytes)

object FakeBotApiServer:
  /** An empty long poll returns after at most this, so a test's process stops quickly. */
  val LongestPoll: java.time.Duration = java.time.Duration.ofSeconds(1)
