package dosegram.app

import dosegram.infra.crypto.DataKeys
import dosegram.core.application.exports.ExportMessages
import dosegram.core.application.exports.RecordSummaries
import dosegram.core.application.exports.SummaryCharts
import dosegram.core.application.insights.RollupService
import dosegram.core.application.insights.StatsQueryService
import dosegram.core.domain.copy.ExportCopy
import dosegram.core.ports.SummaryBlock
import dosegram.core.domain.insights.DateRange
import dosegram.core.ports.ExportFile
import dosegram.core.ports.ExportKind
import dosegram.core.ports.ExportRepository
import dosegram.core.ports.ExportStatus
import dosegram.core.ports.NewExportJob
import dosegram.infra.RenderSettings
import dosegram.infra.db.ExportFixture
import dosegram.infra.db.MutableClock
import dosegram.infra.db.PgSuite
import dosegram.infra.db.PgUnitOfWork
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import scala.jdk.CollectionConverters.*

/** VISUALS DOC-01 end to end on Testcontainers Postgres 18: the record summary of a fixture account, drawn as a PDF
  * with the pinned fonts, reads back with its title, period, medication, figures and notice on every page, and carries
  * no account identifier. Version 2 draws the chat's cards with the pinned resvg through the production assembly
  * ([[StatusImages.over]], [[SummaryCharts]]): its text layer and page count are a golden, every chart is a tagged
  * figure with its alternative text and its text after it, and the file stays under its cap.
  * `DOSEGRAM_PDF_PREVIEW=<file>` keeps the PDF for a look; `DOSEGRAM_UPDATE_GOLDENS=<repository root>` rewrites the
  * golden. The adapters' asset store gives the file of an export while it has not expired, and nothing after.
  */
