package dosegram.app

import dosegram.core.application.capture.ImportChat
import dosegram.core.application.exports.ExportMessages
import dosegram.core.ports.CardPage
import dosegram.core.ports.Clock
import dosegram.core.ports.RecordSummaryRenderer
import dosegram.core.ports.SummaryBlock
import dosegram.core.ports.SummaryDocument
import dosegram.core.ports.UnitOfWork
import dosegram.infra.RenderSettings
import dosegram.render.pdf.PdfBlock
import dosegram.render.pdf.PdfDocument
import dosegram.render.pdf.PdfFonts
import dosegram.render.pdf.PdfImage
import dosegram.render.pdf.PdfSection
import dosegram.render.pdf.PdfWriter

import java.nio.file.Files
import java.nio.file.Path
import scala.util.control.NonFatal

/** The record summary drawn by the PDF writer (VISUALS DOC-01): the core's document becomes the writer's, with the
  * pinned font pack of `RENDER_FONTS_DIR` and each chart drawn at the document zoom. A chart that cannot be drawn, or
  * that would take the pictures past [[PdfRecordSummaryRenderer.PictureBudget]], is its text alone; a file still past
  * [[PdfRecordSummaryRenderer.MaxBytes]] is made again without pictures. A failure is its class name only, never
  * content.
  */
final class PdfRecordSummaryRenderer(fonts: PdfFonts, figures: FigureDrawing = FigureDrawing.unavailable)
    extends RecordSummaryRenderer:
  import PdfRecordSummaryRenderer.*

  override def render(document: SummaryDocument): Either[String, Array[Byte]] =
    try
      val full = PdfWriter.write(pdfOf(document, figures), fonts)
      if full.length <= MaxBytes then Right(full)
      else
        val plain = PdfWriter.write(pdfOf(document, FigureDrawing.unavailable), fonts)
        Either.cond(plain.length <= MaxBytes, plain, "TooLarge")
    catch case NonFatal(cause) => Left(cause.getClass.getSimpleName)

object PdfRecordSummaryRenderer:

  /** The largest record summary (supervisor decision, 2026-11-28): far under the 50 MB a bot may send as a document,
    * and small enough to seal and keep for its 15 minutes.
    */
  val MaxBytes: Int = 8 * 1024 * 1024

  /** What the pictures of one summary may take together; the charts after it are their text. */
  val PictureBudget: Int = 6 * 1024 * 1024

  /** The renderer over the font pack the settings name, or none: a record summary then fails and the chat says so. */
  def from(render: Option[RenderSettings], figures: FigureDrawing = FigureDrawing.unavailable): RecordSummaryRenderer =
    render
      .map(settings => Path.of(settings.fontsDir))
      .filter(Files.isDirectory(_))
      .fold(RecordSummaryRenderer.unavailable)(directory => PdfRecordSummaryRenderer(PdfFonts.in(directory), figures))

  def pdfOf(document: SummaryDocument, figures: FigureDrawing = FigureDrawing.unavailable): PdfDocument =
    var budget = PictureBudget
    def picture(page: CardPage): Option[PdfImage] =
      figures
        .png(page)
        .toOption
        .flatMap(PdfImage.png)
        .filter(_.byteCount <= budget)
        .map: image =>
          budget -= image.byteCount
          image
    PdfDocument(
      title = document.title,
      period = document.period,
      notice = document.notice,
      footer = document.footer,
      createdAt = document.createdAt,
      sections = document.sections.map: section =>
        PdfSection(
          section.heading,
          section.blocks.map:
            case SummaryBlock.Paragraph(text)              => PdfBlock.Paragraph(text)
            case SummaryBlock.Subheading(text)             => PdfBlock.Subheading(text)
            case SummaryBlock.Table(header, rows, numeric) => PdfBlock.Table(header, rows, numeric)
            case SummaryBlock.Figure(page)                 => PdfBlock.Figure(picture(page), page.altText)
        ),
      cover = document.cover,
      language = document.language,
      figureOmitted = document.figureOmitted
    )

/** The asset store of the adapters, with the files of the exports in it (ROADMAP G10.4): the key of an export resolves
  * to its file while the export has not expired; the key of an import template to the template, which holds no record
  * (ROADMAP G10.5); every other key is an image of `images`.
  */
final class ExportAssetStore(uow: UnitOfWork, clock: Clock, images: AssetStore) extends AssetStore:
  override def put(assetKey: String, bytes: Array[Byte], mime: String): Unit = images.put(assetKey, bytes, mime)
  override def holds(assetKey: String): Boolean = ImportChat.templateOf(assetKey).isDefined || images.holds(assetKey)

  override def load(assetKey: String): Option[Array[Byte]] =
    (ExportMessages.exportIdOf(assetKey), ImportChat.templateOf(assetKey)) match
      case (Some(id), _)       => uow.transaction(_.exports.fileForDelivery(id, clock.now())).map(_.bytes)
      case (_, Some(template)) => Some(template.content.getBytes(java.nio.charset.StandardCharsets.UTF_8))
      case _                   => images.load(assetKey)
