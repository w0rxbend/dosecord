package dosegram.render.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureNode
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.text.PDFTextStripper

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import scala.jdk.CollectionConverters.*

/** VISUALS DOC-01 and VA-DOC-01b/c on the PDF writer: the text golden of a fixture document with its cover and a
  * picture, equal bytes for equal documents, neutral metadata, the notice and the page count on every page, a name in a
  * script the fonts cannot draw, and the tagged structure (reading order, alternative text, language, artifacts). `DOSEGRAM_UPDATE_GOLDENS=<repository root>` rewrites the golden; `DOSEGRAM_PDF_PREVIEW=<file>` keeps the
  * fixture PDF for a look.
  */
class PdfWriterSuite extends munit.FunSuite:

  private val fonts = PdfFonts.in(Path.of(sys.env("DOSEGRAM_FONTS_DIR")))

  private def textOf(bytes: Array[Byte]): List[String] =
    val pdf = Loader.loadPDF(bytes)
    try
      (1 to pdf.getNumberOfPages).toList.map: page =>
        val stripper = PDFTextStripper()
        stripper.setStartPage(page)
        stripper.setEndPage(page)
        stripper.getText(pdf)
    finally pdf.close()

  test("the fixture document reads back as its golden text, page by page"):
    val bytes = PdfWriter.write(PdfFixture.document, fonts)
    sys.env.get("DOSEGRAM_PDF_PREVIEW").foreach(file => Files.write(Path.of(file), bytes))
    val actual = textOf(bytes).zipWithIndex.map((text, index) => s"--- page ${index + 1}\n$text").mkString
    sys.env
      .get("DOSEGRAM_UPDATE_GOLDENS")
      .foreach(root => Files.writeString(Path.of(root).resolve(PdfFixture.GoldenFile), actual, UTF_8))
    val expected = Option(getClass.getResourceAsStream(PdfFixture.GoldenResource))
      .map(stream => String(stream.readAllBytes(), UTF_8))
      .getOrElse(fail(s"${PdfFixture.GoldenResource} is not on the test classpath"))
    assertEquals(actual, expected)

  test("equal documents give equal bytes (VA-DOC-01b)"):
    assertEquals(
      PdfWriter.write(PdfFixture.document, fonts).toList,
      PdfWriter.write(PdfFixture.document, fonts).toList
    )

  test("the metadata carries fixed neutral strings and the document's instant (VA-DOC-01c)"):
    val pdf = Loader.loadPDF(PdfWriter.write(PdfFixture.document, fonts))
    try
      val info = pdf.getDocumentInformation
      assertEquals(info.getTitle, "Record summary")
      assertEquals(info.getAuthor, "Dosegram")
      assertEquals(info.getProducer, "Dosegram")
      assertEquals(info.getCreationDate.toInstant, PdfFixture.createdAt)
      assertEquals(pdf.getDocumentCatalog.getLanguage, "en")
      val xmp = String(pdf.getDocumentCatalog.getMetadata.exportXMPMetadata().readAllBytes(), UTF_8)
      assert(xmp.contains("<rdf:li xml:lang=\"x-default\">Record summary</rdf:li>"), xmp)
      assert(pdf.getDocumentCatalog.getViewerPreferences.displayDocTitle(), "the title is the window title")
    finally pdf.close()

  test("the golden has a cover page and the sections after it; the page count is the golden's"):
    val pages = textOf(PdfWriter.write(PdfFixture.document, fonts))
    assertEquals(pages.size, PdfFixture.GoldenPages)
    assert(pages.head.contains("Made on 10 Nov 2026 at 11:30"), pages.head)
    assert(!pages.head.contains("Metformin"), "the sections start after the cover")
    assert(pages(1).startsWith("Charts"), pages(1))

  test("the file is tagged: the structure tree reads in order, the figure has its alternative text"):
    val pdf = Loader.loadPDF(PdfWriter.write(PdfFixture.document, fonts))
    try
      val catalog = pdf.getDocumentCatalog
      assert(catalog.getMarkInfo.isMarked, "MarkInfo /Marked true")
      val root = catalog.getStructureTreeRoot
      def walk(node: PDStructureNode): List[PDStructureElement] =
        node.getKids.asScala.toList.collect { case element: PDStructureElement => element :: walk(element) }.flatten
      val elements = walk(root)
      assertEquals(elements.head.getStructureType, "Document")
      val roles = elements.map(_.getStructureType)
      assertEquals(roles.take(4), List("Document", "H1", "P", "P"))
      assertEquals(roles.count(_ == "H2"), PdfFixture.document.sections.size)
      assert(roles.containsSlice(List("Table", "TR", "TH")), roles.toString)
      val figures = elements.filter(_.getStructureType == "Figure")
      assertEquals(figures.map(_.getAlternateDescription), List(PdfFixture.FigureAlt))
      assertEquals(Option(root.getParentTree).isDefined, true)
      // Every page's sequences lead back to their elements; the furniture is an artifact on every page.
      pdf.getPages.asScala.zipWithIndex.foreach: (page, index) =>
        assertEquals(page.getStructParents, index)
        val content = String(page.getContents.readAllBytes(), UTF_8)
        assert(content.contains("/Artifact BMC"), s"page ${index + 1} marks its furniture")
        assert(content.contains("/MCID 0"), s"page ${index + 1} marks its content")
    finally pdf.close()

  test("the picture is embedded at its own pixels, once, on the figure's page"):
    val pdf = Loader.loadPDF(PdfWriter.write(PdfFixture.document, fonts))
    try
      val images = pdf.getPages.asScala.toList.flatMap: page =>
        val resources = page.getResources
        resources.getXObjectNames.asScala.toList.map(resources.getXObject).collect { case image: PDImageXObject => image }
      assertEquals(images.map(image => (image.getWidth, image.getHeight)), List((PdfFixture.PictureWidth, PdfFixture.PictureHeight)))
    finally pdf.close()

  test("a figure without its picture shows the document's line in its place, and no image"):
    val document = PdfFixture.document.copy(
      figureOmitted = "This chart could not be drawn. Its text follows.",
      sections = List(PdfSection("Charts", List(PdfBlock.Figure(None, "Trends"), PdfBlock.Paragraph("Water: 2 l a day."))))
    )
    val bytes = PdfWriter.write(document, fonts)
    val text = textOf(bytes).mkString
    assert(text.contains("This chart could not be drawn. Its text follows."), text)
    assert(text.contains("Water: 2 l a day."), text)
    val pdf = Loader.loadPDF(bytes)
    try assert(pdf.getPages.asScala.forall(_.getResources.getXObjectNames.asScala.isEmpty), "no image is embedded")
    finally pdf.close()

  test("the language of the document is its own"):
    val pdf = Loader.loadPDF(PdfWriter.write(PdfFixture.document.copy(language = "uk"), fonts))
    try assertEquals(pdf.getDocumentCatalog.getLanguage, "uk")
    finally pdf.close()

  test("only PNG bytes become a picture, read at their own size"):
    assertEquals(PdfImage.png(Array[Byte](1, 2, 3)), None)
    val image = PdfImage.png(PdfFixture.picture).getOrElse(fail("the fixture is a PNG"))
    assertEquals((image.width, image.height), (PdfFixture.PictureWidth, PdfFixture.PictureHeight))
    assertEquals(PdfImage.png(PdfFixture.picture), Some(image), "equal bytes, equal pictures")

  test("every page carries the notice and its page count; a long document breaks its tables across pages"):
    val pages = textOf(PdfWriter.write(PdfFixture.document, fonts))
    assert(pages.size >= 2, s"${pages.size} pages")
    pages.zipWithIndex.foreach: (text, index) =>
      assert(text.contains("Recorded entries only. Not medical advice."), s"page ${index + 1}")
      assert(text.contains(s"Page ${index + 1} of ${pages.size}"), s"page ${index + 1}")

  test("a character the fonts cannot draw is replaced, and the file is still made"):
    val document = PdfFixture.document.copy(
      sections = List(PdfSection("Medications", List(PdfBlock.Paragraph("Vitamin 💊 D"))))
    )
    val text = textOf(PdfWriter.write(document, fonts)).mkString
    assert(text.contains("Vitamin ? D"), text)

