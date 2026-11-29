package dosegram.infra.db

import dosegram.infra.crypto.DataKeys
import dosegram.core.domain.Region
import dosegram.core.ports.ConsentNotice
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ConsentTaps
import dosegram.core.ports.NewMedication

import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import scala.language.implicitConversions

/** ROADMAP G2.8 on Testcontainers Postgres 18 (migration V21): the database refuses a medication row for an account
  * whose medication consent is not on, whatever the write path (AC-IDC-1); the region the account declared is stored
  * with it and on every consent event that follows (R-IDC-8), and the attestation is an event of the same ledger.
  */
class MedicationConsentRulePgSuite extends PgSuite:

  private val t0 = Instant.parse("2026-11-15T09:00:00Z")
  private lazy val fixtures = Fixtures(dataSource)
  private lazy val uow = PgUnitOfWork(dataSource, () => t0, DataKeys.development)
  private val notice = ConsentNotice(1, "I agree that Dosegram stores my medication records.", "en")

  private def insertMedication(account: UUID): Unit =
    uow.transaction(_.medications.insert(NewMedication(UUID.randomUUID(), account, "Canary", None, None, None), t0))

  private def medications(account: UUID): Long = withConnection { conn =>
    given Connection = conn
    sql"SELECT count(*) FROM medications WHERE user_id = $account".queryOne[Long]().get
  }

  test("a medication row is refused without the medication consent and written with it"):
    val account = fixtures.account()
    val refused = intercept[SQLException](insertMedication(account))
    assert(Option(refused.getMessage).exists(_.contains("no medication consent")), refused.getMessage)
    assertEquals(medications(account), 0L)

    uow.transaction(_.consents.grant(account, ConsentPurpose.Medication, notice, ConsentTaps(t0, t0)))
    insertMedication(account)
    assertEquals(medications(account), 1L)

  test("another domain's consent, or a withdrawn medication consent, does not let a medication row in"):
    val account = fixtures.account()
    uow.transaction(_.consents.grant(account, ConsentPurpose.Hydration, notice, ConsentTaps(t0, t0)))
    intercept[SQLException](insertMedication(account))
    uow.transaction(_.consents.grant(account, ConsentPurpose.Medication, notice, ConsentTaps(t0, t0)))
    uow.transaction(_.consents.withdraw(account, ConsentPurpose.Medication, t0.plusSeconds(60)))
    intercept[SQLException](insertMedication(account))
    assertEquals(medications(account), 0L)

  test("the declared region is stored on the account and on each consent event after it; before it, none"):
    val account = fixtures.account()
    uow.transaction(_.consents.grant(account, ConsentPurpose.Mood, notice, ConsentTaps(t0, t0)))
    uow.transaction(_.accounts.recordRegion(account, Region.Ukraine, t0))
    uow.transaction: tx =>
      tx.consents.attest(account, 1, t0)
      tx.consents.grant(account, ConsentPurpose.Medication, notice, ConsentTaps(t0, t0))
    assertEquals(uow.transaction(_.accounts.regionOf(account)), Some(Region.Ukraine))
    val events = withConnection { conn =>
      given Connection = conn
      sql"""SELECT purpose || '|' || action || '|' || coalesce(region, '-') FROM consent_events
            WHERE account_id = $account ORDER BY occurred_at, purpose""".query[String]()
    }
    assertEquals(events.toSet, Set("mood|granted|-", "attestation|attested|ua", "medication|granted|ua"))

  test("a region outside the offered list is refused by the schema"):
    val account = fixtures.account()
    intercept[SQLException]:
      withConnection { conn =>
        given Connection = conn
        sql"UPDATE users SET region = 'us' WHERE id = $account".execute()
      }
end MedicationConsentRulePgSuite
