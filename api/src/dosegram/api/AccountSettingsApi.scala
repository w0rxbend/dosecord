package dosegram.api

import dosegram.contracts.HhMm
import dosegram.core.application.settings.AccountSettingsEdits
import dosegram.core.domain.QuietHours
import dosegram.core.domain.Region
import dosegram.core.domain.copy.Formats
import dosegram.core.domain.copy.IdentityCopy
import dosegram.core.domain.copy.Lang
import dosegram.core.domain.copy.LanguageCopy
import dosegram.core.domain.copy.tr
import dosegram.core.domain.reminders.DayProfile
import dosegram.core.ports.AccountSettings
import dosegram.core.ports.AuditChannel
import dosegram.core.ports.Clock
import dosegram.core.ports.ConsentPurpose
import dosegram.core.ports.ImageTheme
import dosegram.core.ports.ScheduleStatus
import dosegram.core.ports.Tx
import dosegram.core.ports.UnitOfWork
import dosegram.core.scheduling.ScheduleLifecycle

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** The account's own settings and consents (ARCHITECTURE section 9.5, identity-and-consent and schedule-and-reminders):
  * `GET`/`PATCH /settings`, `GET`/`PATCH /notification-settings`, `GET /time-zones`, `POST /time-zone-previews` and
  * `GET /consents`. A settings document carries a version made of its content (API-17), so an edit from the chat in
  * between is a version conflict. The app records no consent of its own (MINI_APP MA-ROLE-2): consents are read from
  * the ledger here and changed in the chat.
  */
