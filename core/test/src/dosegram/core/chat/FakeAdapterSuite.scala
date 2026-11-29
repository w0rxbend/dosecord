package dosegram.core.chat

import dosegram.contracts.*

class FakeAdapterSuite extends munit.FunSuite:

  private def rendered: RenderedMessage =
    RenderedMessage(chunks = List("hello"))

  private val chat = ChatRef("fake", "dm:u1")

  test("send records the op and returns a deterministic handle"):
    val adapter = FakeAdapter(CapabilityProfiles.Console, "console")
    val h1 = adapter.send(chat, rendered, "k1")
    val h2 = adapter.send(chat, rendered, "k2")
    assertEquals(h1, MessageHandle("console", "dm:u1", "m1"))
    assertEquals(h2.messageId, "m2")
    assertEquals(adapter.ops.size, 2)
    assertEquals(adapter.sent.size, 2)

  test("edit bumps the revision; delete removes the message"):
    val adapter = FakeAdapter(CapabilityProfiles.Telegram, "telegram")
    val handle = adapter.send(chat, rendered, "k1")
    val edited = adapter.edit(handle, rendered)
    assertEquals(edited.revision, 1)
    adapter.delete(handle)
    assertEquals(adapter.sent.size, 0)

  test("media honesty: an attachment needs a media profile, and an edit never carries one"):
    val photo = AttachmentRef(MediaKind.Photo, "asset-1", "image/png", "A chart.")
    val withPhoto = RenderedMessage(chunks = List("Your week."), attachment = Some(photo))
    val telegram = FakeAdapter(CapabilityProfiles.Telegram, "telegram")
    val handle = telegram.send(ChatRef("telegram", "dm:u1"), withPhoto, "k1")
    assertEquals(telegram.sent.map(_._2.attachment), List(Some(photo)))
    intercept[ChatError.Unsupported](telegram.edit(handle, withPhoto))
    val console = FakeAdapter(CapabilityProfiles.Console, "console")
    intercept[ChatError.Unsupported](console.send(ChatRef("console", "dm:u1"), withPhoto, "k1"))

  test("capability honesty: ops the profile does not claim raise Unsupported"):
    val console = FakeAdapter(CapabilityProfiles.Console, "console")
    intercept[ChatError.Unsupported](console.edit(MessageHandle("console", "dm:u1", "m1"), rendered))
    intercept[ChatError.Unsupported](console.delete(MessageHandle("console", "dm:u1", "m1")))

  test("failNext throws the injected error once, then recovers"):
    val adapter = FakeAdapter(CapabilityProfiles.Telegram, "telegram")
    adapter.failNext(ChatError.Retryable("boom"))
    intercept[ChatError.Retryable](adapter.send(chat, rendered, "k1"))
    adapter.send(chat, rendered, "k2")
    assertEquals(adapter.ops.size, 1)

  test("resolveChat and renderText follow the profile"):
    val adapter = FakeAdapter(CapabilityProfiles.Telegram, "telegram")
    assertEquals(adapter.resolveChat(PlatformIdentity("telegram", "u1")), ChatRef("telegram", "dm:u1"))
    val long = List(Node.Paragraph(List(Inline.Text("x" * 5000))))
    val chunks = adapter.renderText(long)
    assert(chunks.size == 2 && chunks.forall(_.length <= 4096))

  test("start/stop track lifecycle and the resume cursor"):
    val adapter = FakeAdapter(CapabilityProfiles.Console, "console")
    adapter.start(_ => true, Some("cursor:7"))
    assert(adapter.isRunning)
    assertEquals(adapter.resumeFrom, Some("cursor:7"))
    adapter.stop()
    assert(!adapter.isRunning)

  test("concurrent calls from many threads: every op is recorded once and every handle is distinct"):
    val adapter = FakeAdapter(CapabilityProfiles.Telegram, "telegram")
    val threads = 8
    val perThread = 2000
    val start = java.util.concurrent.CountDownLatch(1)
    val workers = (1 to threads).map: t =>
      Thread
        .ofVirtual()
        .start: () =>
          start.await()
          (1 to perThread).foreach: i =>
            val handle = adapter.send(ChatRef("telegram", s"dm:u$t"), rendered, s"k$t-$i")
            if i % 2 == 0 then adapter.edit(handle, rendered)
            if i % 4 == 0 then adapter.delete(handle)
    start.countDown()
    workers.foreach(_.join(java.time.Duration.ofSeconds(20)))
    assert(workers.forall(!_.isAlive), "a worker hung inside the adapter")
    val sends = adapter.ops.collect { case op: VendorOp.Send => op }
    assertEquals(sends.size, threads * perThread)
    assertEquals(adapter.ops.size, threads * perThread * 7 / 4)
    assertEquals(adapter.sent.size, threads * perThread * 3 / 4)
    assertEquals(adapter.sent.map(_._1.messageId).distinct.size, threads * perThread * 3 / 4)
end FakeAdapterSuite
