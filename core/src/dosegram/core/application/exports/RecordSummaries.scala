package dosegram.core.application.exports

import dosegram.core.application.insights.RollupService
import dosegram.core.domain.Rule
import dosegram.core.domain.copy.DoseUnits
import dosegram.core.domain.copy.ExportCopy
import dosegram.core.domain.copy.Formats
import dosegram.core.domain.copy.MoodLabels
import dosegram.core.domain.copy.ScheduleWords
import dosegram.core.domain.insights.DateRange
import dosegram.core.domain.insights.DoseBuckets
import dosegram.core.domain.insights.HydrationDay
import dosegram.core.domain.insights.HydrationStats
import dosegram.core.domain.insights.MealDay
import dosegram.core.domain.insights.MealStats
import dosegram.core.domain.insights.MedicationDay
import dosegram.core.domain.insights.MedicationStats
import dosegram.core.domain.insights.MoodStats
import dosegram.core.domain.insights.RollupDomain
import dosegram.core.domain.insights.RollupMetrics
import dosegram.core.domain.insights.SleepStats
import dosegram.core.domain.mood.Valence
import dosegram.core.domain.nutrition.MealType
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.MedicationStatus
import dosegram.core.ports.StoredMedication
import dosegram.core.ports.SummaryBlock
import dosegram.core.ports.SummaryDocument
import dosegram.core.ports.SummarySection
import dosegram.core.ports.Tx

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** The record summary of a period (PRODUCT_SPEC R-IMX-6, VISUALS_AND_ANALYTICS DOC-01, version 2) as a document of text
  * and charts: a cover with the period, the time it was made and what it holds; the chat's cards over the period when
  * `charts` are given ([[SummaryCharts]]), each followed by its text equivalent; the medications with their schedules
  * in words; the dose records by month per medication with the strip of the last 14 days; and the monthly sleep, mood,
  * water and meal figures. Each figure comes from the same pure functions and daily rollups as the statistics of the
  * chat and the Mini App (VA-DOC-01a), read on the caller's transaction. A domain without its consent is named as not
  * included and shows nothing (R-IDC-9). With discreet reminders on, medications are numbered instead of named and
  * their instructions are left out, unless the user chose to include the names. The document carries no account
  * identifier and no interpretation.
  */
