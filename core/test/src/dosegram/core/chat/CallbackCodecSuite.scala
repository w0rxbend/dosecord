package dosegram.core.chat

import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec


import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class CallbackCodecSuite extends munit.ScalaCheckSuite:

  private val urlEncoder = Base64.getUrlEncoder.withoutPadding()
  private val urlDecoder = Base64.getUrlDecoder

  private val genKeyBytes: Gen[Array[Byte]] =
    Gen.containerOfN[Array, Byte](32, Gen.choose(0, 255).map(_.toByte))

  private val genKey: Gen[CallbackKey] =
    for
      id <- Gen.choose(0, 15)
      bytes <- genKeyBytes
    yield CallbackKey(id, bytes)

  private val genKeys: Gen[CallbackKeys] =
    for
      current <- genKey
      overlap <- Gen.option(
        for
          id <- Gen.choose(0, 15).suchThat(_ != current.id)
          bytes <- genKeyBytes
        yield CallbackKey(id, bytes)
      )
    yield CallbackKeys(current, overlap)

  private val genDualKeys: Gen[(CallbackKey, CallbackKey)] =
    for
      a <- genKey
      b <- genKey.suchThat(_.id != a.id)
    yield (a, b)

  private val genPayload: Gen[(CallbackMode, ActionEntry, UUID, Long)] =
    for
      mode <- Gen.oneOf(CallbackMode.values.toList)
      action <- Gen.oneOf(ActionRegistry.entries)
      subject <- Gen.uuid
      value <- Gen.choose(0L, CallbackCodec.MaxValue)
    yield (mode, action, subject, value)

  private def codec(keys: CallbackKeys): CallbackCodec = CallbackCodec(keys)

  private def encodeWith(c: CallbackCodec, p: (CallbackMode, ActionEntry, UUID, Long)): CallbackToken =
    c.encode(p._1, p._2, p._3, p._4)

  private def rawOf(token: CallbackToken): Array[Byte] = urlDecoder.decode(token.wire.substring(3))

  private def wireOf(raw: Array[Byte]): String = "dc:" + urlEncoder.encodeToString(raw)

  private def expected(p: (CallbackMode, ActionEntry, UUID, Long)): Either[CallbackError, CallbackPayload] =
    Right(CallbackPayload(p._1, p._2, p._3, p._4))

  private def macOf(key: CallbackKey, data: Array[Byte]): Array[Byte] =
    val m = Mac.getInstance("HmacSHA256")
    m.init(SecretKeySpec(key.bytes, "HmacSHA256"))
    m.doFinal(data).take(CallbackCodec.MacLength)

  private def signRaw(key: CallbackKey, raw: Array[Byte]): Array[Byte] =
    System.arraycopy(
      macOf(key, raw.slice(0, CallbackCodec.MacOffset)),
      0,
      raw,
      CallbackCodec.MacOffset,
      CallbackCodec.MacLength
    )
    raw

  property("every valid token matches ^dc:[A-Za-z0-9_-]{46}$"):
    forAll(genKeys, genPayload) { (keys, p) =>
      val token = encodeWith(codec(keys), p)
      CallbackCodec.WirePattern.matches(token.wire) &&
      token.wire.startsWith("dc:") &&
      token.wire.length == CallbackCodec.WireLength &&
      rawOf(token).length == CallbackCodec.RawLength
    }

  property("every valid token fits Telegram's 64 bytes"):
    forAll(genKeys, genPayload) { (keys, p) =>
      val wire = encodeWith(codec(keys), p).wire
      wire.getBytes(StandardCharsets.UTF_8).length <= 64
    }

  property("tokens round-trip through encode/decode"):
    forAll(genKeys, genPayload) { (keys, p) =>
      codec(keys).decode(encodeWith(codec(keys), p).wire) == expected(p)
    }

  property("any single-bit tamper is rejected under both active key ids"):
    forAll(genDualKeys, genPayload, Gen.choose(0, CallbackCodec.RawLength * 8 - 1)) { case ((a, b), p, bit) =>
      val dual = codec(CallbackKeys(a, Some(b)))
      def rejectedAfterFlip(token: CallbackToken): Boolean =
        val raw = rawOf(token)
        raw(bit / 8) = (raw(bit / 8) ^ (1 << (bit % 8))).toByte
        dual.decode(wireOf(raw)).isLeft
      // Token signed with the current key and token signed with the overlap key.
      rejectedAfterFlip(encodeWith(dual, p)) &&
      rejectedAfterFlip(encodeWith(codec(CallbackKeys(b, None)), p))
    }

  property("tokens signed with the previous key verify during overlap and fail after retirement"):
    forAll(genDualKeys, genPayload) { case ((oldKey, newKey), p) =>
      val token = encodeWith(codec(CallbackKeys(oldKey, None)), p)
      codec(CallbackKeys(newKey, Some(oldKey))).decode(token.wire) == expected(p) &&
      codec(CallbackKeys(newKey, None)).decode(token.wire).isLeft
    }

  property("arbitrary strings never decode"):
    forAll(genKeys, Gen.alphaNumStr) { (keys, s) =>
      codec(keys).decode(s).isLeft
    }

  test("34-byte layout matches DESIGN.md section 4.4"):
    val key = CallbackKey(1, Array.tabulate(32)(_.toByte))
    val c = codec(CallbackKeys(key, None))
    val subject = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
    val action = ActionRegistry.byName("dose.snooze").get
    val token = c.encode(CallbackMode.Direct, action, subject, 30)
    assertEquals(token.wire.length, 49)
    val raw = rawOf(token)
    assertEquals(raw.length, 34)
    assertEquals((raw(0) & 0xf0) >>> 4, 1, clue = "version nibble")
    assertEquals(raw(0) & 0x0f, 1, clue = "key id nibble")
    assertEquals(raw(1) & 0xff, 0, clue = "mode byte")
    assertEquals(((raw(2) & 0xff) << 8) | (raw(3) & 0xff), action.id, clue = "action UInt16")
    assertEquals(
      raw.slice(4, 20).map(b => f"${b & 0xff}%02x").mkString,
      "00112233445566778899aabbccddeeff",
      clue = "subject UUID"
    )
    assertEquals(raw.slice(20, 26).toList, List[Byte](0, 0, 0, 0, 0, 30), clue = "6-byte value, zero-padded")
    assertEquals(raw.slice(26, 34).toList, macOf(key, raw.slice(0, 26)).toList, clue = "8-byte HMAC-SHA256 tag")
    assertEquals(c.decode(token.wire), Right(CallbackPayload(CallbackMode.Direct, action, subject, 30)))

  test("encode signs with the current key id"):
    val a = CallbackKey(3, Array.tabulate(32)(i => (i + 1).toByte))
    val b = CallbackKey(7, Array.tabulate(32)(i => (i + 2).toByte))
    val raw = rawOf(
      encodeWith(
        codec(CallbackKeys(a, Some(b))),
        (CallbackMode.Slot, ActionRegistry.entries.head, UUID.randomUUID(), 0L)
      )
    )
    assertEquals(raw(0) & 0x0f, 3)

  test("malformed wires are rejected"):
    val c = codec(CallbackKeys(CallbackKey(0, Array.tabulate(32)(_.toByte)), None))
    val good = c.encode(CallbackMode.Direct, ActionRegistry.entries.head, UUID.randomUUID(), 0L).wire
    assertEquals(c.decode(good.substring(2)), Left(CallbackError.Malformed))
    assertEquals(c.decode("xx:" + good.substring(3)), Left(CallbackError.Malformed))
    assertEquals(c.decode(good.dropRight(1)), Left(CallbackError.Malformed))
    assertEquals(c.decode(good + "A"), Left(CallbackError.Malformed))
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    val altLast = alphabet(alphabet.indexOf(good.last) ^ 1)
    assertEquals(
      c.decode(good.dropRight(1) + altLast.toString),
      Left(CallbackError.Malformed),
      clue = "non-canonical pad bits"
    )

  test("tamper outcomes are distinguished"):
    val key0 = CallbackKey(0, Array.tabulate(32)(i => (i + 3).toByte))
    val key1 = CallbackKey(1, Array.tabulate(32)(i => (i + 4).toByte))
    val c = codec(CallbackKeys(key0, Some(key1)))
    val token = c.encode(CallbackMode.Direct, ActionRegistry.entries.head, UUID.randomUUID(), 0L)
    val raw = rawOf(token)
    val payloadFlip = raw.clone()
    payloadFlip(10) = (payloadFlip(10) ^ 1).toByte
    assertEquals(c.decode(wireOf(payloadFlip)), Left(CallbackError.BadMac))
    val macFlip = raw.clone()
    macFlip(26) = (macFlip(26) ^ 1).toByte
    assertEquals(c.decode(wireOf(macFlip)), Left(CallbackError.BadMac))
    val unknownKey = raw.clone()
    unknownKey(0) = ((1 << 4) | 5).toByte
    assertEquals(c.decode(wireOf(unknownKey)), Left(CallbackError.UnknownKeyId(5)))
    val badVersion = raw.clone()
    badVersion(0) = ((2 << 4) | 0).toByte
    assertEquals(c.decode(wireOf(badVersion)), Left(CallbackError.UnsupportedVersion(2)))

  test("signed payloads with an unknown mode or action are rejected"):
    val key = CallbackKey(0, Array.tabulate(32)(i => (i + 5).toByte))
    val c = codec(CallbackKeys(key, None))
    val raw = rawOf(c.encode(CallbackMode.Direct, ActionRegistry.entries.head, UUID.randomUUID(), 0L))
    val badMode = raw.clone()
    badMode(1) = 7
    assertEquals(c.decode(wireOf(signRaw(key, badMode))), Left(CallbackError.UnknownMode(7)))
    val badAction = raw.clone()
    badAction(2) = 0x7f.toByte
    badAction(3) = 0x7f.toByte
    assertEquals(c.decode(wireOf(signRaw(key, badAction))), Left(CallbackError.UnknownAction(0x7f7f)))

  test("registry matches the DESIGN.md section 4.4 action list"):
    assertEquals(
      ActionRegistry.entries.map(e => e.id -> e.name).toMap,
      Map(
        1 -> "dose.taken",
        2 -> "dose.snooze",
        3 -> "dose.skip",
        4 -> "dose.undo",
        5 -> "dose.note",
        6 -> "dose.correct",
        7 -> "dose.keep_missed",
        8 -> "dose.log",
        20 -> "menu.open",
        21 -> "menu.open_form",
        30 -> "wizard.step",
        31 -> "wizard.text_step",
        32 -> "wizard.confirm",
        40 -> "link.confirm",
        // The capture surface (BOT_UX sections 5.5, 11.2, 11.4, 12.5): ids are wire form and never change.
        50 -> "consent.step",
        51 -> "consent.withdraw",
        60 -> "water.add",
        61 -> "water.undo",
        62 -> "water.goal",
        63 -> "water.goal_ask",
        64 -> "water.image",
        70 -> "mood.checkin",
        71 -> "mood.energy",
        72 -> "mood.undo",
        80 -> "stats.show",
        81 -> "stats.image",
        90 -> "sleep.start",
        91 -> "sleep.up",
        92 -> "sleep.rate",
        93 -> "sleep.undo",
        94 -> "sleep.start_undo",
        95 -> "sleep.image",
        // Prompts and the /reminders hub (ADR-023).
        100 -> "prompt.water_add",
        101 -> "prompt.snooze",
        102 -> "prompt.pause_today",
        103 -> "prompt.sleep",
        110 -> "reminders.hub",
        111 -> "reminders.kind",
        112 -> "reminders.preview",
        113 -> "reminders.apply",
        114 -> "reminders.off",
        115 -> "reminders.pause_all",
        116 -> "reminders.day",
        // Meals (BOT_UX section 11.3).
        170 -> "food.log",
        171 -> "food.undo",
        172 -> "food.image",
        173 -> "prompt.meal",
        // Analytics: the month in /stats, /insights, and "Stop these" on a scheduled report.
        190 -> "stats.month",
        191 -> "stats.month_image",
        192 -> "insights.show",
        193 -> "insights.image",
        194 -> "insights.compare",
        195 -> "reminders.report_stop",
        // The export (BOT_UX section 20.2, ROADMAP G3.10, G10.4).
        210 -> "export.start",
        211 -> "export.confirm",
        212 -> "export.cancel",
        213 -> "export.summary",
        214 -> "export.send_ask",
        215 -> "export.send_agree",
        216 -> "export.send",
        // Medication depth (ROADMAP G9.10, G9.12): refill, pause for days, as-needed limits.
        250 -> "refill.add",
        251 -> "refill.card",
        252 -> "refill.stop",
        253 -> "med.pause_for",
        254 -> "take.limit_confirm",
        255 -> "take.limit_cancel",
        // The language choice (ROADMAP G2.22).
        270 -> "language.open",
        271 -> "language.set",
        300 -> "privacy.delete_menu",
        301 -> "privacy.delete_domain_ask",
        302 -> "privacy.delete_domain",
        303 -> "privacy.keep",
        304 -> "privacy.delete_account_ask",
        305 -> "privacy.delete_account_confirm",
        306 -> "privacy.delete_account",
        // Imports (ROADMAP G10.5).
        340 -> "import.template",
        // Sleep, food and report depth (ROADMAP G7.2, G9.2).
        360 -> "sleep.nap",
        361 -> "sleep.bedtime",
        362 -> "sleep.adjust",
        363 -> "sleep.adjust_save",
        364 -> "sleep.adjust_cancel",
        365 -> "reminders.report_resume",
        366 -> "reminders.report_offer_yes",
        367 -> "reminders.report_offer_no",
        368 -> "reminders.counts",
        369 -> "stats.share",
        370 -> "stats.share_send",
        411 -> "stats.trends",
        // Meals changed in chat (review of 2026-11-27).
        412 -> "food.recent",
        413 -> "food.pick",
        414 -> "food.edit",
        415 -> "food.delete",
        416 -> "food.restore",
        // Analytics in chat (supervisor decision, 2026-11-27).
        442 -> "stats.meds",
        443 -> "stats.meds_image",
        // Image round 5 (supervisor decision, 2026-11-28).
        474 -> "mood.history_image",
        // Analytics round 6 (supervisor decision, 2026-11-28).
        505 -> "stats.year",
        506 -> "stats.year_image",
        507 -> "whatsnew.switch",
        518 -> "settings.open",
        519 -> "settings.language",
        520 -> "settings.theme",
        521 -> "settings.discreet",
        522 -> "settings.animated",
        523 -> "settings.counts",
        524 -> "settings.whatsnew",
        525 -> "settings.day",
        526 -> "settings.anchor_pick",
        527 -> "settings.anchor_set",
        528 -> "settings.work_pick",
        529 -> "settings.work_set",
        530 -> "settings.quiet_pick",
        531 -> "settings.quiet_set",
        532 -> "settings.timezone",
        533 -> "settings.privacy",
        564 -> "settings.summary_pick",
        565 -> "settings.summary_set",
        // Two periods compared (supervisor decision, 2026-11-28).
        576 -> "stats.compare",
        577 -> "stats.compare_image",
        578 -> "stats.compare_pick",
        // The rhythm of the day (supervisor decision, 2026-11-28).
        589 -> "stats.rhythm",
        590 -> "stats.rhythm_image",
        // The record summary, version 2 (supervisor decision, 2026-11-28).
        601 -> "export.summary_month",
        602 -> "export.summary_names",
        603 -> "export.summary_make",
        // The month in motion (supervisor decision, 2026-11-28).
        614 -> "settings.recaps",
        // The last 30 nights (supervisor decision, 2026-11-28).
        625 -> "sleep.history",
        626 -> "sleep.history_image",
        // The region of the settings card (ROADMAP G2.8).
        645 -> "settings.region_pick",
        646 -> "settings.region_set"
      )
    )

  test("only wizard actions are bound to a session"):
    assert(ActionRegistry.entries.filter(_.name.startsWith("wizard.")).forall(_.requiresSession))
    assert(ActionRegistry.entries.filter(_.name.startsWith("dose.")).forall(!_.requiresSession))
end CallbackCodecSuite
