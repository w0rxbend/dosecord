package dosegram.core.ports

import java.time.Instant
import java.util.UUID

/** The consent purposes that the statistics, hydration and mood use cases check. The `id` strings are the canonical
  * purpose identifiers of PRODUCT_SPEC R-IDC-6; the consent ledger of ROADMAP G2.8 owns the full list.
  */
enum ConsentPurpose(val id: String):
  case Medication extends ConsentPurpose("medication")
  case Hydration extends ConsentPurpose("hydration")
  case Mood extends ConsentPurpose("mood")
  case Sleep extends ConsentPurpose("sleep")
  case CrossDomainPatterns extends ConsentPurpose("cross_domain_patterns")

  /** Delivery of personal report images into the chat (BOT_UX BUX-IMG-04). */
  case ImagesInChat extends ConsentPurpose("images_in_chat")

  /** Meal records (PRODUCT_SPEC section 8.12). */
  case Nutrition extends ConsentPurpose("nutrition")

  /** Imports from a file (PRODUCT_SPEC section 8.17, R-IMX-8). One consent covers both sources of this wave, the
    * Dosegram CSV template and the Apple Health export: `consent_state` holds one row per purpose (supervisor decision,
    * 2026-11-14).
    */
  case Import extends ConsentPurpose("import")

object ConsentPurpose:
  def ofId(id: String): Option[ConsentPurpose] = values.find(_.id == id)

/** Whether an account has an active consent for a purpose (PRODUCT_SPEC R-IDC-9: a feature of a domain without an
  * active consent is unavailable, and its data is not shown).
  */
trait ConsentCheck:
  def isGranted(accountId: UUID, purpose: ConsentPurpose): Boolean

/** What the user agreed to: the version of the privacy notice, the statement shown at the confirming tap and the locale
  * it was shown in (PRODUCT_SPEC R-IDC-8, R-LOC-11).
  */
final case class ConsentNotice(policyVersion: Int, statement: String, locale: String):
  require(policyVersion > 0, "a notice version is positive")
  require(statement.nonEmpty, "a consent statement must not be empty")
  require(locale.nonEmpty, "a consent is recorded with the locale of its text")

/** The enrollment tap (PRODUCT_SPEC R-IDC-7). Both instants are that tap. An older two-tap card still stores the first
  * tap and the confirming tap.
  */
final case class ConsentTaps(agreedAt: Instant, confirmedAt: Instant):
  require(!confirmedAt.isBefore(agreedAt), "the confirming tap does not come before the first one")

/** One purpose that an account has granted, as the ledger holds it. */
final case class GrantedConsent(purpose: ConsentPurpose, grantedAt: Instant, policyVersion: Int)

/** The consent ledger (ARCHITECTURE section 10.2): append-only events and their current state per purpose. A consent is
  * recorded in chat only, on the confirming tap (PRODUCT_SPEC R-IDC-7), and each purpose is revocable on its own
  * (R-IDC-6).
  */
trait ConsentLedger extends ConsentCheck:

  /** Records a grant with both tap times. `false` when the purpose was already granted under the same notice version:
    * nothing is written.
    */
  def grant(accountId: UUID, purpose: ConsentPurpose, notice: ConsentNotice, taps: ConsentTaps): Boolean

  /** Records the adult attestation of onboarding (PRODUCT_SPEC R-IDC-6): an `attestation` event with the hash and
    * locale of the statement the person confirmed, at the instant of the tap. It is not a purpose, so it has no state
    * and is never withdrawn; leaving the service is account deletion.
    */
  def attest(accountId: UUID, statement: ConsentNotice, at: Instant): Unit

  /** Records a withdrawal. `false` when the purpose was not granted: nothing is written. */
  def withdraw(accountId: UUID, purpose: ConsentPurpose, at: Instant): Boolean

  /** The purposes granted now, in the order they were granted. */
  def granted(accountId: UUID): List[GrantedConsent]
