package dosegram.core.application.capture

import dosegram.core.domain.insights.TrendPeriod
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ConsentTaps

import java.time.Instant

/** What the user asked for when a consent was missing (BOT_UX BUX-CONS-04). It travels in the buttons of the consent
  * card and runs after the confirming tap, so the user does not repeat the input. `kind` and `argument` are the wire
  * form and must not change for a case once a card with it has been sent.
  */
private[capture] enum Pending(val kind: Int, val argument: Int):
  case WaterCard extends Pending(1, 0)
  case WaterAdd(millilitres: Int) extends Pending(2, millilitres)
  case MoodPrompt extends Pending(3, 0)

  /** `/mood history` after the mood consent (image round 5). Kind 3 is shared; a card sent before it opens the prompt.
    */
  case MoodHistory extends Pending(3, 1)

  /** The blob gallery of `/mood history` (VISUALS IMG-26) after the images consent. */
  case MoodHistoryImage extends Pending(3, 2)

  /** "My mood stickers" (`/mood stickers`) after the images consent. */
  case MoodStickers extends Pending(3, 3)
  case MoodCheckIn(step: Int) extends Pending(4, step)
  case Stats extends Pending(5, 0)

  /** The comparison card of two periods (VISUALS IMG-27) after the images consent. It shares kind 5: the argument is
    * the selection's code, never 0, and a card sent before it carried 0 only.
    */
  case CompareImage(code: Int) extends Pending(5, code)
  case WaterImage extends Pending(6, 0)
  case DayImage extends Pending(7, 0)

  /** The week at a glance of the seven days (VISUALS IMG-19), after the images consent; it shares kind 7. */
  case WeekImage extends Pending(7, 7)

  /** Water of the seven days (VISUALS IMG-20). Kind 7 is shared; the argument tells the stats images apart. */
  case WaterWeekImage extends Pending(7, 20)

  /** Main sleep of the seven nights (VISUALS IMG-21). */
  case SleepWeekImage extends Pending(7, 21)

  /** Mood by weekday over the seven days (VISUALS IMG-22). */
  case MoodWeekdayImage extends Pending(7, 22)

  /** The trends card of 30 or 90 days (VISUALS IMG-23); the argument is the period's days. */
  case TrendsImage(days: Int) extends Pending(7, days)

  /** The rhythm of the day (VISUALS IMG-28) after the images consent. Kind 7 is shared; its argument is no period's
    * days and below [[Pending.MedsImageBase]].
    */
  case RhythmImage extends Pending(7, 28)

  case SleepCard extends Pending(9, 0)

  /** `/sleep history`, the last 30 nights, after the sleep consent. Kind 9 is shared; a card sent before it opens the
    * sleep card.
    */
  case SleepHistory extends Pending(9, 1)

  /** A typed night or nap. Its times do not fit in a button, so it is held, sealed, until the confirming tap (finding 2
    * of the verification of 2026-11-27); a card sent before then opens the sleep card.
    */
  case SleepTyped extends Pending(10, 0)
  case SleepImage extends Pending(11, 0)

  /** The card of the last 30 nights (VISUALS IMG-32) after the images consent. Kind 11 is shared with IMG-12. */
  case SleepHistoryImage extends Pending(11, 1)

  /** `/insights` after the cross-domain consent (`image` false), or its image after the images consent. */
  case Insights(image: Boolean) extends Pending(12, if image then 1 else 0)

  /** The pages of a month after the images consent; the argument is the month's index, `year * 12 + month - 1`. */
  case MonthImage(index: Int) extends Pending(13, index)

  /** The one-year card (VISUALS IMG-30) after the images consent. It shares kind 13: the argument is the year, far
    * below every month index, which starts at `year * 12`.
    */
  case YearImage(year: Int) extends Pending(13, year)

  /** `/food` and its meal buttons. The food cases share kind 14, told apart by the argument: the kind has four bits. A
    * card sent before [[FoodTyped]] existed carries this case for a typed meal, which then opens the food card.
    */
  case FoodCard extends Pending(14, 0)

  case FoodImage extends Pending(14, 1)

  /** A meal-type tap; `code` is the ordinal of the meal type. */
  case FoodLog(code: Int) extends Pending(14, Pending.FoodLogBase + code)

  /** A typed meal; `code` is the ordinal of the meal type. Its words do not fit in a button, so they are held, sealed,
    * until the confirming tap (finding 8 of the verification of 2026-11-14).
    */
  case FoodTyped(code: Int) extends Pending(14, Pending.FoodTypedBase + code)

  /** `/import`: the import card opens after the `import` consent. */
  case ImportCard extends Pending(15, 0)

  /** The per-medication strip of `/stats meds` (VISUALS IMG-07) after the images consent; the argument is the period's
    * days above [[Pending.MedsImageBase]], clear of every other stats image.
    */
  case MedsImage(days: Int) extends Pending(7, Pending.MedsImageBase + days)

  /** A medication command or button; the screen opens after the consent. */
  case Medication(screen: MedicationScreen) extends Pending(8, screen.code)

