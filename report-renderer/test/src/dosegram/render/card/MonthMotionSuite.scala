package dosegram.render.card

import dosegram.render.Samples
import dosegram.render.blob.BlobPalette
import dosegram.render.blob.MoodState
import dosegram.render.copy.UkrainianImageCopy
import dosegram.render.lint.LintRules
import dosegram.render.lint.SceneLint
import dosegram.render.scene.Node
import dosegram.render.scene.Scene
import dosegram.render.scene.TextKind
import dosegram.render.svg.SvgEmitter
import dosegram.render.svg.SvgProfile
import dosegram.render.text.TableTextMeasurer
import dosegram.render.tokens.Theme
import dosegram.render.tokens.Tokens

/** The month in motion (VISUALS IMG-31): the timeline and its caps, the blob's pace, the discreet form, and every frame
  * inside the lints and the SVG profile.
  */
class MonthMotionSuite extends munit.FunSuite:
  private val named = Samples.context(Theme.Dark, Privacy.Aggregate)
  private val discreet = Samples.context(Theme.Dark, Privacy.Discreet)
  private val months = Vector(Samples.motionTypical, Samples.motionMoodOnly, Samples.motionWaterSleep)

  private def texts(scene: Scene): Vector[Node.Text] = Node.flatten(scene.nodes).collect { case text: Node.Text => text }
  private def marks(scene: Scene, prefix: String): Vector[Node.Mark] =
    Node.flatten(scene.nodes).collect { case mark: Node.Mark if mark.meta.role.startsWith(prefix) => mark }
  // The values drawn, without the header's month, which names the period and records nothing.
  private def values(scene: Scene): Vector[String] =
    texts(scene).filter(_.kind == TextKind.Value).map(_.content).filterNot(Set("November 2026", "Листопад 2026"))
  private def blobRoles(scene: Scene): Vector[Node.Mark] =
    Node.flatten(scene.nodes).collect { case mark: Node.Mark if mark.meta.role == "blob" => mark }

  test("a month of every area lasts about 6 to 8 seconds at 15 frames a second, and no month lasts more than 8"):
    val typical = MonthMotionCard.render(Samples.motionTypical, named)
    assertEquals(typical.framesPerSecond, 15)
    assertEquals(typical.frames.size, 30 + 10 + 34 + 26)
    val seconds = typical.frames.size.toDouble / typical.framesPerSecond
    assert(seconds >= 6 && seconds <= 8, s"$seconds s")
    for data <- months; context <- Vector(named, discreet) do
      assert(MonthMotionCard.render(data, context).frames.size <= MonthMotionCard.MaxSeconds * MonthMotionCard.FramesPerSecond)

  test("the video frames are 720 px squares, a multiple of 16, inside SVG profile 1"):
    for data <- months; frame <- MonthMotionCard.render(data, named).frames do
      assertEquals((frame.size.width, frame.size.height), (720.0, 720.0))
      assertEquals(frame.size.width.toInt % 16, 0)
      assertEquals(SvgProfile.violations(SvgEmitter.emit(frame)), Vector.empty)

  test("every frame, as its 1080 px card, passes the scene lints in both themes and both privacy levels"):
    for
      theme <- Theme.values.toVector
      privacy <- Vector(Privacy.Aggregate, Privacy.Discreet)
      data <- months
      scene <- MonthMotionCard.scenes(data, Samples.context(theme, privacy))
    do
      assertEquals(scene.size, CardFrame.Square)
      val rules = LintRules(Tokens.of(theme).palette ++ BlobPalette.all, Set(scene.background), TableTextMeasurer)
      assertEquals(SceneLint.violations(scene, rules), Vector.empty, s"${data.month} $theme $privacy")

  test("the same month always yields the same frames (deterministic goldens)"):
    def svgs = MonthMotionCard.render(Samples.motionTypical, named).frames.map(SvgEmitter.emit)
    assertEquals(svgs, svgs)

  test("nothing flashes: one background in every frame, and the blob changes its state at most every 6 frames"):
    val states = MonthMotionCard.blobStates(Samples.motionTypical.mood.get.days, 40)
    val changes = states.indices.drop(1).filter(i => states(i) != states(i - 1))
    assert(changes.size > 3, "the blob moves through the month's states")
    changes.sliding(2).foreach(pair => assert(pair(1) - pair(0) >= MonthMotionCard.MinFramesPerState, pair.toString))
    // Within any second of video at most three changes: under the 3 flashes a second of WCAG 2.3.1.
    states.indices.sliding(MonthMotionCard.FramesPerSecond).foreach: window =>
      assert(changes.count(window.contains) <= 3, window.toString)
    for data <- months; context <- Vector(named, discreet) do
      assertEquals(MonthMotionCard.scenes(data, context).map(_.background).distinct.size, 1)

  test("the blob shows the latest check-in so far: nothing before the first, the last one by the end of the hold"):
    val days = Samples.motionMoodOnly.mood.get.days
    val states = MonthMotionCard.blobStates(days, days.size + MonthMotionCard.HoldDaysFrames)
    assertEquals(states.take(4), Vector.fill(4)(None))
    assertEquals(states.last, days.flatten.lastOption)
    states.zipWithIndex.foreach: (state, frame) =>
      val upToDay = days.take(math.min(frame, days.size - 1) + 1).flatten
      assert(state.forall(upToDay.contains), s"frame $frame shows a state not yet recorded")

  test("the strip marks the days one a frame, each check-in day as a dot and each other day as a ring"):
    val scenes = MonthMotionCard.scenes(Samples.motionTypical, named)
    val twelfth = scenes(11)
    assertEquals(marks(twelfth, "motion.day.checkin").size + marks(twelfth, "motion.day.none").size, 12)
    assertEquals(marks(twelfth, "motion.day.checkin").size, (1 to 12).count(_ % 4 != 0))
    assertEquals(marks(twelfth, "motion.day.ahead").size, 18)
    assert(texts(twelfth).exists(_.content == "Day 12 of 30"))

  test("the bars grow from nothing to their full height, then hold, and a day without a record is a ring"):
    val scenes = MonthMotionCard.scenes(Samples.motionTypical, named)
    val bars = scenes.drop(40).take(MonthMotionCard.GrowFrames + MonthMotionCard.HoldBarsFrames)
    val counts = bars.map(scene => marks(scene, "motion.Water.day").size)
    assert(counts.head < counts.last, counts.toString)
    assertEquals(counts.last, Samples.motionTypical.water.get.recordedDays)
    assertEquals(SvgEmitter.emit(bars.last), SvgEmitter.emit(bars(MonthMotionCard.GrowFrames - 1)))
    assertEquals(marks(bars.last, "motion.bar.none").size, 30 - 25 + 10)

  test("the close is the still card: the month's figures, written in the text equivalent"):
    val output = MonthMotionCard.render(Samples.motionTypical, named)
    val still = MonthMotionCard.still(Samples.motionTypical, named)
    assertEquals(SvgEmitter.emit(MonthMotionCard.scenes(Samples.motionTypical, named).last), SvgEmitter.emit(still.scene))
    assertEquals(still.text, output.text)
    assertEquals(
      values(still.scene),
      Vector("27 of 30 days with records", "23 check-in days", "1.72 l a day on average, 25 days", "7 h 05 min on average, 20 nights")
    )
    assertEquals(
      output.text.full,
      "November 2026, your month in motion. 27 of 30 days with records. Mood: 23 check-in days. " +
        "Water: 1.72 l a day on average, 25 days. Sleep: 7 h 05 min on average, 20 nights."
    )
    assertEquals(output.fileName, "dosegram-month-motion.mp4")
    assert(!output.hasSpoiler)

  test("discreet: one generic blob, no value, no bar, a generic caption and the spoiler"):
    val output = MonthMotionCard.render(Samples.motionTypical, discreet)
    val scenes = MonthMotionCard.scenes(Samples.motionTypical, discreet)
    assertEquals(scenes.size, 30 + 10 + 26)
    assert(scenes.forall(scene => values(scene).isEmpty))
    assert(scenes.forall(scene => marks(scene, "motion.Water").isEmpty && marks(scene, "motion.day.checkin").isEmpty))
    // Nothing logged reaches a discreet frame: a month of other records draws the same video.
    val other = Samples.motionTypical.copy(
      daysWithRecords = 30,
      mood = Some(MotionMood(Vector.fill(30)(Some(MoodState(1, 1))), 30)),
      sleep = None
    )
    assertEquals(MonthMotionCard.scenes(other, discreet).map(SvgEmitter.emit), scenes.map(SvgEmitter.emit))
    assert(scenes.forall(scene => blobRoles(scene).size == 1), "the generic blob is in every frame")
    assertEquals(output.text.caption, "Your month in motion.")
    assert(output.hasSpoiler)
    assertEquals(MonthMotionCard.GenericState, MoodState(4, 3))

  test("a month without mood starts with the bars; one without water and sleep has no bars"):
    assertEquals(MonthMotionCard.frameCount(Samples.motionWaterSleep, named), 34 + 26)
    assertEquals(MonthMotionCard.frameCount(Samples.motionMoodOnly, named), 28 + 10 + 26)

  test("medication and food are never drawn, and the Ukrainian frames speak Ukrainian"):
    val ukrainian = Samples.context(Theme.Dark, Privacy.Aggregate, UkrainianImageCopy)
    for scene <- MonthMotionCard.scenes(Samples.motionTypical, named) do
      assert(marks(scene, "motion.Medication").isEmpty && marks(scene, "motion.Food").isEmpty)
    val first = MonthMotionCard.scenes(Samples.motionTypical, ukrainian).head
    assert(texts(first).exists(_.content == "Ваш місяць у русі"), texts(first).map(_.content).toString)
    assert(texts(first).exists(_.content == "День 1 з 30"))
    assert(MonthMotionCard.render(Samples.motionTypical, ukrainian).text.full.startsWith("Листопад 2026, ваш місяць у русі."))
end MonthMotionSuite