final class AccountSettingsApi(uow: UnitOfWork, clock: Clock):
  import AccountSettingsApi.*

  private val lifecycle = ScheduleLifecycle(uow, clock)
  private val edits = AccountSettingsEdits(clock)

  def settings(accountId: UUID): Either[ApiFailure, SettingsView] =
    uow.transactionAs(accountId)(stored(_, accountId).map(settingsView))

  /** Replaces the editable set through the writer the chat's `/settings` shares (BOT_UX section 17). A new time zone
    * moves the schedules that follow the account, in the same transaction.
    */
  def saveSettings(accountId: UUID, version: Long, input: SettingsInput): Either[ApiFailure, SettingsView] =
    uow.transactionAs(accountId): tx =>
      for
        current <- stored(tx, accountId)
        _ <- Either.cond(settingsView(current).version == version, (), ApiFailure.versionConflict())
        zone <- validated(input, current.zone)
        region <- regionOf(input)
        _ <- animatedAllowed(current, input)
      yield
        val saved = edits.saveInZone(tx, accountId, AuditChannel.MiniApp, zone, lifecycle): settings =>
          settings.copy(
            locale = Some(input.language),
            imageTheme = themeOf(input.imageTheme),
            animatedMood = input.animatedMood.getOrElse(settings.animatedMood),
            animatedRecaps = input.animatedRecaps.getOrElse(settings.animatedRecaps),
            region = region.orElse(settings.region)
          )
        input.countsInReports.foreach(edits.setCounts(tx, accountId, AuditChannel.MiniApp, _))
        input.whatsNew.foreach(edits.setWhatsNew(tx, accountId, AuditChannel.MiniApp, _))
        settingsView(
          current.copy(
            zone = zone.getId,
            settings = saved.fold(current.settings)(_.after),
            counts = input.countsInReports.getOrElse(current.counts),
            notes = input.whatsNew.getOrElse(current.notes)
          )
        )

  def notifications(accountId: UUID): Either[ApiFailure, NotificationSettingsView] =
    uow.transactionAs(accountId)(stored(_, accountId).map(notificationView))

  def saveNotifications(
      accountId: UUID,
      version: Long,
      input: NotificationSettingsInput
  ): Either[ApiFailure, NotificationSettingsView] =
    uow.transactionAs(accountId): tx =>
      for
        current <- stored(tx, accountId)
        _ <- Either.cond(notificationView(current).version == version, (), ApiFailure.versionConflict())
        quietHours <- input.quietHours.fold(Right(QuietOff))(quietHoursOf)
      yield
        val saved = edits.save(tx, accountId, AuditChannel.MiniApp): settings =>
          val kept = sameQuiet(effectiveQuiet(settings), quietHours)
          settings.copy(
            quietHours = if kept then settings.quietHours else Some(quietHours),
            isDiscreet = input.discreet
          )
        notificationView(current.copy(settings = saved.fold(current.settings)(_.after)))

  /** A region of the onboarding list, or none to keep the stored one. Any region of the list may be set: the
    * region-list setting decides who may sign up, not where an account lives (ROADMAP G2.8).
    */
  private def regionOf(input: SettingsInput): Either[ApiFailure, Option[Region]] =
    input.region match
      case None       => Right(None)
      case Some(code) =>
        Region.ofCode(code).map(Some(_)).toRight(ApiFailure.invalid(List(FieldError("region", "unsupported"))))

  /** "Animated mood" is turned on only while the mood consent is given, as the chat's switch is (BOT_UX BUX-SET-09);
    * turning it off, or keeping it, is always allowed.
    */
  private def animatedAllowed(current: Stored, input: SettingsInput): Either[ApiFailure, Unit] =
    val turnsOn = input.animatedMood.contains(true) && !current.settings.animatedMood
    Either.cond(!turnsOn || current.moodConsent, (), ApiFailure.consentRequired(ConsentPurpose.Mood))

  /** Every region zone of the platform's database with its offset from UTC now, by name. */
  def timeZones: TimeZoneList =
    val now = clock.now()
    TimeZoneList(RegionZones.map(id => TimeZoneChoice(id, offsetOf(ZoneId.of(id), now))))

  /** What a change of the time zone would do to the schedules (MINI_APP MA-SET-3). Nothing is written. Schedules are
    * named only with the `medication` consent: without it the preview says nothing about them.
    */
  def preview(accountId: UUID, request: TimeZonePreviewRequest): Either[ApiFailure, TimeZonePreview] =
    for
      zone <- zoneOf(request.timeZone)
      lines <- uow.transactionAs(accountId): tx =>
        stored(tx, accountId).map: _ =>
          if !tx.consents.isGranted(accountId, ConsentPurpose.Medication) then List(ApiCopy.noSchedulesMove)
          else scheduleLines(tx, accountId)
    yield TimeZonePreview(zone.getId, ApiCopy.timeThere(ClockTime.format(clock.now().atZone(zone))), lines)

  def consents(accountId: UUID): Either[ApiFailure, ConsentList] =
    uow.transactionAs(accountId): tx =>
      stored(tx, accountId).map: _ =>
        val granted = tx.consents.granted(accountId).map(consent => consent.purpose -> consent).toMap
        val items = ConsentPurpose.values.toList.map: purpose =>
          granted.get(purpose) match
            case Some(consent) =>
              ConsentView(
                purpose.id,
                titleOf(purpose),
                granted = true,
                ApiCopy.consentOnSince(Since.format(consent.grantedAt.atZone(ZoneId.of("UTC")))),
                Some(consent.policyVersion)
              )
            case None => ConsentView(purpose.id, titleOf(purpose), granted = false, ApiCopy.consentOff(purpose))
        ConsentList(items, List(ApiCopy.withdrawInChat, ApiCopy.chatIsNotEncrypted))

  private def scheduleLines(tx: Tx, accountId: UUID): List[String] =
    val following = tx.schedules.listFollowingForTzChange(accountId).count(_.status != ScheduleStatus.Archived)
    val fixed = for
      medication <- tx.medications.listAllForAccount(accountId)
      schedule <- tx.schedules.listForMedication(medication.id)
      if schedule.status == ScheduleStatus.Active && !schedule.tzFollowsUser
    yield ApiCopy.scheduleStays(medication.name, schedule.tz)
    val follow = Option.when(following > 0)(ApiCopy.schedulesFollow(following))
    val lines = follow.toList ++ fixed
    if lines.isEmpty then List(ApiCopy.noSchedulesMove) else lines

  private def stored(tx: Tx, accountId: UUID): Either[ApiFailure, Stored] =
    for
      zone <- tx.accounts.timezoneOf(accountId).toRight(ApiFailure.notFound())
      settings <- tx.accounts.settingsOf(accountId).toRight(ApiFailure.notFound())
    yield Stored(
      zone,
      settings,
      tx.accounts.gamificationOf(accountId),
      tx.accounts.whatsNewOf(accountId).enabled,
      tx.consents.isGranted(accountId, ConsentPurpose.Mood)
    )