class RecordSummaryPdfSuite extends PgSuite:

  private val now = Instant.parse("2026-11-12T18:00:00Z")
  private val zone = ZoneId.of("Europe/Kyiv")
  private val fonts = sys.env("DOSEGRAM_FONTS_DIR")

  test("the record summary of a fixture account as a PDF"):
    val fixture = ExportFixture(dataSource, now, zone).seed()
    val uow = PgUnitOfWork(dataSource, () => now, DataKeys.development)
    val period = DateRange.endingOn(LocalDate.ofInstant(now, zone), 30)
    val document = uow.transaction(RecordSummaries(RollupService(uow, () => now)).document(_, fixture.account, period, zone, now))
    val renderer = PdfRecordSummaryRenderer.from(Some(RenderSettings("unused", fonts)))
    val pdf = renderer.render(document).fold(reason => fail(reason), identity)
    sys.env.get("DOSEGRAM_PDF_PREVIEW").foreach(file => java.nio.file.Files.write(java.nio.file.Path.of(file), pdf))
    val loaded = Loader.loadPDF(pdf)
    val text =
      try PDFTextStripper().getText(loaded)
      finally loaded.close()
    List("Record summary", "14 Oct 2026 to 12 Nov 2026", fixture.medicationName, "Taken:", "Medication records",
      "Recorded entries only. Not medical advice.", "Page 1 of").foreach(expected =>
      assert(text.contains(expected), s"'$expected' in the PDF")
    )
    assert(!text.contains(fixture.account.toString), "no account identifier (VA-DOC-01c)")
    assertEquals(renderer.render(document).map(_.toList), Right(pdf.toList), "equal documents give equal bytes")

  private val GoldenFile = "app/test/resources/goldens/record-summary-charts.txt"

  private def resvg(): java.nio.file.Path =
    val binary = sys.env
      .get("DOSEGRAM_RESVG")
      .map(java.nio.file.Path.of(_))
      .orElse(sys.env.getOrElse("PATH", "").split(':').iterator.filter(_.nonEmpty).map(java.nio.file.Path.of(_, "resvg"))
        .find(java.nio.file.Files.isExecutable(_)))
    if sys.env.get("DOSEGRAM_REQUIRE_RESVG").contains("true") then assert(binary.isDefined, "no resvg on the PATH")
    else assume(binary.isDefined, "no resvg on the PATH")
    binary.get

  /** The images of the production assembly over the pinned resvg, with a minute per drawing on a loaded build host. */
  private def images(): StatusImages =
    val rasteriser = dosegram.render.resvg.ResvgRasteriser(
      dosegram.render.resvg.ResvgConfig
        .standard(resvg(), java.nio.file.Path.of(fonts), java.nio.file.Files.createTempDirectory("resvg-empty"))
        .copy(timeoutMillis = 60000)
    )
    StatusImages.over(rasteriser, StatusImages.Stores.inMemory, _ => ())

  private def chartsDocument(fixture: ExportFixture, images: StatusImages, withNames: Boolean, days: Int = 30) =
    val uow = PgUnitOfWork(dataSource, () => now, DataKeys.development)
    val rollups = RollupService(uow, () => now)
    val summaries = RecordSummaries(rollups, Some(SummaryCharts(StatsQueryService(rollups, () => now), images.cards)))
    val period = DateRange.endingOn(LocalDate.ofInstant(now, zone), days)
    uow.transaction(summaries.document(_, fixture.account, period, zone, now, withNames))

  private def pagesOf(pdf: Array[Byte]): List[String] =
    val loaded = Loader.loadPDF(pdf)
    try
      (1 to loaded.getNumberOfPages).toList.map: page =>
        val stripper = PDFTextStripper()
        stripper.setStartPage(page)
        stripper.setEndPage(page)
        stripper.getText(loaded)
    finally loaded.close()

  test("version 2: the cards of the period as tagged figures, each followed by its text; a golden text and page count"):
    // 16 days of records: the rhythm of the day shows its bands from 14.
    val fixture = ExportFixture(dataSource, now, zone, days = 16).seed()
    val drawn = images()
    val document = chartsDocument(fixture, drawn, withNames = false)
    val renderer = PdfRecordSummaryRenderer.from(Some(RenderSettings("unused", fonts)), drawn.figures)
    val pdf = renderer.render(document).fold(reason => fail(reason), identity)
    sys.env.get("DOSEGRAM_PDF_PREVIEW").foreach(file => java.nio.file.Files.write(java.nio.file.Path.of(file), pdf))
    assert(pdf.length <= PdfRecordSummaryRenderer.MaxBytes, s"${pdf.length} bytes")
    val pages = pagesOf(pdf)
    val actual = pages.zipWithIndex.map((text, index) => s"--- page ${index + 1}\n$text").mkString
    sys.env.get("DOSEGRAM_UPDATE_GOLDENS").foreach(root =>
      java.nio.file.Files.writeString(java.nio.file.Path.of(root).resolve(GoldenFile), actual)
    )
    val expected = Option(getClass.getResourceAsStream("/goldens/record-summary-charts.txt"))
      .map(stream => String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
      .getOrElse(fail("the golden is not on the test classpath"))
    assertEquals(actual, expected)
    val figures = document.sections.flatMap(_.blocks).collect { case SummaryBlock.Figure(page) => page }
    assertEquals(
      figures.map(_.templateId),
      List("card.week.glance.v1", "card.month.poster.v1", "card.trends.v1", "card.compare.v1", "card.rhythm.v1",
        "card.med.strip.v1"),
      "week, month, trends, two periods, rhythm, and the medication strip"
    )
    val loaded = Loader.loadPDF(pdf)
    try
      val catalog = loaded.getDocumentCatalog
      assertEquals(catalog.getLanguage, "en")
      assert(catalog.getMarkInfo.isMarked)
      def walk(node: org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureNode)
          : List[org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement] =
        node.getKids.asScala.toList.collect {
          case element: org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement =>
            element :: walk(element)
        }.flatten
      val tagged = walk(catalog.getStructureTreeRoot).filter(_.getStructureType == "Figure")
      assertEquals(tagged.map(_.getAlternateDescription), figures.map(_.altText), "every chart has its card's alt text")
      val drawnImages = loaded.getPages.asScala.toList.flatMap(page =>
        page.getResources.getXObjectNames.asScala.toList.map(page.getResources.getXObject)
      )
      assertEquals(drawnImages.size, figures.size, "every chart is drawn")
      drawnImages.foreach:
        case image: org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject =>
          assert(image.getWidth >= 2000, s"drawn at the document zoom: ${image.getWidth} px")
        case other => fail(s"not an image: $other")
    finally loaded.close()
    assert(pages.mkString.contains(fixture.medicationName), "named without discreet reminders")
    assertEquals(renderer.render(document).map(_.toList), Right(pdf.toList), "equal documents give equal bytes")

  test("version 2 in discreet mode: the strip and the tables number the medication; with names chosen they name it"):
    val fixture = ExportFixture(dataSource, now, zone).seed()
    PgUnitOfWork(dataSource, () => now, DataKeys.development).transaction: tx =>
      tx.accounts.saveSettings(fixture.account, tx.accounts.settingsOf(fixture.account).get.copy(isDiscreet = true), now)
    val drawn = images()
    val renderer = PdfRecordSummaryRenderer.from(Some(RenderSettings("unused", fonts)), drawn.figures)
    def textOf(withNames: Boolean): String =
      pagesOf(renderer.render(chartsDocument(fixture, drawn, withNames)).fold(reason => fail(reason), identity)).mkString
    val numbered = textOf(withNames = false)
    assert(!numbered.contains(fixture.medicationName), "no name in the file")
    assert(numbered.contains("Item 1"), numbered)
    val named = textOf(withNames = true)
    assert(named.contains(fixture.medicationName), "the name the user chose to include")

  test("a summary whose pictures would pass the cap is made again as its text, under the cap"):
    val fixture = ExportFixture(dataSource, now, zone).seed()
    val document = chartsDocument(fixture, images(), withNames = false)
    // A stand-in that draws every chart as a large picture of noise, which does not compress.
    val noise: FigureDrawing = _ =>
      val image = java.awt.image.BufferedImage(1400, 1400, java.awt.image.BufferedImage.TYPE_INT_RGB)
      val random = java.util.Random(7)
      (0 until 1400).foreach(y => (0 until 1400).foreach(x => image.setRGB(x, y, random.nextInt())))
      val out = java.io.ByteArrayOutputStream()
      javax.imageio.ImageIO.write(image, "png", out)
      Right(out.toByteArray)
    val pdf = PdfRecordSummaryRenderer.from(Some(RenderSettings("unused", fonts)), noise).render(document)
      .fold(reason => fail(reason), identity)
    assert(pdf.length <= PdfRecordSummaryRenderer.MaxBytes, s"${pdf.length} bytes")
    val text = pagesOf(pdf).mkString
    assert(text.contains(ExportCopy.chartOmitted), "a chart past the budget is its text")
    assert(text.contains(ExportCopy.chartTrends), text)

  test("without the font pack there is no record summary renderer, and a summary fails without content"):
    val renderer = PdfRecordSummaryRenderer.from(None)
    assert(renderer.render(dosegram.core.ports.SummaryDocument("t", "p", "n", "f", now, Nil)).isLeft)

  test("the adapters' store gives the file of an export until it expires"):
    val clock = MutableClock(now)
    val uow = PgUnitOfWork(dataSource, clock, DataKeys.development)
    val account = dosegram.infra.db.Fixtures(dataSource).account()
    val id = UUID.randomUUID()
    uow.transaction: tx =>
      tx.exports.create(NewExportJob(id, account, ExportKind.FullArchive, None, ExportStatus.Queued, now))
      tx.exports.claimQueued()
      tx.exports.complete(id, ExportFile("x.zip", "application/zip", Array[Byte](5)), now,
        now.plus(ExportRepository.FileLifetime))
    val store = ExportAssetStore(uow, clock, InMemoryAssetStore(4))
    store.put("card.x", Array[Byte](1))
    assertEquals(store.load(ExportMessages.assetKey(id)).map(_.toList), Some(List[Byte](5)))
    assertEquals(store.load("card.x").map(_.toList), Some(List[Byte](1)), "an image is still an image")
    clock.advance(Duration.ofMinutes(15))
    assertEquals(store.load(ExportMessages.assetKey(id)), None)
