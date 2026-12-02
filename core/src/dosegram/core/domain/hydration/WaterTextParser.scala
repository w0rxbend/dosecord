package dosegram.core.domain.hydration

import java.util.Locale
import scala.util.matching.Regex

/** What a line of text says about a drink (BOT_UX section 11.2). */
enum WaterText:
  /** An unambiguous amount inside the bounds: recorded at once. */
  case Amount(amount: WaterAmount, drink: DrinkType)

  /** An amount outside 1 to 5000 ml: refused with the bounds, nothing recorded. */
  case OutOfBounds

  /** A number without a unit: nothing recorded, the bot asks. */
  case MissingUnit

  /** Not an amount of water. */
  case NotWater

/** The deterministic drink grammar of BOT_UX section 11.2 (ROADMAP G5.3b, G9.13). No model is involved (PRODUCT_SPEC
  * R-HYD-8). A drink word may lead or follow the amount. "250 ml of tea" is not this grammar.
  *
  * {{{
  * line   = [ lead ] amount [ drink ]  /  [ lead ] number
  * amount = number unit  /  [ count ] glass
  * }}}
  *
  * `glassMl` is the size of one glass for this user: the first quick-add preset.
  */
final class WaterTextParser(glassMl: Int):

  /** Free text with no prompt active: a bare number is not enough to record. */
  def free(text: String): WaterText =
    parse(text): number =>
      if number.namesAmount then millilitres(number.value, number.drink) else WaterText.MissingUnit

  /** The answer to "Other amount" or the argument of `/water`: a bare number is millilitres. */
  def inWaterPrompt(text: String): WaterText =
    parse(text)(number => millilitres(number.value, number.drink))

  private def parse(text: String)(bareNumber: WaterTextParser.BareNumber => WaterText): WaterText =
    text.trim.toLowerCase(Locale.ROOT) match
      case WaterTextParser.Line(lead, number, unit, trail) =>
        WaterTextParser.chosenDrink(Option(lead), Option(trail)) match
          case None        => WaterText.NotWater
          case Some(drink) =>
            val namesAmount = Option(lead).exists(_ != "+") || Option(trail).isDefined
            (Option(number).map(WaterTextParser.decimal), Option(unit)) match
              case (None, None)                                               => WaterText.NotWater
              case (count, Some(unit)) if WaterTextParser.isGlass(unit)       => glasses(count, drink)
              case (Some(value), Some(unit)) if WaterTextParser.isMilli(unit) =>
                amount(value, HydrationUnit.Millilitre, drink)
              case (Some(value), Some(unit)) if WaterTextParser.isOunce(unit) =>
                amount(value, HydrationUnit.FluidOunce, drink)
              case (Some(value), Some(_)) => amount(value, HydrationUnit.Litre, drink)
              case (Some(value), None)    => bareNumber(WaterTextParser.BareNumber(value, namesAmount, drink))
              case (None, Some(_))        => WaterText.NotWater
      case _ => WaterText.NotWater

  private def glasses(count: Option[BigDecimal], drink: DrinkType): WaterText =
    val whole = count.getOrElse(BigDecimal(1))
    if whole.isWhole then amount(whole, HydrationUnit.Glass, drink) else WaterText.NotWater

  private def millilitres(value: BigDecimal, drink: DrinkType): WaterText =
    amount(value, HydrationUnit.Millilitre, drink)

  private def amount(value: BigDecimal, unit: HydrationUnit, drink: DrinkType): WaterText =
    WaterAmount.of(EnteredAmount(value, unit), glassMl) match
      case Right(water)            => WaterText.Amount(water, drink)
      case Left(AmountOutOfBounds) => WaterText.OutOfBounds

object WaterTextParser:

  private final case class BareNumber(value: BigDecimal, namesAmount: Boolean, drink: DrinkType)

  /** The words of a glass, English and Ukrainian (ROADMAP G2.22). */
  private val Glass: Set[String] = Set("glass", "glasses", "склянка", "склянки", "склянок")

  private val DrinkWord =
    "soft\\s+drink|softdrink|coffee|juice|water|milk|soda|tea|other|" +
      "газованка|молоко|кави|кава|води|вода|чаю|чай|соку|сік|інше"

  private val Lead = s"(?:$DrinkWord|drank|випив|випила|\\+)"

  private val UnitWord =
    "fl\\s*oz|floz|oz|унцій|унції|унція|litres?|liters?|літрів|літри|літра|літр|" +
      "ml|мл|glass(?:es)?|склянки|склянок|склянка|l|л"

  /** Digits are capped so that no input can build an arbitrarily large number. */
  private val Line: Regex =
    (s"($Lead)?\\s*(\\d{1,6}(?:[.,]\\d{1,3})?)?\\s*($UnitWord)?\\s*($DrinkWord)?").r

  private def decimal(digits: String): BigDecimal = BigDecimal(digits.replace(',', '.'))

  private def isGlass(unit: String): Boolean = Glass(unit)

  private def isMilli(unit: String): Boolean = unit == "ml" || unit == "мл"

  private def isOunce(unit: String): Boolean =
    val compact = unit.replace(" ", "")
    compact == "oz" || compact == "floz" || unit.startsWith("унц")

  /** One drink from the lead and the trail. Two different drink words are not an amount. A filler word (`drank`,
    * `випив`) names water.
    */
  private def chosenDrink(lead: Option[String], trail: Option[String]): Option[DrinkType] =
    val named = List(lead, trail).flatten.flatMap(drinkNamed).distinct
    named match
      case Nil        => Some(DrinkType.Water)
      case one :: Nil => Some(one)
      case _          => None

  private def drinkNamed(word: String): Option[DrinkType] =
    word.replaceAll("\\s+", " ") match
      case "water" | "вода" | "води"                         => Some(DrinkType.Water)
      case "tea" | "чай" | "чаю"                             => Some(DrinkType.Tea)
      case "coffee" | "кава" | "кави"                        => Some(DrinkType.Coffee)
      case "juice" | "сік" | "соку"                          => Some(DrinkType.Juice)
      case "milk" | "молоко"                                 => Some(DrinkType.Milk)
      case "soda" | "softdrink" | "soft drink" | "газованка" => Some(DrinkType.SoftDrink)
      case "other" | "інше"                                  => Some(DrinkType.Other)
      case _                                                 => None
end WaterTextParser