/** The medication screens a consent can lead to; `command` is the command that opens the screen. The codes are the wire
  * form.
  */
enum MedicationScreen(val code: Int, val command: String):
  case Today extends MedicationScreen(1, "today")
  case Medications extends MedicationScreen(2, "meds")
  case History extends MedicationScreen(3, "history")

private[capture] object Pending:

  def of(kind: Int, argument: Int): Option[Pending] =
    kind match
      case 1  => Some(WaterCard)
      case 2  => Some(WaterAdd(argument))
      case 3  => Some(moodOf(argument))
      case 4  => Some(MoodCheckIn(argument))
      case 5  => Some(if argument == 0 then Stats else CompareImage(argument))
      case 6  => Some(WaterImage)
      case 7  => Some(statsImageOf(argument))
      case 8  => MedicationScreen.values.find(_.code == argument).map(Medication(_))
      case 9  => Some(if argument == SleepHistory.argument then SleepHistory else SleepCard)
      case 10 => Some(SleepTyped)
      case 11 => Some(if argument == SleepHistoryImage.argument then SleepHistoryImage else SleepImage)
      case 12 => Some(Insights(argument == 1))
      case 13 => Some(if argument < YearImageLimit then YearImage(argument) else MonthImage(argument))
      case 14 => foodOf(argument)
      case 15 => Some(ImportCard)
      case _  => None

  /** Kind 7 is every stats image. An argument from a card sent before the week cards existed stays the daily summary.
    */
  private def statsImageOf(argument: Int): Pending =
    argument match
      case WeekImage.argument                                         => WeekImage
      case WaterWeekImage.argument                                    => WaterWeekImage
      case SleepWeekImage.argument                                    => SleepWeekImage
      case MoodWeekdayImage.argument                                  => MoodWeekdayImage
      case RhythmImage.argument                                       => RhythmImage
      case days if TrendPeriod.of(days).exists(_ != TrendPeriod.Week) => TrendsImage(days)
      case days if days > MedsImageBase                               => MedsImage(days - MedsImageBase)
      case _                                                          => DayImage

  private def moodOf(argument: Int): Pending =
    argument match
      case MoodHistory.argument      => MoodHistory
      case MoodHistoryImage.argument => MoodHistoryImage
      case MoodStickers.argument     => MoodStickers
      case _                         => MoodPrompt

  /** An argument of kind 13 below this is a year: the index of January of the year 834 is above it. */
  val YearImageLimit = 10000

  /** The argument of [[MedsImage]] starts above this, far from the stats images below it. */
  val MedsImageBase = 1000

  /** The argument of [[FoodLog]] starts here; below it are [[FoodCard]] (0) and [[FoodImage]] (1). */
  val FoodLogBase = 2

  /** The argument of [[FoodTyped]] starts here, far above every [[FoodLog]] code. */
  val FoodTypedBase = 64

  private def foodOf(argument: Int): Option[Pending] =
    argument match
      case 0                       => Some(FoodCard)
      case 1                       => Some(FoodImage)
      case n if n >= FoodTypedBase => Some(FoodTyped(n - FoodTypedBase))
      case n                       => Some(FoodLog(n - FoodLogBase))

