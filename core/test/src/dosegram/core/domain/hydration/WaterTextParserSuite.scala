package dosegram.core.domain.hydration

import dosegram.core.domain.copy.Lang
import dosegram.core.domain.copy.WaterCopy
import dosegram.core.domain.insights.HydrationDay

/** ROADMAP G5.3b: the deterministic grammar of BOT_UX section 11.2 in millilitres, litres and glasses, with the entry
  * bounds of PRODUCT_SPEC R-HYD-1 (AC-HYD-4).
  */
class WaterTextParserSuite extends munit.FunSuite:

  private val parser = WaterTextParser(glassMl = 250)

  private def recorded(text: String): (Int, EnteredAmount, DrinkType) =
    parser.free(text) match
      case WaterText.Amount(amount, drink) => (amount.millilitres, amount.entered, drink)
      case other                           => fail(s"'$text' parsed as $other")

  test("an amount with a unit is recorded in millilitres with the value and unit as entered"):
    assertEquals(recorded("250 ml"), (250, EnteredAmount(BigDecimal(250), HydrationUnit.Millilitre), DrinkType.Water))
    assertEquals(recorded("+250 ml"), (250, EnteredAmount(BigDecimal(250), HydrationUnit.Millilitre), DrinkType.Water))
    assertEquals(recorded("drank 300ml"), (300, EnteredAmount(BigDecimal(300), HydrationUnit.Millilitre), DrinkType.Water))
    assertEquals(recorded("water 0.5 l"), (500, EnteredAmount(BigDecimal("0.5"), HydrationUnit.Litre), DrinkType.Water))
    assertEquals(recorded("1 litre"), (1000, EnteredAmount(BigDecimal(1), HydrationUnit.Litre), DrinkType.Water))
    assertEquals(recorded("2 liters water"), (2000, EnteredAmount(BigDecimal(2), HydrationUnit.Litre), DrinkType.Water))

  test("the Ukrainian units and words record the same amounts (ROADMAP G2.22)"):
    assertEquals(recorded("250 мл"), (250, EnteredAmount(BigDecimal(250), HydrationUnit.Millilitre), DrinkType.Water))
    assertEquals(recorded("вода 0,5 л"), (500, EnteredAmount(BigDecimal("0.5"), HydrationUnit.Litre), DrinkType.Water))
    assertEquals(recorded("випив 300 мл")._1, 300)
    assertEquals(recorded("випила 1 літр")._1, 1000)
    assertEquals(recorded("2 літри води")._1, 2000)
    assertEquals(recorded("1,5 літра")._1, 1500)
    assertEquals(recorded("2 склянки"), (500, EnteredAmount(BigDecimal(2), HydrationUnit.Glass), DrinkType.Water))
    assertEquals(recorded("склянка")._1, 250)
    assertEquals(recorded("5 склянок")._1, 1250)
    assertEquals(recorded("вода 300")._1, 300)
    assertEquals(parser.free("300 мг"), WaterText.NotWater)

  test("a decimal comma and a decimal point give the same amount"):
    assertEquals(recorded("0,5 l")._1, 500)
    assertEquals(recorded("0.5 l")._1, 500)

  test("case and surrounding spaces do not matter"):
    assertEquals(recorded("  300 ML ")._1, 300)
    assertEquals(recorded("Water 1 L")._1, 1000)

  test("glasses are recorded as a multiple of the glass size"):
    assertEquals(recorded("2 glasses"), (500, EnteredAmount(BigDecimal(2), HydrationUnit.Glass), DrinkType.Water))
    assertEquals(recorded("glass"), (250, EnteredAmount(BigDecimal(1), HydrationUnit.Glass), DrinkType.Water))
    assertEquals(recorded("drank 1 glass")._1, 250)

  test("a number that names water is recorded in millilitres"):
    assertEquals(recorded("water 300")._1, 300)
    assertEquals(recorded("300 water")._1, 300)

  test("a bare number records nothing and needs a unit"):
    assertEquals(parser.free("500"), WaterText.MissingUnit)
    assertEquals(parser.free("+500"), WaterText.MissingUnit)

  test("a bare number is millilitres where water was already asked for"):
    assertEquals(parser.inWaterPrompt("250"), WaterText.Amount(waterAmount(250), DrinkType.Water))
    assertEquals(parser.inWaterPrompt("0,5 l"), parser.free("0,5 l"))

  test("an amount outside 1 to 5000 ml is refused and records nothing"):
    assertEquals(parser.free("8000 ml"), WaterText.OutOfBounds)
    assertEquals(parser.free("9 l"), WaterText.OutOfBounds)
    assertEquals(parser.free("0 ml"), WaterText.OutOfBounds)
    assertEquals(parser.free("21 glasses"), WaterText.OutOfBounds)
    assertEquals(recorded("5000 ml")._1, 5000)
    assertEquals(recorded("1 ml")._1, 1)

  test("text that is not an amount of water is not matched"):
    List("", "hello", "ml", "l", "water", "two glasses", "300 mg", "1.5 glasses", "250 ml of tea", "-5 ml")
      .foreach(text => assertEquals(parser.free(text), WaterText.NotWater, clue(text)))

  test("12 fluid ounces are 355 ml and stay 12 fl oz as entered (AC-HYD-3, G9.13)"):
    val entered = EnteredAmount(BigDecimal(12), HydrationUnit.FluidOunce)
    assertEquals(WaterAmount.of(entered, glassMl = 250).map(a => (a.millilitres, a.entered)), Right((355, entered)))
    assertEquals(recorded("12 oz"), (355, entered, DrinkType.Water))
    assertEquals(recorded("12 fl oz"), (355, entered, DrinkType.Water))
    assertEquals(recorded("кава 12 унцій"), (355, entered, DrinkType.Coffee))
    val stored = WaterAmount(355, entered)
    val day = HydrationDay(totalMl = 355, entries = 1, goalMl = Some(2000))
    assertEquals(WaterCopy.entryLine(stored, DrinkType.Water), "12 fl oz")
    assertEquals(Lang.within(Lang.Uk)(WaterCopy.entryLine(stored, DrinkType.Water)), "12 рід. унц.")
    assertEquals(WaterCopy.added(stored, DrinkType.Water, day, goalReachedNow = false).startsWith("Water +12 fl oz."), true)

  test("a drink type is kept and still counts as its millilitres (R-HYD-11)"):
    assertEquals(recorded("tea 200 ml"), (200, EnteredAmount(BigDecimal(200), HydrationUnit.Millilitre), DrinkType.Tea))
    assertEquals(recorded("сік 300 мл"), (300, EnteredAmount(BigDecimal(300), HydrationUnit.Millilitre), DrinkType.Juice))
    assertEquals(recorded("milk 1 glass")._3, DrinkType.Milk)
    assertEquals(recorded("soda 250")._1, 250)
    assertEquals(recorded("soft drink 200 ml")._3, DrinkType.SoftDrink)
    assertEquals(recorded("200 ml tea")._3, DrinkType.Tea)
    assertEquals(recorded("інше 100 мл")._3, DrinkType.Other)

  private def waterAmount(millilitres: Int): WaterAmount =
    WaterAmount(millilitres, EnteredAmount(BigDecimal(millilitres), HydrationUnit.Millilitre))
end WaterTextParserSuite
