package dosegram.core.ports

import java.time.Instant

/** The record summary as a document of text and charts (VISUALS_AND_ANALYTICS DOC-01, PRODUCT_SPEC R-IMX-6): every word
  * and every number is the core's, so the same view feeds any renderer and the forbidden-phrase gate sees the copy. The
  * renderer only lays it out and draws the laid-out cards. `createdAt` is the one instant the file carries, so two runs
  * give the same bytes. `cover` is the first page under the title and the period, `language` the account's language
  * tag, and `figureOmitted` the line that stands where a chart could not be drawn.
  */
final case class SummaryDocument(
    title: String,
    period: String,
    notice: String,
    footer: String,
    createdAt: Instant,
    sections: List[SummarySection],
    cover: List[String] = Nil,
    language: String = "en",
    figureOmitted: String = ""
)

final case class SummarySection(heading: String, blocks: List[SummaryBlock])

enum SummaryBlock:
  case Paragraph(text: String)

  /** A sub-heading inside a section, such as the name of one medication. */
  case Subheading(text: String)

  /** A table of text cells. `numeric` marks the columns whose cells are right aligned. */
  case Table(header: List[String], rows: List[List[String]], numeric: Set[Int])

  /** One of the chat's cards laid out for the document (light theme, drawn larger by the renderer); its alternative
    * text is the card's own, and the blocks after it are its text equivalent.
    */
  case Figure(page: CardPage)

/** Lays a [[SummaryDocument]] out as a file (a PDF), drawing its figures. A failure is a reason without content, never
  * a record.
  */
trait RecordSummaryRenderer:
  def render(document: SummaryDocument): Either[String, Array[Byte]]

object RecordSummaryRenderer:

  /** A composition without a document renderer: every record summary fails with this reason. */
  val unavailable: RecordSummaryRenderer = _ => Left("no document renderer")

  val Mime = "application/pdf"
