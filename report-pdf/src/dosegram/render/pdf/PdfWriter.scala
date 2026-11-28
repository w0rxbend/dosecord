package dosegram.render.pdf

import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSString
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDDocumentInformation
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.COSObjectable
import org.apache.pdfbox.pdmodel.common.PDMetadata
import org.apache.pdfbox.pdmodel.common.PDNumberTreeNode
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDMarkInfo
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDMarkedContentReference
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDParentTreeValue
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureNode
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureTreeRoot
import org.apache.pdfbox.pdmodel.documentinterchange.taggedpdf.PDLayoutAttributeObject
import org.apache.pdfbox.pdmodel.documentinterchange.taggedpdf.StandardStructureTypes
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.pdmodel.interactive.viewerpreferences.PDViewerPreferences

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.util.Try

/** Lays a [[PdfDocument]] out on A4 portrait pages with Apache PDFBox (research brief 04 section 11, the JVM fallback):
  * a title block with the cover, a running header, sections of paragraphs, tables that break across pages with their
  * header row repeated, and pictures, and on every page the notice and "Page n of m". Light theme only, in grey levels,
  * so it prints the same in greyscale. Text is real text in the embedded subset of the pinned fonts; no system font is
  * read. The file is tagged as far as PDFBox allows (VISUALS DOC-01, "Format"): a structure tree in reading order
  * (Document, H1, Sect, H2, H3, P, Table, TR, TH, TD, Figure with its alternative text), the running header and footer
  * as artifacts, the language, and the title shown as the window title. The metadata fields carry fixed neutral strings
  * and the one instant of the document, and the file identifier is a hash of the document, so equal documents give
  * equal bytes (VISUALS VA-DOC-01b, VA-DOC-01c).
  */
