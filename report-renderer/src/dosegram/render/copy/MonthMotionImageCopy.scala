package dosegram.render.copy

import dosegram.render.card.MonthMotionData
import dosegram.render.card.MotionSeries

/** The words of the month in motion (VISUALS IMG-31, supervisor decision, 2026-11-28), one block per language. Every
  * sentence records what was logged; none ranks a day, scores the month or names a cause.
  */
trait MonthMotionImageCopy:
  def title: String

  /** The counter of the day the blob has reached. */
  def dayCounter(day: Int, total: Int): String
  def checkInMark: String
  def nightMark: String

  /** The figures of the closing frame, one per shown area. */
  def moodValue(checkInDays: Int): String
  def waterValue(water: MotionSeries): String
  def sleepValue(sleep: MotionSeries): String

  /** The text equivalent: the month, its days with records and the closing figures. */
  def text(data: MonthMotionData): String

  /** The generic caption and the closing line of the discreet form, which draws no value. */
  def discreet: String

object EnglishMonthMotionImageCopy extends MonthMotionImageCopy:
  private val copy = EnglishImageCopy

  def title: String = "Your month in motion"
  def dayCounter(day: Int, total: Int): String = s"Day $day of $total"
  def checkInMark: String = "Day with a check-in"
  def nightMark: String = "Night recorded"
  def moodValue(checkInDays: Int): String = copy.checkInDays(checkInDays)

  def waterValue(water: MotionSeries): String =
    water.mean.fold(plural(water.recordedDays, "day"))(ml =>
      s"${copy.litresAmount(ml)} a day on average, ${plural(water.recordedDays, "day")}"
    )

  def sleepValue(sleep: MotionSeries): String =
    sleep.mean.fold(plural(sleep.recordedDays, "night"))(minutes =>
      s"${copy.duration(minutes)} on average, ${plural(sleep.recordedDays, "night")}"
    )

  def text(data: MonthMotionData): String =
    val areas = data.mood.map(mood => s"Mood: ${moodValue(mood.checkInDays)}.").toList ++
      data.water.map(water => s"Water: ${waterValue(water)}.") ++
      data.sleep.map(sleep => s"Sleep: ${sleepValue(sleep)}.")
    val fact = s"${copy.posterFact(data.daysWithRecords, data.dayCount)}."
    (s"${copy.monthYear(data.month)}, your month in motion." :: fact.capitalize :: areas).mkString(" ")

  def discreet: String = "Your month in motion."

  private def plural(n: Int, noun: String): String = if n == 1 then s"1 $noun" else s"$n ${noun}s"

object UkrainianMonthMotionImageCopy extends MonthMotionImageCopy:
  private val copy = UkrainianImageCopy

  def title: String = "Ваш місяць у русі"
  def dayCounter(day: Int, total: Int): String = s"День $day з $total"
  def checkInMark: String = "День із позначкою"
  def nightMark: String = "Ніч записано"
  def moodValue(checkInDays: Int): String = copy.checkInDays(checkInDays)

  def waterValue(water: MotionSeries): String =
    val days = counted(water.recordedDays, "день", "дні", "днів")
    water.mean.fold(days)(ml => s"у середньому ${copy.litresAmount(ml)} на день, $days")

  def sleepValue(sleep: MotionSeries): String =
    val nights = counted(sleep.recordedDays, "ніч", "ночі", "ночей")
    sleep.mean.fold(nights)(minutes => s"у середньому ${copy.duration(minutes)}, $nights")

  def text(data: MonthMotionData): String =
    val areas = data.mood.map(mood => s"Настрій: ${moodValue(mood.checkInDays)}.").toList ++
      data.water.map(water => s"Вода: ${waterValue(water)}.") ++
      data.sleep.map(sleep => s"Сон: ${sleepValue(sleep)}.")
    val fact = s"${copy.posterFact(data.daysWithRecords, data.dayCount)}."
    (s"${copy.monthYear(data.month)}, ваш місяць у русі." :: fact :: areas).mkString(" ")

  def discreet: String = "Ваш місяць у русі."

  /** The CLDR plural form of Ukrainian whole numbers. */
  private def counted(n: Int, one: String, few: String, many: String): String =
    val (last, lastTwo) = (Math.abs(n) % 10, Math.abs(n) % 100)
    val word =
      if last == 1 && lastTwo != 11 then one
      else if last >= 2 && last <= 4 && (lastTwo < 12 || lastTwo > 14) then few
      else many
    s"$n $word"
