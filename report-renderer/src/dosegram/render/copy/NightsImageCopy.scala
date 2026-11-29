package dosegram.render.copy

/** The fixed words of the last 30 nights (VISUALS IMG-32, supervisor decision, 2026-11-28), one block per language. The
  * figures under the plot and the text equivalent are the caller's, in the words the chat prints; nothing here names a
  * reference duration or judges a night.
  */
trait NightsImageCopy:
  def title: String
  def napMark: String
  def usualMark: String
  def discreet: String

object EnglishNightsImageCopy extends NightsImageCopy:
  def title: String = "Last 30 nights"
  def napMark: String = "Nap that day"
  def usualMark: String = "Usual time, give or take"
  def discreet: String = "Your recent nights."

object UkrainianNightsImageCopy extends NightsImageCopy:
  def title: String = "30 ночей"
  def napMark: String = "Денний сон того дня"
  def usualMark: String = "Звичний час і розкид"
  def discreet: String = "Ваші останні ночі."
