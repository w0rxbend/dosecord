package dosegram.core.application.exports

import dosegram.core.application.capture.MedsChat
import dosegram.core.application.insights.CompareCards
import dosegram.core.application.insights.ReportViews
import dosegram.core.application.insights.RhythmCards
import dosegram.core.application.insights.StatsQueryService
import dosegram.core.domain.copy.ExportCopy
import dosegram.core.domain.insights.CompareSelection
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.TrendPeriod
import dosegram.core.ports.CardLook
import dosegram.core.ports.CardPage
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.StatusCards
import dosegram.core.ports.StoredMedication
import dosegram.core.ports.SummaryBlock
import dosegram.core.ports.Tx

import java.time.YearMonth
import java.util.UUID

/** The charts of the record summary (VISUALS DOC-01, version 2; supervisor decision, 2026-11-28): the chat's own cards
  * over the period, laid out in the document's light look, each under its title and followed by its text equivalent.
  * Every card reads its views from [[StatsQueryService]] behind each area's consent, so a chart shows what `/stats`
  * shows over the same days and an area without consent draws nothing. A card that has nothing to draw is left out.
  *
  * Which cards, by the period: the week at a glance of its last seven days; the month in one image of the latest
  * calendar month it covers whole, or of the month of its last day; the trends over its last 30 or 90 days (a period of
  * 30 days draws 30 by day, a longer one 90 by week; a calendar month draws none, its month card stands for them); two
  * periods side by side, a calendar month beside the month before it, any other period last month beside this one; the
  * rhythm of its last 30 days; and, in the medication records, the strip of its last 14 days.
  */
final class SummaryCharts(stats: StatsQueryService, cards: StatusCards):

  private val views = ReportViews(stats)

  /** The charts that span every area, in reading order. */
  def overview(tx: Tx, accountId: UUID, period: DateRange): List[SummaryBlock] =
    val look = CardLook.document(withNames = false)
    val month = SummaryCharts.monthOf(period)
    List(
      week(tx, accountId, period, look),
      monthCard(tx, accountId, period, look),
      trends(tx, accountId, period, month, look),
      compare(tx, accountId, month, look),
      rhythm(tx, accountId, period, look)
    ).flatten.flatMap(_.blocks)

  /** IMG-07 over the last 14 days of the period, its rows numbered in the order of `medications`, named only when
    * `named`; empty without the medication consent or a medication.
    */
  def medicationStrip(
      tx: Tx,
      accountId: UUID,
      period: DateRange,
      medications: List[StoredMedication],
      named: Boolean
  ): List[SummaryBlock] =
    if medications.isEmpty || !tx.consents.isGranted(accountId, ConsentPurpose.Medication) then Nil
    else
      val days = math.min(SummaryCharts.StripDays, period.days)
      val view = MedsChat.view(tx, accountId, period.end, days, Some(medications))
      cards
        .medicationStrip(view, CardLook.document(named))
        .flatMap(page => Chart(ExportCopy.chartMedications, page, page.altText).blocks)

  private def week(tx: Tx, accountId: UUID, period: DateRange, look: CardLook): Option[Chart] =
    val window = DateRange.endingOn(period.end, math.min(7, period.days))
    cards
      .weekGlance(views.week(tx, accountId, window), look)
      .map(page => Chart(ExportCopy.chartWeek, page, page.altText))

  private def monthCard(tx: Tx, accountId: UUID, period: DateRange, look: CardLook): Option[Chart] =
    val month = SummaryCharts.monthOf(period).getOrElse(SummaryCharts.latestWholeMonth(period))
    for
      view <- stats.month(tx, accountId, month).toOption
      today <- stats.today(tx, accountId).toOption
      page <- cards.monthPoster(views.month(tx, accountId, view.figures, today), look)
    yield Chart(ExportCopy.chartMonth, page, page.altText)

  private def trends(
      tx: Tx,
      accountId: UUID,
      period: DateRange,
      month: Option[YearMonth],
      look: CardLook
  ): Option[Chart] =
    val trendPeriod = if period.days <= TrendPeriod.Month.days then TrendPeriod.Month else TrendPeriod.Quarter
    for
      _ <- Option.when(month.isEmpty)(())
      view <- stats.trendsEnding(tx, accountId, trendPeriod, Some(period.end)).toOption
      card <- view.card
      page <- cards.trends(card, look)
    yield Chart(ExportCopy.chartTrends, page, card.text)

  private def compare(tx: Tx, accountId: UUID, month: Option[YearMonth], look: CardLook): Option[Chart] =
    val selection =
      month.flatMap(m => CompareSelection.twoMonths(m.minusMonths(1), m)).getOrElse(CompareSelection.Months)
    for
      view <- stats.compare(tx, accountId, selection).toOption
      card <- CompareCards.of(view)
      page <- cards.compare(card, look)
    yield Chart(ExportCopy.chartCompare, page, card.text)

  private def rhythm(tx: Tx, accountId: UUID, period: DateRange, look: CardLook): Option[Chart] =
    for
      view <- stats.rhythmEnding(tx, accountId, Some(period.end)).toOption
      card <- RhythmCards.of(view)
      page <- cards.rhythm(card, look)
    yield Chart(ExportCopy.chartRhythm, page, card.text)

  /** One chart: its title, the card, then its text equivalent, a paragraph per line. */
  private final case class Chart(title: String, page: CardPage, text: String):
    def blocks: List[SummaryBlock] =
      SummaryBlock.Subheading(title) :: SummaryBlock.Figure(page) ::
        text.split('\n').toList.map(_.trim).filter(_.nonEmpty).map(SummaryBlock.Paragraph(_))
end SummaryCharts

object SummaryCharts:

  /** DOC-01 section 3: the adherence strip of the last 14 days. */
  val StripDays = 14

  /** The calendar month a period is, when it is one: from the first of a month to its last day, or to a day inside it
    * when the month is the current one (the period of the month picker, [[ExportRequests.month]]).
    */
  def monthOf(period: DateRange): Option[YearMonth] =
    val month = YearMonth.from(period.start)
    Option.when(period.start.getDayOfMonth == 1 && YearMonth.from(period.end) == month)(month)

  /** The latest calendar month the period covers whole, else the month of its last day. */
  def latestWholeMonth(period: DateRange): YearMonth =
    val last = YearMonth.from(period.end)
    val whole = if period.end == last.atEndOfMonth then last else last.minusMonths(1)
    if whole.atDay(1).isBefore(period.start) then last else whole
end SummaryCharts
