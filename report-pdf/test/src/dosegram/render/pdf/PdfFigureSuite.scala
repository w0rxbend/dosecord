package dosegram.render.pdf

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** A card's PNG becomes a PDF image of the same pixels: colour in one Flate stream, transparency, when there is any, in
  * a soft mask (verification of 2026-11-29, second round: PDFBox's own encoder took about 370 ms per 2160 px card).
  */
class PdfFigureSuite extends munit.FunSuite:

  private def png(image: BufferedImage): Array[Byte] =
    val out = ByteArrayOutputStream()
    ImageIO.write(image, "png", out)
    out.toByteArray

  /** A gradient with a transparent and a half-transparent corner when `alpha`, else opaque. */
  private def card(alpha: Boolean, kind: Int): BufferedImage =
    val image = BufferedImage(64, 48, kind)
    for x <- 0 until 64; y <- 0 until 48 do
      val a = if !alpha then 255 else if x < 8 && y < 8 then 0 else if x > 56 && y > 40 then 128 else 255
      image.setRGB(x, y, (a << 24) | ((x * 4) << 16) | ((y * 5) << 8) | ((x + y) & 0xff))
    image

  private def pixels(image: BufferedImage): Seq[Int] =
    image.getRGB(0, 0, image.getWidth, image.getHeight, null, 0, image.getWidth).toSeq

  private def embedded[A](bytes: Array[Byte])(read: PDImageXObject => A): A =
    val pdf = PDDocument()
    try read(PdfFigure.xObject(pdf, bytes))
    finally pdf.close()

  test("an opaque card is one RGB image of its own pixels, with no soft mask"):
    val source = card(alpha = false, BufferedImage.TYPE_INT_RGB)
    embedded(png(source)): image =>
      assertEquals((image.getWidth, image.getHeight, image.getBitsPerComponent), (64, 48, 8))
      assertEquals(image.getSoftMask, null)
      assertEquals(pixels(image.getImage), pixels(source))

  test("a card with transparent corners keeps them in a soft mask, and every pixel reads back"):
    val source = card(alpha = true, BufferedImage.TYPE_INT_ARGB)
    embedded(png(source)): image =>
      assert(image.getSoftMask != null, "the transparency is kept")
      assertEquals(pixels(image.getImage), pixels(source))

  test("a grey PNG, read through the general path, keeps its pixels"):
    val source = BufferedImage(40, 30, BufferedImage.TYPE_BYTE_GRAY)
    for x <- 0 until 40; y <- 0 until 30 do source.getRaster.setSample(x, y, 0, (x * 6 + y) & 0xff)
    embedded(png(source)): image =>
      assertEquals(image.getSoftMask, null)
      assertEquals(pixels(image.getImage), pixels(source))

  test("equal bytes give equal streams"):
    val bytes = png(card(alpha = true, BufferedImage.TYPE_INT_ARGB))
    def stream = embedded(bytes)(_.getStream.toByteArray.toSeq)
    assertEquals(stream, stream)
