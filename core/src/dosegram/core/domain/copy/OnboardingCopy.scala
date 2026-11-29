package dosegram.core.domain.copy

import dosegram.core.domain.Region

/** The onboarding steps around the consent (ROADMAP G2.8; BOT_UX section 5.3 steps A, G and D, BUX-ONB-04, BUX-ONB-05,
  * BUX-DISC-01): the adult attestation, the region and the discreet choice. No option is preselected or highlighted,
  * and nothing here is stored before the consent is confirmed.
  */
object OnboardingCopy:

  /** `onb.age`, the first card: who the service is for, and the question. No date of birth is ever asked. */
  def age: List[String] = List(
    tr(
      "Welcome to Dosegram, a private record of your medications, water, mood and sleep, kept in this chat.",
      "Вітаємо в Dosegram — особистому записі ваших ліків, води, настрою та сну в цьому чаті."
    ),
    tr("Dosegram is for adults. Are you 18 or older?", "Dosegram призначений для дорослих. Вам є 18 років?")
  )

  def adult: String = tr("I am 18 or older", "Мені є 18")
  def underAge: String = tr("I am under 18", "Мені ще немає 18")

  def underAgeStopped: String = tr(
    "Dosegram is for adults only, so set-up ends here. Nothing about you was stored.",
    "Dosegram лише для дорослих, тож налаштування тут завершується. Про вас нічого не збережено."
  )

  /** `onb.region`: the region of residence from a short list (PRODUCT_SPEC R-IDC-4). */
  def region: String = tr(
    "Where do you live? Dosegram is offered only where its rules have been checked.",
    "Де ви живете? Dosegram доступний лише там, де перевірено правила його роботи."
  )

  def regionLabel(region: Region): String = region match
    case Region.EuEea   => tr("EU or EEA", "ЄС або ЄЕЗ")
    case Region.Ukraine => tr("Ukraine", "Україна")

  def otherRegion: String = tr("Other", "Інше")

  def regionStopped: String = tr(
    "Dosegram is not available in your region yet, so set-up ends here. Nothing about you was stored.",
    "Dosegram поки недоступний у вашому регіоні, тож налаштування тут завершується. Про вас нічого не збережено."
  )

  /** `onb.discreet`: the forced choice of BUX-DISC-01, two equal buttons and no default. */
  def discreet: String = tr(
    "Should reminders show medication names? With names hidden, a reminder reads \"Time for your 09:00 item.\" " +
      "You can change this later in /settings.",
    "Показувати назви ліків у нагадуваннях? Якщо назви приховано, нагадування звучить так: «Час для вашої позиції " +
      "о 09:00». Це можна змінити пізніше в /settings."
  )

  def showNames: String = tr("Show names", "Показувати назви")
  def hideNames: String = tr("Hide names", "Приховувати назви")

  def chooseHint: String = tr("Choose one of the buttons.", "Виберіть одну з кнопок.")

  def entries: List[CopyEntry] = List(
    CopyEntry("onb.age", age.mkString(" ")),
    CopyEntry("onb.age.adult", adult),
    CopyEntry("onb.age.under", underAge),
    CopyEntry("onb.age.stopped", underAgeStopped),
    CopyEntry("onb.region", region),
    CopyEntry("onb.region.eu_eea", regionLabel(Region.EuEea)),
    CopyEntry("onb.region.ua", regionLabel(Region.Ukraine)),
    CopyEntry("onb.region.other", otherRegion),
    CopyEntry("onb.region.stopped", regionStopped),
    CopyEntry("onb.discreet", discreet),
    CopyEntry("onb.discreet.show", showNames),
    CopyEntry("onb.discreet.hide", hideNames),
    CopyEntry("onb.choose.hint", chooseHint)
  )
end OnboardingCopy
