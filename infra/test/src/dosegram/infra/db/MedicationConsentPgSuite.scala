package dosegram.infra.db

import dosegram.contracts.HhMm
import dosegram.contracts.Weekday
import dosegram.core.domain.Rule
import dosegram.core.domain.SlotGroup
import dosegram.core.ports.ConsentPurpose
import dosegram.core.scheduling.CreateSchedule

import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import scala.language.implicitConversions

/** ROADMAP G2.8, AC-IDC-1: no medication row can be written without an active medication consent. The use case refuses
  * the write, and the database refuses a direct insert, including after the consent was withdrawn.
  */
class MedicationConsentPgSuite extends PgSuite:

  private val t0 = Instant.parse("2026-09-21T08:00:00Z")
  private val utc = ZoneId.of("UTC")
  private val everyDay = Rule.FixedTimes(List(SlotGroup(Weekday.values.toList, List(HhMm.unsafe("09:00")))))
  private lazy val fixtures = Fixtures(dataSource)

  override def beforeEach(context: BeforeEach): Unit =
    withConnection: conn =>
      val st = conn.createStatement()
      try st.execute("TRUNCATE medications, consent_events, consent_state, audit_log, users CASCADE")
      finally st.close()

  private def medicationCount: Long = withConnection: conn =>
    given Connection = conn
    sql"SELECT count(*) FROM medications".queryOne[Long]().get

  private def insertMedication(account: UUID): Unit = withConnection: conn =>
    given Connection = conn
    val id = UUID.randomUUID()
    sql"""INSERT INTO medications (id, user_id, name_enc, name_hmac, status)
          VALUES ($id, $account, decode('01', 'hex'), decode('02', 'hex'), 'active')""".execute()

  test("create writes no medication without an active medication consent"):
    val account = fixtures.account()
    fixtures.grant(account, ConsentPurpose.Hydration)
    val refused = fixtures.lifecycle(MutableClock(t0)).create(CreateSchedule(account, "Vitamin D", everyDay, utc))
    assertEquals(refused, Left(List("consent_required")))
    assertEquals(medicationCount, 0L, "the refused create stored nothing")

    fixtures.grant(account, ConsentPurpose.Medication)
    fixtures.uow.transaction(_.consents.withdraw(account, ConsentPurpose.Medication, t0))
    val withdrawn = fixtures.lifecycle(MutableClock(t0)).create(CreateSchedule(account, "Vitamin D", everyDay, utc))
    assertEquals(withdrawn, Left(List("consent_required")))
    assertEquals(medicationCount, 0L, "a withdrawn consent is not active")

    fixtures.grant(account, ConsentPurpose.Medication)
    val created = fixtures.lifecycle(MutableClock(t0)).create(CreateSchedule(account, "Vitamin D", everyDay, utc))
    assert(created.isRight, "an active consent lets the use case write the row")
    assertEquals(medicationCount, 1L)

  test("a direct insert is refused without an active medication consent and kept once it is active"):
    val account = fixtures.account()
    intercept[SQLException](insertMedication(account))
    assertEquals(medicationCount, 0L)

    fixtures.grant(account, ConsentPurpose.Medication)
    fixtures.uow.transaction(_.consents.withdraw(account, ConsentPurpose.Medication, t0))
    intercept[SQLException](insertMedication(account))
    assertEquals(medicationCount, 0L, "granted = false is not an active consent")

    fixtures.grant(account, ConsentPurpose.Medication)
    insertMedication(account)
    assertEquals(medicationCount, 1L)