object PdfWriter:

  def write(document: PdfDocument, fonts: PdfFonts): Array[Byte] =
    val pdf = PDDocument()
    try
      val faces = Faces(
        regular = PDType0Font.load(pdf, fonts.regular.toFile),
        medium = PDType0Font.load(pdf, fonts.medium.toFile),
        semiBold = PDType0Font.load(pdf, fonts.semiBold.toFile),
        display = PDType0Font.load(pdf, fonts.display.toFile)
      )
      val layout = Layout(faces)
      val pages = layout.pages(document)
      val canvas = Canvas(pdf, faces, layout.nodes)
      val drawn =
        pages.zipWithIndex.map((ops, index) => canvas.page(index, ops ++ furniture(faces, document, index, pages.size)))
      structure(pdf, layout.nodes, drawn, canvas.marks.toList)
      describe(pdf, document)
      val out = ByteArrayOutputStream()
      pdf.save(out)
      out.toByteArray
    finally pdf.close()

  // ---------- geometry (points; y grows downwards from the top edge, converted when drawn) ----------

  private[pdf] val PageWidth: Float = PDRectangle.A4.getWidth
  private[pdf] val PageHeight: Float = PDRectangle.A4.getHeight
  private[pdf] val Margin: Float = 56f
  private[pdf] val ContentWidth: Float = PageWidth - 2 * Margin
  private[pdf] val BodyTop: Float = 84f
  private[pdf] val BodyBottom: Float = PageHeight - 72f

  /** The widest a picture is drawn, as a share of the content width: a square card is then about 13.6 cm wide. */
  private[pdf] val FigureShare: Float = 0.8f

  /** Grey levels: 0 is black. Every status is told apart by its words, never by a shade. */
  private[pdf] object Ink:
    val Text = 0.10f
    val Muted = 0.38f
    val Rule = 0.78f
    val Band = 0.93f

  private[pdf] final case class Faces(
      regular: PDType0Font,
      medium: PDType0Font,
      semiBold: PDType0Font,
      display: PDType0Font
  )

  private[pdf] enum Face:
    case Regular, Medium, SemiBold, Display

  /** Where drawn content belongs: an element of the structure tree, or page furniture outside it. */
  private[pdf] enum Tag:
    case Artifact
    case Element(node: Int)

  /** One element of the structure tree; node 0 is the document and every other node names a parent made before it. */
  private[pdf] final case class Node(role: String, parent: Int, alt: Option[String] = None)

  private[pdf] enum Op:
    case Text(x: Float, baseline: Float, face: Face, size: Float, text: String, grey: Float, tag: Tag)
    case Line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, grey: Float)
    case Box(x: Float, top: Float, width: Float, height: Float, grey: Float)
    case Image(x: Float, top: Float, width: Float, height: Float, image: PdfImage, tag: Tag)

  private[pdf] def font(faces: Faces, face: Face): PDType0Font = face match
    case Face.Regular  => faces.regular
    case Face.Medium   => faces.medium
    case Face.SemiBold => faces.semiBold
    case Face.Display  => faces.display

  /** Width of `text` in points. */
  private[pdf] def widthOf(faces: Faces, face: Face, size: Float, text: String): Float =
    font(faces, face).getStringWidth(text) / 1000f * size

  /** `text` with every character the font cannot draw replaced, so a name in another script never fails the file. */
  private[pdf] def drawable(faces: Faces, face: Face, text: String): String =
    val target = font(faces, face)
    val out = StringBuilder()
    text
      .codePoints()
      .forEach: point =>
        val glyph = String(Character.toChars(point))
        if point == '\t'.toInt || point == '\n'.toInt then out.append(' ')
        else if Try(target.encode(glyph)).isSuccess then out.append(glyph)
        else out.append('?')
    out.toString

  /** The running header (pages after the first) and the footer of every page, as artifacts. */
  private def furniture(faces: Faces, document: PdfDocument, index: Int, count: Int): List[Op] =
    val footerBaseline = PageHeight - 40f
    val pageLabel = s"Page ${index + 1} of $count"
    val footer = List(
      Op.Line(Margin, footerBaseline - 14f, PageWidth - Margin, footerBaseline - 14f, 0.5f, Ink.Rule),
      Op.Text(
        Margin,
        footerBaseline,
        Face.Medium,
        8.5f,
        drawable(faces, Face.Medium, document.notice),
        Ink.Text,
        Tag.Artifact
      ),
      Op.Text(
        PageWidth - Margin - widthOf(faces, Face.Regular, 8.5f, pageLabel),
        footerBaseline,
        Face.Regular,
        8.5f,
        pageLabel,
        Ink.Muted,
        Tag.Artifact
      )
    )
    val header =
      if index == 0 then Nil
      else
        val period = drawable(faces, Face.Regular, document.period)
        List(
          Op.Text(
            Margin,
            48f,
            Face.SemiBold,
            9f,
            drawable(faces, Face.SemiBold, document.footer),
            Ink.Text,
            Tag.Artifact
          ),
          Op.Text(
            PageWidth - Margin - widthOf(faces, Face.Regular, 9f, period),
            48f,
            Face.Regular,
            9f,
            period,
            Ink.Muted,
            Tag.Artifact
          ),
          Op.Line(Margin, 58f, PageWidth - Margin, 58f, 0.5f, Ink.Rule)
        )
    header ++ footer

  /** A marked-content sequence drawn on a page: its element, the page, its identifier there and, for a picture, where
    * it sits in PDF coordinates.
    */
  private final case class Mark(node: Int, page: PDPage, pageIndex: Int, mcid: Int, box: Option[PDRectangle])

  /** Draws the pages, each sequence marked with its element or as an artifact, and remembers every marked sequence. */
  private final class Canvas(pdf: PDDocument, faces: Faces, nodes: IndexedSeq[Node]):
    val marks: ListBuffer[Mark] = ListBuffer.empty
    private val images = mutable.Map.empty[String, PDImageXObject]

    def page(index: Int, ops: List[Op]): PDPage =
      val page = PDPage(PDRectangle.A4)
      pdf.addPage(page)
      page.setStructParents(index)
      val stream = PDPageContentStream(pdf, page)
      var mcid = 0
      def marked(tag: Tag, box: Option[PDRectangle])(body: => Unit): Unit =
        tag match
          case Tag.Artifact =>
            stream.beginMarkedContent(COSName.ARTIFACT)
            body
            stream.endMarkedContent()
          case Tag.Element(node) =>
            stream.beginMarkedContent(COSName.getPDFName(nodes(node).role), mcid)
            body
            stream.endMarkedContent()
            marks += Mark(node, page, index, mcid, box)
            mcid += 1
      try
        ops.foreach:
          case Op.Box(x, top, width, height, grey) =>
            marked(Tag.Artifact, None):
              stream.setNonStrokingColor(grey)
              stream.addRect(x, PageHeight - top - height, width, height)
              stream.fill()
          case Op.Line(x1, y1, x2, y2, width, grey) =>
            marked(Tag.Artifact, None):
              stream.setStrokingColor(grey)
              stream.setLineWidth(width)
              stream.moveTo(x1, PageHeight - y1)
              stream.lineTo(x2, PageHeight - y2)
              stream.stroke()
          case Op.Text(x, baseline, face, size, text, grey, tag) =>
            marked(tag, None):
              stream.setNonStrokingColor(grey)
              stream.beginText()
              stream.setFont(font(faces, face), size)
              stream.newLineAtOffset(x, PageHeight - baseline)
              stream.showText(text)
              stream.endText()
          case Op.Image(x, top, width, height, image, tag) =>
            val bottom = PageHeight - top - height
            marked(tag, Some(PDRectangle(x, bottom, width, height))):
              val xObject = images.getOrElseUpdate(
                image.sha256,
                PDImageXObject.createFromByteArray(pdf, image.bytes, s"figure-${images.size + 1}")
              )
              stream.drawImage(xObject, x, bottom, width, height)
      finally stream.close()
      page
  end Canvas

  /** The structure tree in reading order, every marked sequence under its element, and the parent tree that leads from
    * a page's sequences back to their elements.
    */
  private def structure(pdf: PDDocument, nodes: IndexedSeq[Node], pages: List[PDPage], marks: List[Mark]): Unit =
    val catalog = pdf.getDocumentCatalog
    val root = PDStructureTreeRoot()
    catalog.setStructureTreeRoot(root)
    val markInfo = PDMarkInfo()
    markInfo.setMarked(true)
    catalog.setMarkInfo(markInfo)
    val elements = new Array[PDStructureElement](nodes.size)
    nodes.zipWithIndex.foreach: (node, id) =>
      val parent: PDStructureNode = if id == 0 then root else elements(node.parent)
      val element = PDStructureElement(node.role, parent)
      node.alt.foreach(element.setAlternateDescription)
      parent.appendKid(element)
      elements(id) = element
    marks.foreach: mark =>
      val reference = PDMarkedContentReference()
      reference.setMCID(mark.mcid)
      reference.setPage(mark.page)
      elements(mark.node).appendKid(reference)
      mark.box.foreach: box =>
        val layout = PDLayoutAttributeObject()
        layout.setBBox(box)
        elements(mark.node).addAttribute(layout)
    val numbers = java.util.TreeMap[Integer, COSObjectable]()
    pages.indices.foreach: index =>
      val owners = COSArray()
      marks.filter(_.pageIndex == index).sortBy(_.mcid).foreach(mark => owners.add(elements(mark.node)))
      numbers.put(index, PDParentTreeValue(owners))
    val parentTree = PDNumberTreeNode(classOf[PDParentTreeValue])
    parentTree.setNumbers(numbers)
    root.setParentTree(parentTree)
    root.setParentTreeNextKey(pages.size)

  /** Fixed neutral metadata (VA-DOC-01c), the document's own instant and language, the title as the window title, and
    * an identifier derived from its content.
    */
  private def describe(pdf: PDDocument, document: PdfDocument): Unit =
    val info = PDDocumentInformation()
    info.setTitle(document.title)
    info.setAuthor("Dosegram")
    info.setCreator("Dosegram")
    info.setProducer("Dosegram")
    val calendar = GregorianCalendar(TimeZone.getTimeZone("UTC"))
    calendar.setTimeInMillis(document.createdAt.toEpochMilli)
    calendar.set(Calendar.MILLISECOND, 0)
    info.setCreationDate(calendar)
    info.setModificationDate(calendar)
    pdf.setDocumentInformation(info)
    val catalog = pdf.getDocumentCatalog
    catalog.setLanguage(document.language)
    val preferences = PDViewerPreferences()
    preferences.setDisplayDocTitle(true)
    catalog.setViewerPreferences(preferences)
    val metadata = PDMetadata(pdf)
    metadata.importXMPMetadata(xmp(document).getBytes(UTF_8))
    catalog.setMetadata(metadata)
    val digest = MessageDigest.getInstance("SHA-256").digest(document.toString.getBytes(UTF_8)).take(16)
    val id = COSArray()
    id.add(COSString(digest))
    id.add(COSString(digest))
    pdf.getDocument.getTrailer.setItem(COSName.ID, id)

  /** The XMP packet: the title and language, the same neutral producer, and the document's instant. */
  private def xmp(document: PdfDocument): String =
    def escaped(text: String): String =
      text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    val instant =
      DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(document.createdAt.atOffset(ZoneOffset.UTC).withNano(0))
    s"""<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
       |<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
       |<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:pdf="http://ns.adobe.com/pdf/1.3/" xmlns:xmp="http://ns.adobe.com/xap/1.0/">
       |<dc:title><rdf:Alt><rdf:li xml:lang="x-default">${escaped(document.title)}</rdf:li></rdf:Alt></dc:title>
       |<dc:language><rdf:Bag><rdf:li>${escaped(document.language)}</rdf:li></rdf:Bag></dc:language>
       |<pdf:Producer>Dosegram</pdf:Producer><xmp:CreatorTool>Dosegram</xmp:CreatorTool>
       |<xmp:CreateDate>$instant</xmp:CreateDate><xmp:ModifyDate>$instant</xmp:ModifyDate>
       |</rdf:Description></rdf:RDF></x:xmpmeta>
       |<?xpacket end="w"?>""".stripMargin

  /** Turns the document into the operations of each page and the elements of its structure tree. */
  private final class Layout(faces: Faces):
    private val done = ListBuffer.empty[List[Op]]
    private val current = ListBuffer.empty[Op]
    private val tree = mutable.ArrayBuffer(Node(StandardStructureTypes.DOCUMENT, parent = -1))
    private var y = BodyTop
    private var figureOmitted = ""

    def nodes: IndexedSeq[Node] = tree.toIndexedSeq

    def pages(document: PdfDocument): List[List[Op]] =
      figureOmitted = document.figureOmitted
      titleBlock(document)
      document.sections.foreach(section)
      done += current.toList
      done.toList

    private def open(role: String, parent: Int, alt: Option[String] = None): Int =
      tree += Node(role, parent, alt)
      tree.size - 1

    private def newPage(): Unit =
      done += current.toList
      current.clear()
      y = BodyTop

    private def ensure(height: Float): Unit = if y + height > BodyBottom then newPage()

    private def text(x: Float, face: Face, size: Float, line: String, grey: Float, tag: Tag): Unit =
      current += Op.Text(x, y, face, size, line, grey, tag)

    /** One line whose top is at the current position: the baseline sits one font size lower. */
    private def lineBelow(face: Face, size: Float, leading: Float, line: String, grey: Float, tag: Tag): Unit =
      ensure(leading)
      current += Op.Text(Margin, y + size, face, size, line, grey, tag)
      y += leading

    /** The title and the period; with a cover, its paragraphs follow and the sections start on the next page. */
    private def titleBlock(document: PdfDocument): Unit =
      y = 92f
      val title = Tag.Element(open(StandardStructureTypes.H1, 0))
      text(Margin, Face.Display, 28f, drawable(faces, Face.Display, document.title), Ink.Text, title)
      y += 24f
      val period = Tag.Element(open(StandardStructureTypes.P, 0))
      text(Margin, Face.Regular, 12f, drawable(faces, Face.Regular, document.period), Ink.Muted, period)
      y += 14f
      current += Op.Line(Margin, y, PageWidth - Margin, y, 1.2f, Ink.Text)
      y += 22f
      if document.cover.nonEmpty then
        document.cover.foreach(paragraph(_, 0, Face.Regular, 11f, 16f))
        newPage()

    private def section(section: PdfSection): Unit =
      // A heading is kept with the first lines that follow it.
      ensure(64f)
      val sect = open(StandardStructureTypes.SECT, 0)
      val heading = Tag.Element(open(StandardStructureTypes.H2, sect))
      y += 10f
      text(Margin, Face.SemiBold, 14f, drawable(faces, Face.SemiBold, section.heading), Ink.Text, heading)
      y += 8f
      current += Op.Line(Margin, y, Margin + 28f, y, 1.6f, Ink.Text)
      y += 10f
      section.blocks.zipWithIndex.foreach((current, index) => block(current, sect, section.blocks.lift(index + 1)))
      y += 6f

    private def block(block: PdfBlock, parent: Int, next: Option[PdfBlock]): Unit = block match
      case PdfBlock.Paragraph(content)  => paragraph(content, parent, Face.Regular, 10f, 14.5f)
      case PdfBlock.Subheading(content) =>
        // A sub-heading is kept with the first lines after it, or with the whole picture it names.
        val keep = next match
          case Some(PdfBlock.Figure(Some(picture), _)) => 24f + sizeOf(picture)._2 + 14f
          case _                                       => 56f
        ensure(keep)
        y += 6f
        val tag = Tag.Element(open(StandardStructureTypes.H3, parent))
        wrap(Face.SemiBold, 10.5f, content, ContentWidth).foreach(
          lineBelow(Face.SemiBold, 10.5f, 15f, _, Ink.Text, tag)
        )
        y += 3f
      case PdfBlock.Table(header, rows, numeric) => table(header, rows, numeric, parent)
      case PdfBlock.Figure(image, alt)           => figure(image, alt, parent)

    private def paragraph(content: String, parent: Int, face: Face, size: Float, leading: Float): Unit =
      val tag = Tag.Element(open(StandardStructureTypes.P, parent))
      wrap(face, size, content, ContentWidth).foreach(lineBelow(face, size, leading, _, Ink.Text, tag))
      y += 5f

    /** A picture centred at up to [[FigureShare]] of the content width and at most the height of a page body, kept
      * whole on one page. Without its picture, the document's line for an omitted figure stands in its place.
      */
    private def figure(image: Option[PdfImage], alt: String, parent: Int): Unit =
      image match
        case None =>
          val tag = Tag.Element(open(StandardStructureTypes.P, parent))
          wrap(Face.Regular, 9.5f, figureOmitted, ContentWidth)
            .foreach(lineBelow(Face.Regular, 9.5f, 13.5f, _, Ink.Muted, tag))
          y += 5f
        case Some(picture) =>
          val (width, height) = sizeOf(picture)
          ensure(height + 14f)
          y += 4f
          val tag = Tag.Element(open(StandardStructureTypes.Figure, parent, Some(alt)))
          current += Op.Image(Margin + (ContentWidth - width) / 2, y, width, height, picture, tag)
          y += height + 10f

    /** The drawn size of a picture: [[FigureShare]] of the content width, or less to fit the page body. */
    private def sizeOf(picture: PdfImage): (Float, Float) =
      val room = (BodyBottom - BodyTop) * 0.92f
      val wide = ContentWidth * FigureShare
      val tall = wide * picture.height / picture.width
      if tall <= room then (wide, tall) else (room * picture.width / picture.height, room)

    private val CellSize = 9f
    private val CellLeading = 12f
    private val PadX = 6f
    private val PadY = 5f
    private val MinTableShare = 0.62f

    private def table(header: List[String], rows: List[List[String]], numeric: Set[Int], parent: Int): Unit =
      val widths = columnWidths(header, rows, numeric)
      val tableWidth = widths.sum
      val headerLines = header.zip(widths).map((cell, width) => wrap(Face.Medium, CellSize, cell, width - 2 * PadX))
      val headerHeight = headerLines.map(_.size).max * CellLeading + 2 * PadY
      val tableNode = open(StandardStructureTypes.TABLE, parent)
      val headerRow = open(StandardStructureTypes.TR, tableNode)
      val headerTags = header.map(_ => Tag.Element(open(StandardStructureTypes.TH, headerRow)))
      // The header row repeated on a later page is furniture: the tree holds it once.
      def drawHeader(tags: List[Tag]): Unit =
        current += Op.Box(Margin, y, tableWidth, headerHeight, Ink.Band)
        cells(headerLines, widths, numeric, Face.Medium, Ink.Text, tags)
        y += headerHeight
      val rowLines = rows.map(_.zip(widths).map((cell, width) => wrap(Face.Regular, CellSize, cell, width - 2 * PadX)))
      val rowHeights = rowLines.map(lines => lines.map(_.size).maxOption.getOrElse(1) * CellLeading + 2 * PadY)
      // A short table moves whole to the next page rather than leave a row or two behind; a long one keeps at least
      // two rows with its header.
      val whole = headerHeight + rowHeights.sum
      if whole <= (BodyBottom - BodyTop) / 2 then ensure(whole)
      else ensure(headerHeight + rowHeights.take(2).sum)
      drawHeader(headerTags)
      rowLines
        .zip(rowHeights)
        .foreach: (lines, height) =>
          val row = open(StandardStructureTypes.TR, tableNode)
          val tags = lines.map(_ => Tag.Element(open(StandardStructureTypes.TD, row)))
          if y + height > BodyBottom then
            newPage()
            drawHeader(headerTags.map(_ => Tag.Artifact))
          cells(lines, widths, numeric, Face.Regular, Ink.Text, tags)
          y += height
          current += Op.Line(Margin, y, Margin + tableWidth, y, 0.5f, Ink.Rule)
      y += 12f

    /** One row of cells at the current position: the first baseline sits one cap height below the padding. */
    private def cells(
        lines: List[List[String]],
        widths: List[Float],
        numeric: Set[Int],
        face: Face,
        grey: Float,
        tags: List[Tag]
    ): Unit =
      var x = Margin
      lines
        .zip(widths)
        .zip(tags)
        .zipWithIndex
        .foreach:
          case (((cellLines, width), tag), index) =>
            cellLines.zipWithIndex.foreach: (line, row) =>
              val baseline = y + PadY + CellSize + row * CellLeading - 1f
              val left =
                if numeric(index) then x + width - PadX - widthOf(faces, face, CellSize, line) else x + PadX
              current += Op.Text(left, baseline, face, CellSize, line, grey, tag)
            x += width

    /** Natural widths, widened by up to a half and to at least [[MinTableShare]] of the content width, so a narrow
      * table stays compact; when they do not fit, numeric columns keep theirs and the text columns share the rest by
      * their natural widths and wrap.
      */
    private def columnWidths(header: List[String], rows: List[List[String]], numeric: Set[Int]): List[Float] =
      val natural = header.indices.toList.map: index =>
        val cells = header(index) :: rows.flatMap(_.lift(index))
        cells.map(cell => widthOf(faces, Face.Medium, CellSize, drawable(faces, Face.Medium, cell))).max + 2 * PadX
      val total = natural.sum
      if total <= ContentWidth then
        val target = (total * 1.5f).max(ContentWidth * MinTableShare).min(ContentWidth)
        natural.map(_ * target / total)
      else
        val fixed = natural.zipWithIndex.collect { case (width, index) if numeric(index) => width }.sum
        val textTotal = total - fixed
        val room = (ContentWidth - fixed).max(ContentWidth * 0.4f)
        natural.zipWithIndex.map: (width, index) =>
          if numeric(index) then width * (ContentWidth - room).max(0f) / fixed.max(1f) else width * room / textTotal

    /** Greedy word wrap; a word longer than the line is cut. */
    private def wrap(face: Face, size: Float, content: String, width: Float): List[String] =
      val safe = drawable(faces, face, content)
      if safe.isEmpty then List("")
      else
        val lines = ListBuffer.empty[String]
        var line = ""
        safe
          .split(' ')
          .filter(_.nonEmpty)
          .foreach: word =>
            val candidate = if line.isEmpty then word else s"$line $word"
            if widthOf(faces, face, size, candidate) <= width then line = candidate
            else
              if line.nonEmpty then lines += line
              line = cut(face, size, word, width, lines)
        if line.nonEmpty then lines += line
        if lines.isEmpty then List("") else lines.toList

    private def cut(face: Face, size: Float, word: String, width: Float, lines: ListBuffer[String]): String =
      var rest = word
      while widthOf(faces, face, size, rest) > width && rest.length > 1 do
        val fits = (1 to rest.length).takeWhile(n => widthOf(faces, face, size, rest.take(n)) <= width).lastOption
        val n = fits.getOrElse(1)
        lines += rest.take(n)
        rest = rest.drop(n)
      rest
  end Layout
end PdfWriter
