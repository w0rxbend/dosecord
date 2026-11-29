package dosegram.core.application.capture

import dosegram.core.chat.CallbackCodec
import dosegram.core.domain.hydration.HydrationBounds
import dosegram.core.domain.insights.CompareSelection
import dosegram.core.ports.ConsentPurpose
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

/** The value of a `consent.step` token carries the stage, the purpose and the pending input (BOT_UX BUX-CONS-04). It
  * must survive the round trip through the 48-bit value of a callback token for every input the chat can keep.
  */
class ConsentRequestSuite extends munit.ScalaCheckSuite:

  private val pendings: Gen[Pending] = Gen.oneOf(
    Gen.const(Pending.WaterCard),
    Gen.choose(HydrationBounds.MinEntryMl, HydrationBounds.MaxEntryMl).map(Pending.WaterAdd(_)),
    Gen.const(Pending.MoodPrompt),
    Gen.const(Pending.MoodHistory),
    Gen.const(Pending.MoodHistoryImage),
    Gen.choose(1, 5).map(Pending.MoodCheckIn(_)),
    Gen.const(Pending.Stats),
    Gen.const(Pending.WaterImage),
    Gen.const(Pending.DayImage),
    Gen.oneOf(MedicationScreen.values.toSeq).map(Pending.Medication(_)),
    Gen.const(Pending.SleepCard),
    Gen.const(Pending.SleepTyped),
    Gen.const(Pending.SleepImage),
    Gen.oneOf(true, false).map(Pending.Insights(_)),
    Gen.choose(2000 * 12, 2100 * 12).map(Pending.MonthImage(_)),
    Gen.choose(2000, 2100).map(Pending.YearImage(_)),
    // Two periods compared (supervisor decision, 2026-11-28): the fixed pairs and every pair of months.
    Gen.oneOf(
      Gen.oneOf(CompareSelection.Weeks, CompareSelection.Months),
      for
        first <- Gen.choose(0, 249)
        second <- Gen.choose(0, 249).suchThat(_ != first)
      yield CompareSelection
        .twoMonths(
          CompareSelection.FirstMonth.plusMonths(first.toLong),
          CompareSelection.FirstMonth.plusMonths(second.toLong)
        )
        .get
    ).map(selection => Pending.CompareImage(selection.code)),
    Gen.const(Pending.RhythmImage),
    Gen.const(Pending.SleepHistory),
    Gen.const(Pending.SleepHistoryImage),
    Gen.const(Pending.FoodCard),
    Gen.const(Pending.FoodImage),
    Gen.choose(0, 3).map(Pending.FoodLog(_))
  )

  private val requests: Gen[ConsentRequest] =
    for
      stage <- Gen.oneOf(ConsentStage.values.toSeq)
      purpose <- Gen.oneOf(ConsentPurpose.values.toSeq)
      pending <- pendings
      agreedMinute <- Gen.choose(0, (1 << 22) - 1)
    yield ConsentRequest(stage, purpose, pending, agreedMinute)

  property("a request survives the round trip through a token value"):
    forAll(requests): request =>
      assert(request.value >= 0 && request.value <= CallbackCodec.MaxValue, s"value ${request.value}")
      assertEquals(ConsentRequest.of(request.value), Some(request))

  test("every purpose of the ledger has a wire code, and the codes are distinct"):
    val codes = ConsentPurpose.values.toList.map(ConsentRequest.codeOf)
    assertEquals(codes.distinct, codes)
    ConsentPurpose.values.foreach(purpose =>
      assertEquals(ConsentRequest.purposeOf(ConsentRequest.codeOf(purpose).toLong), Some(purpose))
    )

  test("a value with an unknown purpose or pending kind is no request"):
    assertEquals(ConsentRequest.of(0L), None)
    // Every pending kind from 1 to 15 is used (15 is the import card, ROADMAP G10.5); kind 0 is none.
    assertEquals(ConsentRequest.of(ConsentRequest.asking(ConsentPurpose.Mood, Pending.Stats).value & ~(0xfL << 6)), None)

  test("both taps come back from the token: the first to the minute, never after the confirming one"):
    val agreed = java.time.Instant.parse("2026-11-13T09:41:27Z")
    val request = ConsentRequest.asking(ConsentPurpose.Medication, Pending.Stats).agreedAt(agreed)
    val sameMinute = ConsentRequest.of(request.value).get.taps(agreed.plusSeconds(20))
    assertEquals(sameMinute.agreedAt, java.time.Instant.parse("2026-11-13T09:41:00Z"))
    assertEquals(sameMinute.confirmedAt, agreed.plusSeconds(20))
    val nextDay = request.taps(agreed.plusSeconds(86400))
    assertEquals(nextDay.agreedAt, java.time.Instant.parse("2026-11-13T09:41:00Z"))