object AccountSettingsApi:

  /** The locales the product ships (MINI_APP section 5.7), each named in itself as the chat names it (ROADMAP G2.22).
    */
  val Languages: List[LanguageChoice] =
    Lang.values.toList.map(lang => LanguageChoice(lang.code, LanguageCopy.name(lang)))
  private val DefaultLanguage = "en"

  private val ClockTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
  private def Since = Formats.day

  /** The zones a person lives in: `Area/City` names, without the `Etc/` and `SystemV/` aliases. */
  val RegionZones: List[String] =
    ZoneId.getAvailableZoneIds.asScala.toList
      .filter(id => id.contains('/') && !id.startsWith("Etc/") && !id.startsWith("SystemV/"))
      .sorted

  /** The stored settings with the two switches kept in their own columns: "Counts in reports" and the notes. */
  private final case class Stored(
      zone: String,
      settings: AccountSettings,
      counts: Boolean,
      notes: Boolean,
      moodConsent: Boolean
  )

  private def settingsView(stored: Stored): SettingsView =
    val language = stored.settings.locale.filter(code => Languages.exists(_.code == code)).getOrElse(DefaultLanguage)
    val theme = choiceOf(stored.settings.imageTheme)
    val animated = stored.settings.animatedMood
    val version =
      ContentVersion.of(
        language,
        stored.zone,
        theme.wire,
        animated.toString,
        stored.counts.toString,
        stored.notes.toString,
        stored.settings.animatedRecaps.toString,
        stored.settings.region.fold("")(_.code)
      )
    SettingsView(
      language,
      Languages,
      stored.zone,
      theme,
      animated,
      stored.counts,
      stored.notes,
      stored.settings.animatedRecaps,
      version,
      animatedMoodOffered = stored.moodConsent,
      region = stored.settings.region.map(_.code),
      regions = Region.values.toList.map(r => RegionChoice(r.code, IdentityCopy.regionLabel(r)))
    )

  private def notificationView(stored: Stored): NotificationSettingsView =
    val quiet =
      Some(effectiveQuiet(stored.settings)).filter(_.isActive).map(h => QuietHoursView(h.start.value, h.end.value))
    NotificationSettingsView(
      discreet = stored.settings.isDiscreet,
      notes = List(ApiCopy.quietHoursNote, ApiCopy.discreetNote),
      version = ContentVersion.of(stored.settings.isDiscreet.toString, quiet.fold("off")(q => s"${q.start}-${q.end}")),
      quietHours = quiet
    )

  /** The zone kept as it is is accepted whatever it is (an account starts on `UTC`, which is not a region zone); a new
    * zone must be a region zone.
    */
  private def validated(input: SettingsInput, currentZone: String): Either[ApiFailure, ZoneId] =
    val language = Option.when(!Languages.exists(_.code == input.language))(FieldError("language", "unsupported"))
    val zone = if input.timeZone == currentZone then Right(ZoneId.of(currentZone)) else zoneOf(input.timeZone)
    val errors = language.toList ++ zone.left.toOption.toList.flatMap(_.problem.errors)
    if errors.isEmpty then zone else Left(ApiFailure.invalid(errors))

  private def zoneOf(id: String): Either[ApiFailure, ZoneId] =
    Option
      .when(RegionZones.contains(id))(id)
      .flatMap(valid => Try(ZoneId.of(valid)).toOption)
      .toRight(ApiFailure.invalid("timeZone", "unknown"))

  /** Quiet hours turned off, stored as the chat's `/reminders quiet off` stores them: equal ends (supervisor decision,
    * 2026-11-28). An account that never set them has the default the prompts use (BOT_UX section 14.3).
    */
  private val QuietOff = QuietHours(HhMm.unsafe("00:00"), HhMm.unsafe("00:00"))

  private def effectiveQuiet(settings: AccountSettings): QuietHours =
    settings.quietHours.getOrElse(DayProfile.DefaultQuiet)

  /** Off is off whatever equal ends it is stored with. */
  private def sameQuiet(a: QuietHours, b: QuietHours): Boolean = a == b || (!a.isActive && !b.isActive)

  /** MINI_APP MA-SET-4: a range may cross midnight; equal ends are refused. */
  private def quietHoursOf(view: QuietHoursView): Either[ApiFailure, QuietHours] =
    val start = HhMm.parse(view.start).left.map(_ => FieldError("quietHours.start", "invalid"))
    val end = HhMm.parse(view.end).left.map(_ => FieldError("quietHours.end", "invalid"))
    (start, end) match
      case (Right(from), Right(to)) if from == to => Left(ApiFailure.invalid("quietHours", "quiet_hours_empty"))
      case (Right(from), Right(to))               => Right(QuietHours(from, to))
      case _                                      => Left(ApiFailure.invalid(List(start, end).flatMap(_.left.toOption)))

  private def offsetOf(zone: ZoneId, now: Instant): String =
    val offset = zone.getRules.getOffset(now).getId
    if offset == "Z" then "+00:00" else offset

  private def themeOf(choice: ImageThemeChoice): ImageTheme = choice match
    case ImageThemeChoice.Auto  => ImageTheme.Auto
    case ImageThemeChoice.Light => ImageTheme.Light
    case ImageThemeChoice.Dark  => ImageTheme.Dark

  private def choiceOf(theme: ImageTheme): ImageThemeChoice = theme match
    case ImageTheme.Auto  => ImageThemeChoice.Auto
    case ImageTheme.Light => ImageThemeChoice.Light
    case ImageTheme.Dark  => ImageThemeChoice.Dark

  def titleOf(purpose: ConsentPurpose): String = purpose match
    case ConsentPurpose.Medication          => tr("Medication", "Ліки")
    case ConsentPurpose.Hydration           => tr("Water", "Вода")
    case ConsentPurpose.Mood                => tr("Mood", "Настрій")
    case ConsentPurpose.Sleep               => tr("Sleep", "Сон")
    case ConsentPurpose.CrossDomainPatterns => tr("Comparisons between areas", "Порівняння між розділами")
    case ConsentPurpose.ImagesInChat        => tr("Report images in the chat", "Зображення звітів у чаті")
    case ConsentPurpose.Nutrition           => tr("Meals", "Їжа")
    case ConsentPurpose.Import              => tr("Imports from files", "Імпорт із файлів")
end AccountSettingsApi
