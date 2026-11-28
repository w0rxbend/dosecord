package dosegram.render.pdf

import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat

/** A document of text and pictures to lay out on A4 pages (VISUALS_AND_ANALYTICS DOC-01). The caller writes every word;
  * the writer only places it. `createdAt` is the one instant in the file, so equal documents give equal bytes. `cover`
  * is the rest of the first page under the title and the period; with a cover the sections start on page 2. `language`
  * is the document's language tag (BCP 47), and `figureOmitted` stands where a picture could not be drawn.
  */
final case class PdfDocument(
    title: String,
    period: String,
    notice: String,
    footer: String,
    createdAt: Instant,
    sections: List[PdfSection],
    cover: List[String] = Nil,
    language: String = "en",
    figureOmitted: String = ""
)

final case class PdfSection(heading: String, blocks: List[PdfBlock])

enum PdfBlock:
  case Paragraph(text: String)
  case Subheading(text: String)

  /** Cells of text; the columns in `numeric` are right aligned. */
  case Table(header: List[String], rows: List[List[String]], numeric: Set[Int])

  /** A picture with its alternative text; without `image` the document's `figureOmitted` stands in its place. */
  case Figure(image: Option[PdfImage], alt: String)

/** A PNG picture and its size in pixels. Two pictures are equal when their bytes are, and the text form names the hash
  * of the bytes, so equal documents still give equal bytes.
  */
final class PdfImage private (png: Array[Byte], val width: Int, val height: Int):
  val sha256: String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png))
  def bytes: Array[Byte] = png.clone()
  def byteCount: Int = png.length

  override def equals(other: Any): Boolean = other match
    case that: PdfImage => that.sha256 == sha256
    case _              => false

  override def hashCode: Int = sha256.hashCode
  override def toString: String = s"PdfImage($sha256)"

object PdfImage:
  private val Signature = Array[Byte](0x89.toByte, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a)

  /** The picture of PNG bytes, read from the image header; `None` for anything else. */
  def png(bytes: Array[Byte]): Option[PdfImage] =
    def int(at: Int): Int = java.nio.ByteBuffer.wrap(bytes, at, 4).getInt
    val isPng =
      bytes.length > 24 && bytes.take(8).sameElements(Signature) && String(bytes.slice(12, 16), "US-ASCII") == "IHDR"
    Option.when(isPng && int(16) > 0 && int(20) > 0)(PdfImage(bytes.clone(), int(16), int(20)))

/** The pinned font pack (report-renderer/fonts): the writer never reads a system font. */
final case class PdfFonts(regular: Path, medium: Path, semiBold: Path, display: Path)

object PdfFonts:

  /** The files of the pack in `directory`. */
  def in(directory: Path): PdfFonts =
    PdfFonts(
      regular = directory.resolve("IBMPlexSans-Regular.ttf"),
      medium = directory.resolve("IBMPlexSans-Medium.ttf"),
      semiBold = directory.resolve("IBMPlexSans-SemiBold.ttf"),
      display = directory.resolve("Geologica-SemiBold.ttf")
    )