final class RecordSummaries(rollups: RollupService, charts: Option[SummaryCharts] = None):
  import RecordSummaries.*

  def document(
      tx: Tx,
      accountId: UUID,
      period: DateRange,
      zone: ZoneId,
      at: Instant,
      withNames: Boolean = false
  ): SummaryDocument =
    def granted(purpose: ConsentPurpose): Boolean = tx.consents.isGranted(accountId, purpose)
    val months = monthsOf(period)
    val discreet = tx.accounts.settingsOf(accountId).exists(_.isDiscreet)
    val medicationsShown = if granted(ConsentPurpose.Medication) then listed(tx, accountId, period) else Nil
    val names = Names(medicationsShown, shown = withNames || !discreet)
    val overview = charts.map(_.overview(tx, accountId, period)).filter(_.nonEmpty)
    val areas = List(
      ExportCopy.sectionMedications -> Option.when(granted(ConsentPurpose.Medication))(
        medications(tx, names)
      ),
      ExportCopy.sectionMedicationRecords -> Option.when(granted(ConsentPurpose.Medication))(
        doseRecords(tx, accountId, period, months, names)
      ),
      ExportCopy.sectionSleep -> Option.when(granted(ConsentPurpose.Sleep))(sleep(tx, accountId, period, months)),
      ExportCopy.sectionMood -> Option.when(granted(ConsentPurpose.Mood))(mood(tx, accountId, period, months)),
      ExportCopy.sectionWater -> Option.when(granted(ConsentPurpose.Hydration))(water(tx, accountId, period, months)),
      ExportCopy.sectionFood -> Option.when(granted(ConsentPurpose.Nutrition))(food(tx, accountId, period, months))
    )
    val body = (overview.map(ExportCopy.sectionCharts -> Some(_)).toList ++ areas).map((heading, blocks) =>
      SummarySection(heading, blocks.getOrElse(List(SummaryBlock.Paragraph(ExportCopy.notShownWithoutConsent))))
    )
    val definitions =
      SummarySection(ExportCopy.sectionDefinitions, ExportCopy.definitions.map(SummaryBlock.Paragraph(_)))
    val leftOut = Option.when(!names.shown && granted(ConsentPurpose.Medication))(ExportCopy.namesLeftOut)
    SummaryDocument(
      title = ExportCopy.summaryTitle,
      period = ExportCopy.periodText(period),
      notice = ExportCopy.notMedicalAdvice,
      footer = ExportCopy.summaryTitle,
      createdAt = at,
      sections = body ::: List(definitions),
      cover = List(
        ExportCopy.scopeStatement,
        ExportCopy.generated(at, zone),
        ExportCopy.includes(body.map(_.heading) :+ definitions.heading)
      ) ++ leftOut,
      language = ExportCopy.languageTag,
      figureOmitted = ExportCopy.chartOmitted
    )

  /** The medications of the file in their order, and the label of each: its name, or its number when names are left
    * out.
    */
  private final case class Names(medications: List[StoredMedication], shown: Boolean):
    private val positions = medications.map(_.id).zipWithIndex.toMap

    def label(medication: StoredMedication): String =
      if shown then medication.name else ExportCopy.item(positions.getOrElse(medication.id, medications.size) + 1)

  // ---------- medications ----------

  private def medications(tx: Tx, names: Names): List[SummaryBlock] =
    if names.medications.isEmpty then List(SummaryBlock.Paragraph(ExportCopy.noMedications))
    else
      val rows = names.medications.map: medication =>
        List(
          names.label(medication),
          doseOf(medication).getOrElse(""),
          schedulesOf(tx, medication.id).mkString("; "),
          statusOf(medication.status)
        ) ++ Option.when(names.shown)(medication.instructions.getOrElse(""))
      val header = if names.shown then ExportCopy.medicationHeader else ExportCopy.numberedMedicationHeader
      List(SummaryBlock.Table(header, rows, numeric = Set.empty))

  /** The medications that are not archived, and the archived ones that have a dose record in the period. */
  private def listed(tx: Tx, accountId: UUID, period: DateRange): List[StoredMedication] =
    val recorded = medicationDays(tx, accountId, period).values.flatMap(_.perMedication.keys).toSet
    tx.medications
      .listAllForAccount(accountId)
      .filter(medication => medication.status != MedicationStatus.Archived || recorded(medication.id))
      .sortBy(_.nameNorm)

  private def schedulesOf(tx: Tx, medicationId: UUID): List[String] =
    tx.schedules
      .listForMedication(medicationId)
      .filter(_.status.dbValue != "archived")
      .flatMap(schedule => tx.revisions.get(schedule.id, schedule.currentRevision))
      .map(revision => ruleInWords(revision.rule))

  private def doseRecords(
      tx: Tx,
      accountId: UUID,
      period: DateRange,
      months: List[DateRange],
      labels: Names
  ): List[SummaryBlock] =
    val days = medicationDays(tx, accountId, period)
    val names = tx.medications.listAllForAccount(accountId).map(m => m.id -> m).toMap
    val withRecords = MedicationStats.perMedication(days.values).filterNot(_._2.isEmpty)
    val strip = charts.toList.flatMap(_.medicationStrip(tx, accountId, period, labels.medications, labels.shown))
    if withRecords.isEmpty then SummaryBlock.Paragraph(ExportCopy.noRecords) :: strip
    else
      val order = labels.medications.map(_.id).zipWithIndex.toMap
      val records = withRecords.toList
        .sortBy((id, _) => (order.getOrElse(id, Int.MaxValue), names.get(id).map(_.nameNorm).getOrElse("")))
        .flatMap: (id, total) =>
          val title = names.get(id).map(m => (labels.label(m) :: doseOf(m).toList).mkString(" ")).getOrElse("")
          val rows = months.flatMap: month =>
            val buckets = bucketsIn(days, id, month)
            Option.unless(buckets.isEmpty)(monthName(month) :: doseCounts(buckets))
          val figures = MedicationStats.figures(total, period)
          val resolved = total.resolved
          val taken = resolved.takenOnTime + resolved.takenLate
          val counted = taken + resolved.skipped + resolved.missed
          List(
            SummaryBlock.Subheading(title),
            SummaryBlock.Table(ExportCopy.doseHeader, rows, numeric = Set(1, 2, 3, 4, 5, 6)),
            SummaryBlock.Paragraph(ExportCopy.taken(taken, counted, figures.adherence.shown.map(_.percent)))
          ) ++ Option.when(total.asNeeded > 0)(SummaryBlock.Paragraph(ExportCopy.asNeeded(total.asNeeded)))
      records ++ strip

  private def bucketsIn(days: Map[java.time.LocalDate, MedicationDay], id: UUID, month: DateRange): DoseBuckets =
    days
      .collect { case (date, day) if month.contains(date) => day.perMedication.getOrElse(id, DoseBuckets.zero) }
      .foldLeft(DoseBuckets.zero)(_.combine(_))

  private def doseCounts(buckets: DoseBuckets): List[String] =
    val scheduled =
      buckets.takenOnTime + buckets.takenLate + buckets.skipped + buckets.missed + buckets.unknown + buckets.open
    List(scheduled, buckets.takenOnTime, buckets.takenLate, buckets.skipped, buckets.missed, buckets.unknown)
      .map(_.toString)

  private def medicationDays(tx: Tx, accountId: UUID, period: DateRange): Map[java.time.LocalDate, MedicationDay] =
    rollups
      .days(tx, accountId, RollupDomain.Medication, period)
      .collect { case (date, RollupMetrics.Medication(day)) => date -> day }

  // ---------- sleep, mood, water ----------

  private def sleep(tx: Tx, accountId: UUID, period: DateRange, months: List[DateRange]): List[SummaryBlock] =
    val nights = SleepStats.byDay(tx.tracking.sleep.liveEpisodes(accountId, period))
    if nights.isEmpty then List(SummaryBlock.Paragraph(ExportCopy.noRecords))
    else
      val rows = months.flatMap: month =>
        val figures = SleepStats.period(nights, month)
        Option.when(figures.nights > 0):
          val mean = figures.averageMinutes.shown.map(m => ExportCopy.minutes(math.round(m).toInt))
          List(monthName(month), figures.nights.toString, mean.getOrElse(ExportCopy.tooFew))
      List(SummaryBlock.Table(ExportCopy.sleepHeader, rows, numeric = Set(1, 2)))

  private def mood(tx: Tx, accountId: UUID, period: DateRange, months: List[DateRange]): List[SummaryBlock] =
    val checkins = tx.tracking.mood.listLive(accountId, period)
    if checkins.isEmpty then List(SummaryBlock.Paragraph(ExportCopy.noRecords))
    else
      val days = MoodStats.byDay(checkins)
      val rows = months.flatMap: month =>
        val figures = MoodStats.period(days, month)
        Option.when(figures.checkIns > 0)(
          List(monthName(month), figures.checkIns.toString, figures.checkInDays.toString)
        )
      val steps = Valence.steps.reverse.map: step =>
        List(MoodLabels.valence(step), checkins.count(_.valence.step == step.step).toString)
      List(
        SummaryBlock.Table(ExportCopy.moodHeader, rows, numeric = Set(1, 2)),
        SummaryBlock.Table(ExportCopy.moodStepHeader, steps, numeric = Set(1))
      )

  private def water(tx: Tx, accountId: UUID, period: DateRange, months: List[DateRange]): List[SummaryBlock] =
    val days: Map[java.time.LocalDate, HydrationDay] = rollups
      .days(tx, accountId, RollupDomain.Hydration, period)
      .collect { case (date, RollupMetrics.Hydration(day)) => date -> day }
    if days.isEmpty then List(SummaryBlock.Paragraph(ExportCopy.noRecords))
    else
      val rows = months.flatMap: month =>
        val figures = HydrationStats.period(days, month)
        Option.when(figures.recordedDays > 0):
          List(
            monthName(month),
            figures.recordedDays.toString,
            ExportCopy.millilitres(figures.totalMl),
            figures.meanMl.shown.map(ExportCopy.millilitres).getOrElse(ExportCopy.tooFew),
            figures.goalDays
              .map(_.shown.map(r => ExportCopy.goalDays(r.numerator, r.denominator)).getOrElse(ExportCopy.tooFew))
              .getOrElse(ExportCopy.noGoal)
          )
      List(SummaryBlock.Table(ExportCopy.waterHeader, rows, numeric = Set(1, 2, 3, 4)))

  // The meal counts of the statistics (MealStats over the nutrition rollup); never the words of a meal.
  private def food(tx: Tx, accountId: UUID, period: DateRange, months: List[DateRange]): List[SummaryBlock] =
    val days: Map[java.time.LocalDate, MealDay] = rollups
      .days(tx, accountId, RollupDomain.Nutrition, period)
      .collect { case (date, RollupMetrics.Nutrition(day)) => date -> day }
    if !days.values.exists(_.meals > 0) then List(SummaryBlock.Paragraph(ExportCopy.noRecords))
    else
      val rows = months.flatMap: month =>
        val figures = MealStats.period(days, month)
        Option.when(figures.meals > 0):
          monthName(month) :: figures.daysWithMeals.toString :: figures.meals.toString ::
            MealType.main.map(meal => figures.daysPerMeal.getOrElse(meal, 0).toString)
      List(SummaryBlock.Table(ExportCopy.foodHeader, rows, numeric = Set(1, 2, 3, 4, 5)))
