package dosegram.core.domain.copy

import dosegram.core.domain.hydration.DrinkType
import dosegram.core.domain.hydration.EnteredAmount
import dosegram.core.domain.hydration.HydrationBounds
import dosegram.core.domain.hydration.HydrationUnit
import dosegram.core.domain.hydration.WaterAmount
import dosegram.core.domain.insights.GoalProgress
import dosegram.core.domain.insights.HydrationDay

/** Water copy for the chat (BOT_UX section 11.2 and the transcript of section 21.7). Every line states what was logged
  * against the user's own goal: no line suggests an amount or comments on a total (PRODUCT_SPEC section 8.8).
  */
object WaterCopy:

  def goalAsk =
    tr(
      "Set a daily amount to count towards? Pick any amount that suits you. Dosegram does not recommend an amount.",
      "Задати денну кількість, до якої рахувати? Виберіть будь-яку зручну для вас — Dosegram не підказує, скільки пити."
    )
  def NoGoal = tr("No goal", "Без цілі")
  def Goal = tr("Goal", "Ціль")
  def ShowAsImage = tr("Show as image", "Показати як зображення")
  def nothingLogged = tr("Water today: nothing logged yet.", "Вода сьогодні: поки нічого не записано.")
  def usage = tr("Send an amount, for example /water 300.", "Надішліть кількість, наприклад /water 300.")
  def undoWindowPassed = tr("The undo window has passed.", "Час на скасування минув.")
  def unknownEntry = tr("This entry is no longer there.", "Цього запису вже немає.")
  def imageUnavailable = tr(
    "The image is not available right now. The figures above are complete.",
    "Зображення зараз недоступне. Цифри вище повні."
  )
  def imageNeedsGoal = tr(
    "The image shows progress to your own goal. Set one with Goal first.",
    "Зображення показує, наскільки ви наблизилися до власної цілі. Спершу задайте її кнопкою «Ціль»."
  )

  /** `water.too_much`: the bound is an input-error guard, not guidance. */
  def tooMuch = tr(
    s"One entry can be at most ${HydrationBounds.MaxEntryMl} ml. Send a smaller amount.",
    s"Один запис може мати щонайбільше ${HydrationBounds.MaxEntryMl} мл. Надішліть меншу кількість."
  )

  def preset(millilitres: Int): String = tr(s"+ $millilitres ml", s"+ $millilitres мл")
  def goalChoice(millilitres: Int): String = volume(millilitres)

  /** Under the goal question when an amount was typed before the consent: it waits for the choice, so say so. */
  def goalPending(millilitres: Int): String =
    tr(
      s"Your $millilitres ml is saved as soon as you pick one.",
      s"$millilitres мл буде записано, щойно ви виберете."
    )

  /** A volume in litres with its unit: "1.25 l", "2.0 l". */
  def volume(millilitres: Int): String =
    tr(s"${StatsCopy.dayLitres(millilitres)} l", s"${StatsCopy.dayLitres(millilitres)} л")

  /** The accessible name of the vessel: the value, the goal and the percent in words (MINI_APP MA-HYD-2). */
  def vesselName(progress: GoalProgress): String =
    tr(
      s"Water: ${StatsCopy.dayLitres(progress.totalMl)} of ${StatsCopy.dayLitres(progress.goalMl)} litres, " +
        s"${progress.percent} percent",
      s"Вода: ${StatsCopy.dayLitres(progress.totalMl)} л з ${StatsCopy.dayLitres(progress.goalMl)} л, " +
        UkNouns.Percent.count(progress.percent.toLong)
    )
  def dailyLimit(limit: Int): String =
    tr(
      s"A day holds at most $limit water entries.",
      s"За день можна зробити щонайбільше ${UkNouns.Entries.count(limit)} води."
    )

  /** The water card of `/water`. */
  def card(day: HydrationDay): String =
    if day.entries == 0 then nothingLogged else tr(s"Water today: ${figures(day)}", s"Вода сьогодні: ${figures(day)}")

  /** `water.added`: the echo names the amount and the new daily total; "Daily goal reached." is said once. Water logged
    * in millilitres keeps the sentence the chat already sends. Fluid ounces, and any other drink, name what was logged.
    */
  def added(millilitres: Int, day: HydrationDay, goalReachedNow: Boolean): String =
    val reached = if goalReachedNow then tr(" Daily goal reached.", " Денну ціль досягнуто.") else ""
    tr(
      s"Water +$millilitres ml. Today: ${figures(day)}.$reached",
      s"Вода +$millilitres мл. Сьогодні: ${figures(day)}.$reached"
    )

  def added(amount: WaterAmount, drink: DrinkType, day: HydrationDay, goalReachedNow: Boolean): String =
    if drink == DrinkType.Water && amount.entered.unit != HydrationUnit.FluidOunce then
      added(amount.millilitres, day, goalReachedNow)
    else
      val reached = if goalReachedNow then tr(" Daily goal reached.", " Денну ціль досягнуто.") else ""
      val name = drinkName(drink)
      val quantity = quantityText(amount)
      tr(
        s"$name +$quantity. Today: ${figures(day)}.$reached",
        s"$name +$quantity. Сьогодні: ${figures(day)}.$reached"
      )

  /** The entry line of a list: the entered fluid ounces, otherwise the millilitres. A drink other than water is named.
    * Nothing here rates the drink.
    */
  def entryLine(amount: WaterAmount, drink: DrinkType): String =
    val quantity = quantityText(amount)
    if drink == DrinkType.Water then quantity else s"${drinkName(drink)} $quantity"

  def drinkName(drink: DrinkType): String =
    drink match
      case DrinkType.Water     => tr("Water", "Вода")
      case DrinkType.Tea       => tr("Tea", "Чай")
      case DrinkType.Coffee    => tr("Coffee", "Кава")
      case DrinkType.Juice     => tr("Juice", "Сік")
      case DrinkType.Milk      => tr("Milk", "Молоко")
      case DrinkType.SoftDrink => tr("Soft drink", "Газованка")
      case DrinkType.Other     => tr("Other", "Інше")

  private def quantityText(amount: WaterAmount): String =
    amount.entered.unit match
      case HydrationUnit.FluidOunce =>
        val number = amount.entered.value.bigDecimal.stripTrailingZeros.toPlainString
        tr(s"$number fl oz", s"$number рід. унц.")
      case _ => tr(s"${amount.millilitres} ml", s"${amount.millilitres} мл")

  def undone(day: HydrationDay): String =
    tr(s"Undone. Water today: ${figures(day)}.", s"Скасовано. Вода сьогодні: ${figures(day)}.")

  def goalSet(millilitres: Option[Int]): String =
    millilitres
      .map(goal => tr(s"Daily goal: ${goalChoice(goal)}.", s"Денна ціль: ${goalChoice(goal)}."))
      .getOrElse(tr("No daily goal.", "Без денної цілі."))

  /** The figures of a day without the domain name in front, for a surface that shows the domain as a heading. */
  def figures(day: HydrationDay): String =
    day.progress match
      case Some(progress) =>
        tr(
          s"${StatsCopy.dayLitres(progress.totalMl)} of ${StatsCopy.dayLitres(progress.goalMl)} l (${progress.percent}%)",
          s"${StatsCopy.dayLitres(progress.totalMl)} з ${StatsCopy.dayLitres(progress.goalMl)} л (${progress.percent}%)"
        )
      case None => tr(s"${StatsCopy.dayLitres(day.totalMl)} l", s"${StatsCopy.dayLitres(day.totalMl)} л")

  private def sampleDay = HydrationDay(totalMl = 1250, entries = 4, goalMl = Some(2000))

  def entries: List[CopyEntry] = List(
    CopyEntry("water.goal.ask", goalAsk),
    CopyEntry("water.goal.pending", goalPending(250)),
    CopyEntry("water.goal.none", NoGoal),
    CopyEntry("water.goal.button", Goal),
    CopyEntry("water.goal.choice", goalChoice(2000)),
    CopyEntry("water.vessel.name", vesselName(GoalProgress(1250, 2000))),
    CopyEntry("water.goal.set", goalSet(Some(2000))),
    CopyEntry("water.goal.unset", goalSet(None)),
    CopyEntry("water.show_as_image", ShowAsImage),
    CopyEntry("water.nothing_logged", nothingLogged),
    CopyEntry("water.usage", usage),
    CopyEntry("water.undo_window_passed", undoWindowPassed),
    CopyEntry("water.unknown_entry", unknownEntry),
    CopyEntry("water.image_unavailable", imageUnavailable),
    CopyEntry("water.image_needs_goal", imageNeedsGoal),
    CopyEntry("water.too_much", tooMuch),
    CopyEntry("water.preset", preset(250)),
    CopyEntry("water.daily_limit", dailyLimit(HydrationBounds.MaxEntriesPerDay)),
    CopyEntry("water.card", card(sampleDay)),
    CopyEntry("water.card.no_goal", card(sampleDay.copy(goalMl = None))),
    CopyEntry("water.added", added(250, sampleDay, goalReachedNow = false)),
    CopyEntry("water.added.goal_reached", added(500, sampleDay.copy(totalMl = 2000), goalReachedNow = true)),
    CopyEntry("water.added.floz", added(SampleOunces, DrinkType.Water, sampleDay, goalReachedNow = false)),
    CopyEntry("water.added.tea", added(SampleTea, DrinkType.Tea, sampleDay, goalReachedNow = false)),
    CopyEntry("water.entry.floz", entryLine(SampleOunces, DrinkType.Water)),
    CopyEntry("water.entry.tea", entryLine(SampleTea, DrinkType.Tea)),
    CopyEntry("water.drink.water", drinkName(DrinkType.Water)),
    CopyEntry("water.drink.tea", drinkName(DrinkType.Tea)),
    CopyEntry("water.drink.coffee", drinkName(DrinkType.Coffee)),
    CopyEntry("water.drink.juice", drinkName(DrinkType.Juice)),
    CopyEntry("water.drink.milk", drinkName(DrinkType.Milk)),
    CopyEntry("water.drink.soft", drinkName(DrinkType.SoftDrink)),
    CopyEntry("water.drink.other", drinkName(DrinkType.Other)),
    CopyEntry("water.undone", undone(sampleDay))
  )

  private val SampleOunces = WaterAmount(355, EnteredAmount(BigDecimal(12), HydrationUnit.FluidOunce))
  private val SampleTea = WaterAmount(200, EnteredAmount(BigDecimal(200), HydrationUnit.Millilitre))
end WaterCopy
