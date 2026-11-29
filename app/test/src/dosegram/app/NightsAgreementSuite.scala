package dosegram.app

import dosegram.api.Sleep
import dosegram.api.TrackingUseCases
import dosegram.core.application.sleep.EnterSleep
import dosegram.core.application.sleep.NightsCards
import dosegram.core.application.sleep.SleepInput
import dosegram.core.application.sleep.SleepNightsView
import dosegram.core.domain.EntrySource
import dosegram.core.domain.copy.Lang
import dosegram.core.domain.copy.NightsCopy
import dosegram.core.domain.insights.DayRhythm
import dosegram.core.domain.insights.RhythmDetail
import dosegram.core.domain.sleep.SleepKind
import dosegram.core.ports.CardLook
import dosegram.core.ports.CardPage
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ImageTheme
import dosegram.infra.crypto.DataKeys
import dosegram.infra.db.Fixtures
import dosegram.infra.db.MutableClock
import dosegram.infra.db.PgSuite
import dosegram.infra.db.PgUnitOfWork

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The last 30 nights (supervisor decision, 2026-11-28), the cross-representation test: the same nights on PostgreSQL
  * give the same words in the chat's `/sleep history`, on its card (IMG-32, laid out by the renderer the application
  * wires) and in `GET /sleep/nights`, in English and in Ukrainian; and the usual times are those of the rhythm of the
  * day over the same 30 days. The nights are written by the service the chat and the API call, not by hand.
  */
final class NightsAgreementSuite extends PgSuite:

  // 08:00 UTC is 10:00 in Kyiv.
  private val start = Instant.parse("2026-11-20T08:00:00Z")
  private lazy val fixtures = Fixtures(dataSource)
  private val cards = RenderedStatusCards()
  private val look = CardLook(ImageTheme.Dark, isDiscreet = false)

  private final class Rig:
    val clock = MutableClock(start)
    val uow = PgUnitOfWork(dataSource, clock, DataKeys.development)
    val tracking = TrackingServices.over(uow, clock)
    private val useCases =
      TrackingUseCases(tracking.stats, tracking.hydration, tracking.mood, tracking.sleep, tracking.nutrition)
    val api = Sleep(uow, useCases, clock)
    val account: UUID = fixtures.account("Europe/Kyiv")
    fixtures.grant(account, ConsentPurpose.Sleep)

    /** Nights ending 07:00 in Kyiv on 16 of the 30 days, bedtimes from 23:00 to 23:45; a nap on two days; a night
      * older than the window.
      */
    def record(): Unit =
      (0 until 20).filterNot(Set(3, 7, 8, 15)).foreach: back =>
        val wake = start.minus(Duration.ofHours(3)).minus(Duration.ofDays(back.toLong))
        enter(SleepKind.Main, wake.minus(Duration.ofMinutes(420L + back % 4 * 15)), wake, s"n$back")
      List(2, 9).foreach: back =>
        val end = start.plus(Duration.ofHours(5)).minus(Duration.ofDays(back.toLong))
        enter(SleepKind.Nap, end.minus(Duration.ofMinutes(40)), end, s"p$back")
      val old = start.minus(Duration.ofDays(40))
      enter(SleepKind.Main, old.minus(Duration.ofHours(8)), old, "old")

    private def enter(kind: SleepKind, onset: Instant, wake: Instant, key: String): Unit =
      val command = EnterSleep(SleepInput(account, EntrySource.Bot, key), kind, onset, wake)
      uow.transactionAs(account)(tx => assert(tracking.sleep.enter(tx, command).isRight, key))

    def nights: SleepNightsView = uow.transactionAs(account)(tx => tracking.sleep.nights(tx, account)).toOption.get

  /** Every string the card draws, XML entities read back. */
  private def drawn(page: CardPage): List[String] =
    "<text[^>]*>([^<]*)</text>".r
      .findAllMatchIn(page.svg)
      .map(_.group(1).replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'"))
      .toList

  private def agree(rig: Rig, lang: Lang): Unit =
    Lang.within(lang):
      val view = rig.nights
      val chat = NightsCopy.lines(view.figures, view.zone, keepGates = true)
      val document = rig.api.nights(rig.account).toOption.get
      val card = NightsCards.of(view).get
      val page = cards.sleepNights(card, look).get
      assertEquals(page.templateId, "card.sleep.nights.v1")
      assertEquals(document.lines, chat, lang)
      assertEquals(page.altText, NightsCopy.cardText(view.figures, view.zone), lang)
      assert(chat.containsSlice(page.altText.split("\n").toList), s"$lang: the card's text is the chat's first lines")
      val onCard = drawn(page)
      card.lines.foreach(line => assert(onCard.contains(line), s"$lang: '$line' is not on the card: $onCard"))
      assertEquals(document.days.map(_.date), view.figures.days.map(_.date), lang)
      document.days.zip(card.days).foreach: (day, row) =>
        assertEquals(day.night.map(span => (span.from, span.to)), row.night, s"$lang ${day.date}")
        assertEquals(day.naps.size, row.naps, s"$lang ${day.date}")
        assert(chat.contains(day.text) || !view.figures.days.takeRight(NightsCopy.RecentNights).exists(_.date == day.date),
          s"$lang: the chat lists the latest nights: ${day.text}")

  test("the nights read the same in the chat, on the card and in the Mini App"):
    val rig = Rig()
    rig.record()
    agree(rig, Lang.En)
    Lang.within(Lang.En):
      val document = rig.api.nights(rig.account).toOption.get
      assertEquals(document.nightsRecorded, 16, "the night 40 days ago is outside the window")
      assertEquals(document.naps, 2)
      assertEquals(document.days.size, 30)
      assert(document.days.last.night.isDefined && document.days(29 - 3).night.isEmpty, "a gap 3 days ago")

  test("the usual times are those of the rhythm of the day over the same 30 days"):
    val rig = Rig()
    rig.record()
    val usual = rig.nights.figures.usual.shown.get
    val rhythm = rig.uow.transactionAs(rig.account)(tx => rig.tracking.stats.rhythm(tx, rig.account)).toOption.get
    assertEquals(rhythm.figures.window, DayRhythm.window(rig.nights.figures.window.end))
    val sleep = rhythm.figures.rows.flatMap(_.pattern.shown).map(_.detail)
    assertEquals(sleep, List(RhythmDetail.Nights(usual.bedtime, usual.wake)))

  test("the Ukrainian surfaces agree as well (ROADMAP G2.22)"):
    val rig = Rig()
    rig.record()
    agree(rig, Lang.Uk)
end NightsAgreementSuite
