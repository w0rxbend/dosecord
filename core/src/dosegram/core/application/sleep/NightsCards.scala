package dosegram.core.application.sleep

import dosegram.core.domain.copy.NightsCopy
import dosegram.core.ports.NightsCardDay
import dosegram.core.ports.NightsCardView

/** IMG-32 from the figures of the last 30 nights (supervisor decision, 2026-11-28). The card draws the count of nights
  * and naps, the usual times and the average, so its text equivalent keeps them whatever the counts switch says: every
  * number the card draws is in its text (VA-PR-01).
  */
object NightsCards:

  /** The card of `view`; `None` when the 30 nights hold no record. */
  def of(view: SleepNightsView): Option[NightsCardView] =
    val figures = view.figures
    Option.when(figures.hasRecords):
      val days = figures.days.map: day =>
        NightsCardDay(day.date, day.night.map(span => (span.axisFrom, span.axisTo)), day.naps.size)
      val lines = List(NightsCopy.cardCount(figures), NightsCopy.cardUsual(figures.usual)) ++
        NightsCopy.cardAverage(figures).toList
      NightsCardView(figures.window, days, figures.usual.shown, lines, NightsCopy.cardText(figures, view.zone))
end NightsCards