/** A record summary of three months with two medications, long enough for a second page. */
object PdfFixture:
  val GoldenFile = "report-pdf/test/resources/goldens/record-summary.txt"
  val GoldenResource = "/goldens/record-summary.txt"
  val createdAt: Instant = Instant.parse("2026-11-10T09:30:00Z")

  /** The number of pages of the golden: the cover and the sections after it. */
  val GoldenPages = 4

  val PictureWidth = 480
  val PictureHeight = 360
  val FigureAlt = "Water, 7 days: 2.1 l a day on average from 5 logged days."

  /** A plain chart-like PNG drawn here, so the fixture needs no rasteriser; the PNG writer gives equal bytes. */
  lazy val picture: Array[Byte] =
    val image = java.awt.image.BufferedImage(PictureWidth, PictureHeight, java.awt.image.BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.setColor(java.awt.Color.WHITE)
    g.fillRect(0, 0, PictureWidth, PictureHeight)
    g.setColor(java.awt.Color.DARK_GRAY)
    (0 until 7).foreach(day => g.fillRect(30 + day * 62, 300 - day * 30, 40, 30 + day * 30))
    g.dispose()
    val out = java.io.ByteArrayOutputStream()
    javax.imageio.ImageIO.write(image, "png", out)
    out.toByteArray

  private val months = List("Aug 2026", "Sep 2026", "Oct 2026", "Nov 2026")

  val document: PdfDocument = PdfDocument(
    title = "Record summary",
    period = "13 Aug 2026 to 10 Nov 2026",
    notice = "Recorded entries only. Not medical advice.",
    footer = "Record summary",
    createdAt = createdAt,
    cover = List(
      "This document lists entries recorded by the user in Dosegram. It is not a medical record and contains " +
        "no medical advice or interpretation.",
      "Made on 10 Nov 2026 at 11:30, time zone Europe/Kyiv.",
      "Sections: Charts, Medications, Medication records, Sleep, Mood, Water, Definitions."
    ),
    figureOmitted = "This chart could not be drawn. Its text follows.",
    sections = List(
      PdfSection(
        "Charts",
        List(
          PdfBlock.Subheading("Water, 7 days"),
          PdfBlock.Figure(PdfImage.png(picture), FigureAlt),
          PdfBlock.Paragraph(FigureAlt)
        )
      ),
      PdfSection(
        "Medications",
        List(
          PdfBlock.Table(
            List("Medication", "Dose", "Schedule", "Status", "Instructions"),
            List(
              List("Metformin", "500 mg", "every day 08:00, 20:00", "Active", "With food"),
              List("Vitamin D", "1000 IU", "on Mon, Wed, Fri 09:00", "Paused", ""),
              List("Ibuprofen", "200 mg", "as needed", "Active", "No more than the label says, as written by me")
            ),
            Set.empty
          )
        )
      ),
      PdfSection(
        "Medication records",
        List("Metformin 500 mg", "Vitamin D 1000 IU").flatMap: name =>
          List(
            PdfBlock.Subheading(name),
            PdfBlock.Table(
              List("Month", "Scheduled", "On time", "Late", "Skipped", "Not confirmed", "No record"),
              months.map(month => List(month, "38", "33", "3", "1", "1", "0")),
              Set(1, 2, 3, 4, 5, 6)
            ),
            PdfBlock.Paragraph("Taken: 144 of 152 resolved doses (94%).")
          )
      ),
      PdfSection(
        "Sleep",
        List(
          PdfBlock.Table(
            List("Month", "Nights", "Mean length"),
            months.map(month => List(month, "27", "7 h 12 min")),
            Set(1, 2)
          )
        )
      ),
      PdfSection(
        "Mood",
        List(
          PdfBlock.Table(List("Month", "Check-ins", "Days with a check-in"), months.map(List(_, "41", "26")), Set(1, 2)),
          PdfBlock.Table(
            List("Recorded step", "Check-ins"),
            List("Very pleasant", "Pleasant", "Neutral", "Unpleasant", "Very unpleasant").map(List(_, "12")),
            Set(1)
          )
        )
      ),
      PdfSection(
        "Water",
        List(
          PdfBlock.Table(
            List("Month", "Days recorded", "Total", "Mean per recorded day", "Goal days"),
            months.map(List(_, "25", "51 250 ml", "2 050 ml", "18 of 25")),
            Set(1, 2, 3, 4)
          )
        )
      ),
      PdfSection(
        "Definitions",
        List.fill(6)(
          PdfBlock.Paragraph(
            "Scheduled: doses a schedule planned in the period. On time and late: doses recorded as taken, inside or " +
              "after the window of the schedule. Not confirmed: doses with no answer before the window closed."
          )
        )
      )
    )
  )
end PdfFixture
