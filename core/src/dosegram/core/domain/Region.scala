package dosegram.core.domain

/** The region of residence a person declares at onboarding (PRODUCT_SPEC R-IDC-4, BOT_UX step G): one of a short list,
  * stored as its code. Nothing derives it from a phone number, an address or a location (R-IDC-22).
  */
enum Region(val code: String):
  case Eu extends Region("eu")
  case Ua extends Region("ua")
  case Other extends Region("other")

object Region:

  def ofCode(code: String): Option[Region] = values.find(_.code == code)

  /** The region-list setting (PRODUCT_SPEC R-IDC-4): codes separated by commas, blank for none. A region is enabled
    * only when the owner has recorded a cleared legal position for it, so an unknown code is an error, never ignored.
    */
  def parseList(text: String): Either[String, Set[Region]] =
    val codes = text.split(',').map(_.trim).filter(_.nonEmpty).toList
    val unknown = codes.filter(ofCode(_).isEmpty)
    if unknown.nonEmpty then
      Left(s"unknown region code(s) ${unknown.mkString(", ")}; expected ${values.map(_.code).mkString(", ")}")
    else Right(codes.flatMap(ofCode).toSet)
