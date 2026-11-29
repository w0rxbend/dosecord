package dosegram.core.domain.copy

import dosegram.core.domain.Region
import dosegram.core.domain.input.InputText

/** Identity and onboarding copy (ROADMAP M0.12d, M1.4a catalogue). Account creation opens with the notice and the
  * consent of `ConsentCopy` and then asks for the timezone; the handle is generated and the display name stays neutral
  * (both editable later), so there is no copy asking for them. Link and Restore have no copy here on purpose: they are
  * hidden until M4.1/M5.3 and are never shown as "available later".
  */
object IdentityCopy:

  def timezonePrompt = tr("Pick your timezone:", "Виберіть свій часовий пояс:")

  /** Above the live echo of a zone suggested by the chat's language (supervisor decision, 2026-11-28). */
  def timezoneSuggested = tr("Suggested from your language.", "Запропоновано за вашою мовою.")

  /** The "Other" picker entry leads to free-text entry of an IANA zone. */
  def timezoneOther = tr("Other — type your timezone", "Інший — ввести вручну")
  def timezoneCustomPrompt =
    tr(
      "Type your city, like Kyiv or New York, a zone like Europe/Kyiv, or an offset like UTC+2.",
      "Введіть місто латиницею, як-от Kyiv чи New York, пояс на кшталт Europe/Kyiv або зсув, як-от UTC+2."
    )

  /** What to do when no zone was found (acceptance: invalid zone re-shows the picker). */
  def invalidZone =
    tr(
      "Pick one from the list, or tap Other and type a city like Kyiv, a zone like Europe/Kyiv, or an offset like UTC+2.",
      "Виберіть пояс зі списку або натисніть «Інший» і введіть місто латиницею, як-от Kyiv, пояс на кшталт Europe/Kyiv чи зсув, як-от UTC+2."
    )

  /** The note above the re-shown picker, naming what was typed (BOT_UX section 15.6). */
  def zoneNotFound(typed: String): String =
    tr(
      s"I could not find a time zone for \"${InputText.quoted(typed)}\". $invalidZone",
      s"Не вдалося знайти часовий пояс для «${InputText.quoted(typed)}». $invalidZone"
    )

  /** The confirm step only accepts Yes/Change. */
  def confirmHint = tr(
    "Tap Yes to confirm, or Change to pick another timezone.",
    "Натисніть «Так», щоб підтвердити, або «Змінити», щоб вибрати інший пояс."
  )

  /** A second create from an already-linked identity is refused with this error and writes nothing. */
  def alreadyLinked = tr(
    "This account is already set up — no need to create it again.",
    "Акаунт уже налаштовано — створювати його вдруге не потрібно."
  )

  /** Closing line of the Create flow. */
  def accountCreated = tr(
    "You're all set — your account is ready. Try /menu or /help.",
    "Готово — ваш акаунт створено. Спробуйте /menu або /help."
  )

  /** Closing line of an onboarding that chose medication, above "Add medication" and "Today" (BOT_UX step R). */
  def accountReadyMedication = tr(
    "You're all set — your account is ready. Add your first medication now?",
    "Готово — ваш акаунт створено. Додати перші ліки зараз?"
  )

  // ---------- the steps before the notice and after the consent (ROADMAP G2.8; BOT_UX section 5.3) ----------

  /** `onb.welcome`: the service and the best-effort statement, first in onboarding (PRODUCT_SPEC R-IDC-4). */
  def welcome: String = tr(
    "Welcome to Dosegram: a private record of your own medications, water, mood, sleep and meals, kept in this chat. " +
      "Reminders are best effort, and Dosegram gives no medical advice.",
    "Вітаємо в Dosegram — це приватний запис ваших ліків, води, настрою, сну й їжі в цьому чаті. " +
      "Нагадування надсилаються без гарантії, і Dosegram не дає медичних порад."
  )

  /** `onb.age` (BOT_UX step A): no date of birth is asked. */
  def ageQuestion: String =
    tr("Dosegram is for adults. Are you 18 or older?", "Dosegram — для дорослих. Вам є 18 років?")

  def Adult: String = tr("I am 18 or older", "Мені є 18 років")
  def Minor: String = tr("I am under 18", "Мені менше 18")

  /** The statement the attestation records the hash of: the question and the answer, as the card showed them. */
  def ageStatement: String = s"$ageQuestion $Adult"

  def ageHint: String = tr("Tap one of the two buttons.", "Натисніть одну з двох кнопок.")

  /** `onb.under18` (BUX-ONB-04): the flow ends and the set-up session is deleted at once. */
  def under18: String = tr(
    "Dosegram is for adults only, so set-up ends here. Nothing was stored.",
    "Dosegram лише для дорослих, тож налаштування завершено. Нічого не збережено."
  )

  /** `onb.region` (BOT_UX step G): the region of residence from a short list. */
  def regionQuestion: String = tr("Where do you live?", "Де ви живете?")

  def regionLabel(region: Region): String = region match
    case Region.Eu    => tr("EU or EEA", "ЄС або ЄЕЗ")
    case Region.Ua    => tr("Ukraine", "Україна")
    case Region.Other => tr("Other", "Інша країна")

  def regionHint: String = tr("Choose where you live.", "Виберіть, де ви живете.")

  /** `onb.region.closed` (PRODUCT_SPEC R-IDC-4, AC-IDC-15): a region that is not enabled ends the flow. */
  def regionClosed: String = tr(
    "Dosegram is not available in your region yet, so set-up ends here. Nothing was stored.",
    "Dosegram поки що недоступний у вашому регіоні, тож налаштування завершено. Нічого не збережено."
  )

  /** `onb.discreet` (BOT_UX step D, BUX-DISC-01): a forced choice between two equal buttons. */
  def discreetQuestion: String = tr(
    "Should reminders and images show your medication names? With names hidden, a reminder reads " +
      "\"Time for your 09:00 dose.\" You can change this later in /settings.",
    "Показувати назви ліків у нагадуваннях і зображеннях? Якщо назви приховано, нагадування виглядає так: " +
      "«Нагадування про дозу на 09:00.» Це можна змінити пізніше в /settings."
  )

  def ShowNames: String = tr("Show names", "Показувати назви")
  def HideNames: String = tr("Hide names", "Приховати назви")

  def discreetHint: String =
    tr("Tap Show names or Hide names.", "Натисніть «Показувати назви» або «Приховати назви».")

  /** The buttons of the onboarding steps, for the label-length check (BOT_UX BUX-KB-01). */
  def onboardingButtons: List[String] =
    List(Adult, Minor, ShowNames, HideNames) ++ Region.values.toList.map(regionLabel)

  /** Unlinked principals reach only identity flows and help (DESIGN.md section 6). */
  def createFirst = tr("Create your account first with /start.", "Спершу створіть акаунт командою /start.")

  def entries: List[CopyEntry] = List(
    CopyEntry("identity.timezone.prompt", timezonePrompt),
    CopyEntry("identity.timezone.suggested", timezoneSuggested),
    CopyEntry("identity.timezone.other", timezoneOther),
    CopyEntry("identity.timezone.custom_prompt", timezoneCustomPrompt),
    CopyEntry("identity.timezone.invalid", invalidZone),
    CopyEntry("identity.timezone.not_found", zoneNotFound("Atlantis")),
    CopyEntry("identity.timezone.confirm_hint", confirmHint),
    CopyEntry("identity.already_linked", alreadyLinked),
    CopyEntry("identity.account_ready_medication", accountReadyMedication),
    CopyEntry("identity.account_created", accountCreated),
    CopyEntry("identity.create_first", createFirst),
    CopyEntry("onb.welcome", welcome),
    CopyEntry("onb.age", ageQuestion),
    CopyEntry("onb.age.adult", Adult),
    CopyEntry("onb.age.minor", Minor),
    CopyEntry("onb.age.hint", ageHint),
    CopyEntry("onb.under18", under18),
    CopyEntry("onb.region", regionQuestion),
    CopyEntry("onb.region.hint", regionHint),
    CopyEntry("onb.region.closed", regionClosed),
    CopyEntry("onb.discreet", discreetQuestion),
    CopyEntry("onb.discreet.show", ShowNames),
    CopyEntry("onb.discreet.hide", HideNames),
    CopyEntry("onb.discreet.hint", discreetHint)
  ) ++ Region.values.toList.map(region => CopyEntry(s"onb.region.${region.code}", regionLabel(region)))
end IdentityCopy
