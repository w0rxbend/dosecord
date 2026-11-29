package dosegram.render.pdf

import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.color.PDColorSpace
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject

import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import javax.imageio.ImageIO

/** A card's PNG as a PDF image of the same pixels: the colour in one Flate stream with the PNG "Up" predictor, and the
  * transparency, when a pixel has any, in a soft mask of the same kind. PDFBox's own encoder tries five predictors on
  * every row and compresses at the default level: about 370 ms for a 2160 px card, the bulk of a record summary's time,
  * which a loaded host stretched past a test's 30 s (verification of 2026-11-29, second round). This reads the decoded
  * bytes in one pass and compresses for speed; the file stays far under its cap.
  */
object PdfFigure:

  def xObject(pdf: PDDocument, png: Array[Byte]): PDImageXObject =
    val image = Option(ImageIO.read(ByteArrayInputStream(png))).getOrElse(throw IllegalArgumentException("not a PNG"))
    val (rgb, alpha) = channels(image)
    val colour = stream(pdf, rgb, image.getWidth, image.getHeight, PDDeviceRGB.INSTANCE, 3)
    if alpha.exists(_ != -1) then
      colour.getCOSObject.setItem(
        COSName.SMASK,
        stream(pdf, alpha, image.getWidth, image.getHeight, PDDeviceGray.INSTANCE, 1)
      )
    colour

  /** The red, green and blue bytes of every pixel, and its alpha byte (-1 is opaque). */
  private def channels(image: BufferedImage): (Array[Byte], Array[Byte]) =
    val pixels = image.getWidth * image.getHeight
    val (rgb, alpha) = (Array.ofDim[Byte](pixels * 3), Array.fill[Byte](pixels)(-1))
    image.getType match
      case BufferedImage.TYPE_4BYTE_ABGR | BufferedImage.TYPE_3BYTE_BGR =>
        val data = image.getRaster.getDataBuffer.asInstanceOf[DataBufferByte].getData
        val hasAlpha = image.getType == BufferedImage.TYPE_4BYTE_ABGR
        val step = if hasAlpha then 4 else 3
        val first = if hasAlpha then 1 else 0
        var i = 0
        while i < pixels do
          val at = i * step
          if hasAlpha then alpha(i) = data(at)
          rgb(i * 3) = data(at + first + 2)
          rgb(i * 3 + 1) = data(at + first + 1)
          rgb(i * 3 + 2) = data(at + first)
          i += 1
      case _ =>
        val argb = image.getRGB(0, 0, image.getWidth, image.getHeight, null, 0, image.getWidth)
        var i = 0
        while i < pixels do
          alpha(i) = (argb(i) >>> 24).toByte
          rgb(i * 3) = (argb(i) >>> 16).toByte
          rgb(i * 3 + 1) = (argb(i) >>> 8).toByte
          rgb(i * 3 + 2) = argb(i).toByte
          i += 1
    (rgb, alpha)

  /** `bytes` as rows of `channels` bytes a pixel, each after its filter byte 2 ("Up": the difference from the row
    * above), compressed with Flate.
    */
  private def stream(
      pdf: PDDocument,
      bytes: Array[Byte],
      width: Int,
      height: Int,
      space: PDColorSpace,
      channels: Int
  ): PDImageXObject =
    val rowBytes = width * channels
    val filtered = Array.ofDim[Byte](height * (rowBytes + 1))
    var y = 0
    while y < height do
      val (from, to) = (y * rowBytes, y * (rowBytes + 1))
      filtered(to) = 2
      var x = 0
      while x < rowBytes do
        val above = if y == 0 then 0 else bytes(from - rowBytes + x)
        filtered(to + 1 + x) = (bytes(from + x) - above).toByte
        x += 1
      y += 1
    val image =
      PDImageXObject(pdf, ByteArrayInputStream(deflated(filtered)), COSName.FLATE_DECODE, width, height, 8, space)
    val parameters = COSDictionary()
    parameters.setInt(COSName.PREDICTOR, 15)
    parameters.setInt(COSName.COLORS, channels)
    parameters.setInt(COSName.BITS_PER_COMPONENT, 8)
    parameters.setInt(COSName.COLUMNS, width)
    image.getCOSObject.setItem(COSName.DECODE_PARMS, parameters)
    image

  private def deflated(bytes: Array[Byte]): Array[Byte] =
    val deflater = Deflater(Deflater.BEST_SPEED)
    try
      deflater.setInput(bytes)
      deflater.finish()
      val out = ByteArrayOutputStream()
      val buffer = Array.ofDim[Byte](65536)
      while !deflater.finished() do out.write(buffer, 0, deflater.deflate(buffer))
      out.toByteArray
    finally deflater.end()
