package dosegram.render

import dosegram.render.card.CardFrame
import dosegram.render.card.CardOutput
import dosegram.render.card.NightRow
import dosegram.render.card.NightsCard
import dosegram.render.card.NightsData
import dosegram.render.card.Privacy
import dosegram.render.card.UsualBand
import dosegram.render.copy.EnglishImageCopy
import dosegram.render.copy.UkrainianImageCopy
import dosegram.render.lint.LintRules
import dosegram.render.lint.SceneLint
import dosegram.render.scene.Node
import dosegram.render.svg.SvgEmitter
import dosegram.render.svg.SvgProfile
import dosegram.render.text.TableTextMeasurer
import dosegram.render.tokens.Theme
import dosegram.render.tokens.Tokens

import java.time.LocalDate

/** IMG-32 (supervisor decision, 2026-11-28): the last 30 nights on one clock axis from 18:00 to 12:00, a bar per
  * recorded night, a gap for a night without one, nap dots beside the axis, and the usual times as bands behind the
  * nights; the generic caption goes behind a spoiler in discreet mode.
  */
class NightsCardSuite extends munit.FunSuite:

  private val to = LocalDate.of(2026, 11, 26)
  private val from = to.minusDays(29)

  private def data(
      night: Int => Option[(Int, Int)],
      naps: Int => Int = _ => 0,
      usual: Option[(UsualBand, UsualBand)] = None
  ): NightsData =
    val rows = Vector.tabulate(30)(index => NightRow(from.plusDays(index.toLong), night(index), naps(index)))
    NightsData(from, to, rows, usual.map(_._1), usual.map(_._2), Vector("2 of 30 nights recorded"), "Sleep. 2 nights.")

  private val usual = Some((UsualBand(23 * 60 + 30, 30), UsualBand(7 * 60, 20)))

  private def marks(card: CardOutput, role: String): Vector[Node.Mark] =
    Node.flatten(card.scene.nodes).collect { case mark @ Node.Mark(meta, _) if meta.role == role => mark }

  private def boxes(card: CardOutput, role: String): Vector[dosegram.render.scene.Box] =
    marks(card, role).flatMap(_.children.collect { case rect: Node.Rect => rect.box })

  private def texts(nodes: Vector[Node]): Vector[String] =
    Node.flatten(nodes).collect { case Node.Text(content, _, _, _, _, _) => content }

  private def light: dosegram.render.card.CardContext = Samples.context(Theme.Light, Privacy.Named)

  test("each recorded night is one bar on its own row; a night without a record is a gap"):
    val card = NightsCard.render(data(index => Option.when(index == 5 || index == 29)((330, 780))), light)
    val bars = boxes(card, "nights.night")
    assertEquals(bars.size, 2)
    assert(bars(0).y < bars(1).y, "the older night is the higher row")

  test("a night runs from its bedtime to its wake time on the axis from 18:00 to 12:00"):
    val card = NightsCard.render(data(index => Option.when(index == 0)((330, 780))), light)
    val Vector(bar) = boxes(card, "nights.night")
    val grid = Node.flatten(card.scene.nodes).collect { case Node.Line(start, _, stroke) if stroke.dash.isEmpty => start.x }
    val (left, right) = (grid.min, grid.max)
    assertEqualsDouble((bar.x - left) / (right - left), 330.0 / NightsCard.AxisMinutes, 0.001)
    assertEqualsDouble((bar.right - left) / (right - left), 780.0 / NightsCard.AxisMinutes, 0.001)

  test("a night past noon is cut at 12:00 and a sleep wholly after noon is a stub at the axis' end"):
    val card = NightsCard.render(data(index => Option.when(index < 2)(if index == 0 then (600, 1140) else (1170, 1440))), light)
    val Vector(cut, stub) = boxes(card, "nights.night")
    assertEqualsDouble(cut.right, stub.right, 0.001)
    assert(stub.width >= 8 && stub.width < 9, stub)

  test("naps are dots in the column beside the axis, at most three a day"):
    val card = NightsCard.render(data(_ => None, naps = index => if index == 4 then 5 else if index == 9 then 1 else 0), light)
    val dots = marks(card, "nights.nap").map(_.children.size)
    assertEquals(dots, Vector(3, 1))
    assert(marks(card, "legend.nights.nap").nonEmpty)

  test("the usual times are two bands with a dotted median, drawn behind the nights"):
    val card = NightsCard.render(data(index => Option.when(index > 10)((330, 780)), usual = usual), light)
    val roles = Node.flatten(card.scene.nodes).collect { case Node.Mark(meta, _) => meta.role }
    assertEquals(roles.count(_ == "nights.usual"), 2)
    assert(roles.indexOf("nights.usual") < roles.indexOf("nights.night"), "the bands are painted first")
    assert(roles.contains("legend.nights.usual"), roles)
    val Vector(bedtime, wake) = boxes(card, "nights.usual")
    assertEqualsDouble(bedtime.width, wake.width * 30 / 20, 0.5)

  test("below the gate no band is drawn and the legend names none"):
    val card = NightsCard.render(data(index => Option.when(index > 25)((330, 780))), light)
    assertEquals(marks(card, "nights.usual"), Vector.empty)
    assertEquals(marks(card, "legend.nights.usual"), Vector.empty)

  test("the title, the window, the hours, every seventh date and the caller's lines are drawn"):
    val words = texts(NightsCard.render(data(_ => Some((330, 780))), light).scene.nodes)
    List("Last 30 nights", "28 Oct to 26 Nov", "18", "00", "06", "12", "Thu 26", "Thu 19", "Thu 29",
      "2 of 30 nights recorded", EnglishImageCopy.sleepEntriesMark).foreach: word =>
      assert(words.contains(word), s"'$word' is not on the card: $words")
    assertEquals(words.count(_.startsWith("Thu ")), 5)

  test("the text equivalent is the caller's; discreet mode captions the generic line behind a spoiler"):
    val named = NightsCard.render(data(_ => Some((330, 780))), Samples.context(Theme.Dark, Privacy.Named))
    assertEquals(named.text.caption, "Sleep. 2 nights.")
    assert(!named.hasSpoiler)
    val discreet = NightsCard.render(data(_ => Some((330, 780))), Samples.context(Theme.Dark, Privacy.Discreet))
    assertEquals(discreet.text.caption, EnglishImageCopy.nights.discreet)
    assertEquals(discreet.text.full, named.text.full)
    assert(discreet.hasSpoiler)
    assertEquals(named.scene.size, CardFrame.Portrait)

  test("every fixture passes the lints and the SVG profile in both themes and languages, with no word cut"):
    for
      theme <- Theme.values.toVector
      copy <- Vector(EnglishImageCopy, UkrainianImageCopy)
      privacy <- Vector(Privacy.Named, Privacy.Discreet)
      fixture <- Samples.nights
      card <- fixture.render(Samples.context(theme, privacy, copy))
    do
      val rules = LintRules(Tokens.of(theme).palette, Set(card.scene.background), TableTextMeasurer)
      assertEquals(SceneLint.violations(card.scene, rules), Vector.empty, s"${fixture.name} $theme")
      assertEquals(SvgProfile.violations(SvgEmitter.emit(card.scene)), Vector.empty, fixture.name)
      assert(!texts(card.scene.nodes).exists(_.contains("…")), s"a word is cut in ${fixture.name}: ${texts(card.scene.nodes)}")

  test("every mark keeps 3:1 in greyscale against what it is drawn on, in both themes (VA-PR-06)"):
    for
      theme <- Theme.values.toVector
      fixture <- Samples.nights
      card <- fixture.render(Samples.context(theme, Privacy.Named))
    do assertEquals(GreyscaleContrast.findings(card.scene), Vector.empty, s"${fixture.name} $theme")

  test("the rows, the legend and the figures end above the footer's clearance, in both languages"):
    for
      copy <- Vector(EnglishImageCopy, UkrainianImageCopy)
      fixture <- Samples.nights
      card <- fixture.render(Samples.context(Theme.Dark, Privacy.Named, copy))
    do
      val footer = card.scene.size.height - CardFrame.MarginPx
      val lowest = Node.flatten(card.scene.nodes).collect {
        case Node.Text(content, anchor, _, _, _, _) if content != copy.footer => anchor.y
      }.max
      assert(lowest <= footer - 64, s"${fixture.name}: a line at $lowest reaches the footer")

  test("the Ukrainian catalogue draws every fixed word of the card in Ukrainian (ROADMAP G2.22)"):
    val card = NightsCard.render(
      data(_ => Some((330, 780)), naps = _ => 1, usual = usual),
      Samples.context(Theme.Light, Privacy.Named, UkrainianImageCopy)
    )
    val words = texts(card.scene.nodes)
    List(UkrainianImageCopy.nights.title, UkrainianImageCopy.nights.napMark, UkrainianImageCopy.nights.usualMark)
      .foreach: word =>
        assert(words.contains(word), s"'$word' is not on the card: $words")
    List("Last 30", "Nap", "Usual", "Oct to").foreach: english =>
      assert(!words.exists(_.contains(english)), s"'$english' in: $words")
end NightsCardSuite