/** The enrollment card and the taps an older card can still send. The codes are the wire form. */
private[capture] enum ConsentStage(val code: Int):
  /** Show the enrollment card (also "Go back" from an older confirmation card). */
  case Ask extends ConsentStage(0)

  /** "I agree": record the consent and run the pending input. */
  case Agree extends ConsentStage(1)

  /** "Confirm" on a card sent before the one-tap enrollment. It still records. */
  case Confirm extends ConsentStage(2)

  /** "Not now". */
  case Decline extends ConsentStage(3)

/** The value of a `consent.step` token: stage in bits 0-1, purpose in bits 2-5, the pending kind in bits 6-9, its
  * argument in bits 10-25 and the minute of the "I agree" tap in bits 26-47. `agreedMinute` is 0 until that tap.
  */
private[capture] final case class ConsentRequest(
    stage: ConsentStage,
    purpose: ConsentPurpose,
    pending: Pending,
    agreedMinute: Int
):

  def value: Long =
    stage.code.toLong | (ConsentRequest.codeOf(purpose).toLong << 2) | (pending.kind.toLong << 6) |
      (pending.argument.toLong << 10) | (agreedMinute.toLong << 26)

  def at(next: ConsentStage): ConsentRequest = copy(stage = next)

  /** The request as an older confirmation card carries it: with the minute of "I agree". */
  def agreedAt(tap: Instant): ConsentRequest = copy(agreedMinute = ConsentRequest.minuteOf(tap))

  /** Both taps for the ledger. The first one comes back to the minute: the token has 22 bits for it, which hold the
    * epoch minute modulo about eight years, and the confirming tap tells which eight years.
    */
  def taps(confirmedAt: Instant): ConsentTaps =
    val confirmedMinute = confirmedAt.getEpochSecond / 60
    val minutesBetween = (confirmedMinute - agreedMinute) & ConsentRequest.MinuteMask
    ConsentTaps(Instant.ofEpochSecond((confirmedMinute - minutesBetween) * 60), confirmedAt)

private[capture] object ConsentRequest:

  private val ArgumentMask = 0xffffL
  private val MinuteMask = 0x3fffffL

  /** A request before the first tap. */
  def asking(purpose: ConsentPurpose, pending: Pending): ConsentRequest =
    ConsentRequest(ConsentStage.Ask, purpose, pending, agreedMinute = 0)

  private def minuteOf(tap: Instant): Int = ((tap.getEpochSecond / 60) & MinuteMask).toInt

  /** The purposes a chat consent exists for; the numbers are the wire form. */
  private val purposeCodes: Map[ConsentPurpose, Int] = Map(
    ConsentPurpose.Medication -> 1,
    ConsentPurpose.Hydration -> 2,
    ConsentPurpose.Mood -> 3,
    ConsentPurpose.CrossDomainPatterns -> 4,
    ConsentPurpose.ImagesInChat -> 5,
    ConsentPurpose.Sleep -> 6,
    ConsentPurpose.Nutrition -> 7,
    ConsentPurpose.Import -> 8
  )

  def codeOf(purpose: ConsentPurpose): Int = purposeCodes(purpose)

  def purposeOf(code: Long): Option[ConsentPurpose] = purposeCodes.collectFirst { case (purpose, `code`) => purpose }

  def of(value: Long): Option[ConsentRequest] =
    for
      stage <- ConsentStage.values.find(_.code == (value & 0x3L))
      purpose <- purposeOf((value >> 2) & 0xfL)
      pending <- Pending.of(((value >> 6) & 0xfL).toInt, ((value >> 10) & ArgumentMask).toInt)
    yield ConsentRequest(stage, purpose, pending, ((value >> 26) & MinuteMask).toInt)