end RecordSummaries

object RecordSummaries:

  private def MonthFormat = DateTimeFormatter.ofPattern("LLL yyyy", Formats.locale)

  /** The calendar months of the period, each cut to the period. */
  def monthsOf(period: DateRange): List[DateRange] =
    val first = YearMonth.from(period.start)
    val last = YearMonth.from(period.end)
    Iterator
      .iterate(first)(_.plusMonths(1))
      .takeWhile(!_.isAfter(last))
      .map: month =>
        val start = if month == first then period.start else month.atDay(1)
        val end = if month == last then period.end else month.atEndOfMonth
        DateRange.between(start, end)
      .toList

  private def monthName(month: DateRange): String = MonthFormat.format(month.start)

  private def doseOf(medication: StoredMedication): Option[String] =
    DoseUnits.doseText(medication.doseAmount, medication.doseUnit)

  private def statusOf(status: MedicationStatus): String =
    status match
      case MedicationStatus.Active   => ExportCopy.statusActive
      case MedicationStatus.Paused   => ExportCopy.statusPaused
      case MedicationStatus.Archived => ExportCopy.statusArchived

  /** A schedule in the words of the chat wizard: `every day 09:00, 21:00`. */
  def ruleInWords(rule: Rule): String = ScheduleWords.inWords(rule, ExportCopy.asNeededSchedule)
end RecordSummaries
