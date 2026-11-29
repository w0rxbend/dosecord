package dosegram.core.domain

/** The regions of residence onboarding offers (PRODUCT_SPEC R-IDC-4, BOT_UX section 5.3 step G), by the code the
  * account and the consent ledger store. "Other" is not a region: it ends onboarding. A region is served only when the
  * deployment lists it (setting `ONBOARDING_REGIONS`, empty by default); the owner enables a region once OA-11 records
  * a cleared position for it.
  */
enum Region(val code: String):
  case EuEea extends Region("eu_eea")
  case Ukraine extends Region("ua")

object Region:
  def ofCode(code: String): Option[Region] = values.find(_.code == code)

  /** Every region: what a composition built without the deployment's setting serves (tests, the console). */
  val all: Set[Region] = values.toSet
