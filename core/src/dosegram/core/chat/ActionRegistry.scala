package dosegram.core.chat

final case class ActionEntry(id: Int, name: String, requiresSession: Boolean)

// Static action registry of DESIGN.md section 4.4 / ADR-006: requiresSession marks wizard-bound steps.
object ActionRegistry:
  val entries: List[ActionEntry] = List(
    ActionEntry(1, "dose.taken", requiresSession = false),
    ActionEntry(2, "dose.snooze", requiresSession = false),
    ActionEntry(3, "dose.skip", requiresSession = false),
    ActionEntry(4, "dose.undo", requiresSession = false),
    ActionEntry(5, "dose.note", requiresSession = false),
    // dose.correct is a two-choice button row (M1.10, M2.2); its value carries the choice
    // (0 = open the prompt, 1 = Now, 2 = At scheduled time, 3 = Cancel).
    ActionEntry(6, "dose.correct", requiresSession = false),
    ActionEntry(7, "dose.keep_missed", requiresSession = false),
    // M1.10: direct mode on the medication id (medication ids never expire, like occurrence ids); the value stays 0.
    ActionEntry(8, "dose.log", requiresSession = false),
    ActionEntry(20, "menu.open", requiresSession = false),
    // M1.9: menu entries that open a flow whose first step is a Form (Add medication).
    ActionEntry(21, "menu.open_form", requiresSession = false),
    ActionEntry(30, "wizard.step", requiresSession = true),
    ActionEntry(31, "wizard.text_step", requiresSession = true),
    ActionEntry(32, "wizard.confirm", requiresSession = true),
    ActionEntry(40, "link.confirm", requiresSession = false),
    // Consent, water, mood and statistics (BOT_UX sections 5.5, 11.2, 11.4, 12.5): direct mode on the account id, or
    // on the entry for an Undo and the energy step; the value carries the stage, the amount, the step or the period.
    ActionEntry(50, "consent.step", requiresSession = false),
    ActionEntry(51, "consent.withdraw", requiresSession = false),
    ActionEntry(60, "water.add", requiresSession = false),
    ActionEntry(61, "water.undo", requiresSession = false),
    ActionEntry(62, "water.goal", requiresSession = false),
    ActionEntry(63, "water.goal_ask", requiresSession = false),
    ActionEntry(64, "water.image", requiresSession = false),
    ActionEntry(70, "mood.checkin", requiresSession = false),
    ActionEntry(71, "mood.energy", requiresSession = false),
    ActionEntry(72, "mood.undo", requiresSession = false),
    ActionEntry(80, "stats.show", requiresSession = false),
    ActionEntry(81, "stats.image", requiresSession = false),
    ActionEntry(90, "sleep.start", requiresSession = false),
    ActionEntry(91, "sleep.up", requiresSession = false),
    ActionEntry(92, "sleep.rate", requiresSession = false),
    ActionEntry(93, "sleep.undo", requiresSession = false),
    ActionEntry(94, "sleep.start_undo", requiresSession = false),
    ActionEntry(95, "sleep.image", requiresSession = false),
    // Prompts and the /reminders hub (ADR-023): direct mode on the prompt occurrence for the buttons of a prompt, on
    // the account for the hub; the value carries the amount, the minutes, the kind, the preset or the hours.
    ActionEntry(100, "prompt.water_add", requiresSession = false),
    ActionEntry(101, "prompt.snooze", requiresSession = false),
    ActionEntry(102, "prompt.pause_today", requiresSession = false),
    ActionEntry(103, "prompt.sleep", requiresSession = false),
    ActionEntry(110, "reminders.hub", requiresSession = false),
    ActionEntry(111, "reminders.kind", requiresSession = false),
    ActionEntry(112, "reminders.preview", requiresSession = false),
    ActionEntry(113, "reminders.apply", requiresSession = false),
    ActionEntry(114, "reminders.off", requiresSession = false),
    ActionEntry(115, "reminders.pause_all", requiresSession = false),
    ActionEntry(116, "reminders.day", requiresSession = false),
    // Meals (BOT_UX section 11.3): direct mode on the account for a meal-type tap, whose value is the meal type, and on
    // the entry for an Undo.
    ActionEntry(170, "food.log", requiresSession = false),
    ActionEntry(171, "food.undo", requiresSession = false),
    ActionEntry(172, "food.image", requiresSession = false),
    // A meal nudge (G8.4): direct mode on the prompt occurrence, the value is the meal type.
    ActionEntry(173, "prompt.meal", requiresSession = false),
    // Analytics (190 to 209): the month in `/stats`, `/insights`, and "Stop these" on a scheduled report.
    ActionEntry(190, "stats.month", requiresSession = false),
    ActionEntry(191, "stats.month_image", requiresSession = false),
    ActionEntry(192, "insights.show", requiresSession = false),
    ActionEntry(193, "insights.image", requiresSession = false),
    ActionEntry(194, "insights.compare", requiresSession = false),
    ActionEntry(195, "reminders.report_stop", requiresSession = false),
    // The export (BOT_UX section 20.2, ROADMAP G3.10, G10.4): direct mode on the account for /export and its period
    // choice, on the export for its confirmation and its delivery into the chat; the value carries the kind and period
    // of a request, or the minute of the first tap of the warning.
    ActionEntry(210, "export.start", requiresSession = false),
    ActionEntry(211, "export.confirm", requiresSession = false),
    ActionEntry(212, "export.cancel", requiresSession = false),
    ActionEntry(213, "export.summary", requiresSession = false),
    ActionEntry(214, "export.send_ask", requiresSession = false),
    ActionEntry(215, "export.send_agree", requiresSession = false),
    ActionEntry(216, "export.send", requiresSession = false),
    // Medication depth (250 to 269; ROADMAP G9.10, G9.12): direct mode on the medication. `refill.add` carries the
    // quantity in thousandths of a unit, `med.pause_for` the days (0 opens the choice).
    ActionEntry(250, "refill.add", requiresSession = false),
    ActionEntry(251, "refill.card", requiresSession = false),
    ActionEntry(252, "refill.stop", requiresSession = false),
    ActionEntry(253, "med.pause_for", requiresSession = false),
    ActionEntry(254, "take.limit_confirm", requiresSession = false),
    ActionEntry(255, "take.limit_cancel", requiresSession = false),
    // ROADMAP G2.22, the language choice (ids 270 to 289): open the picker; set the language, value = its index.
    ActionEntry(270, "language.open", requiresSession = false),
    ActionEntry(271, "language.set", requiresSession = false),
    // Deletion (300 to 319; BOT_UX section 20.3, ROADMAP G2.17, G5.7): direct mode on the account. The value of a
    // confirmation carries the minute it was shown, whether the app asked for it, and the domain (see PrivacyActions).
    ActionEntry(300, "privacy.delete_menu", requiresSession = false),
    ActionEntry(301, "privacy.delete_domain_ask", requiresSession = false),
    ActionEntry(302, "privacy.delete_domain", requiresSession = false),
    ActionEntry(303, "privacy.keep", requiresSession = false),
    ActionEntry(304, "privacy.delete_account_ask", requiresSession = false),
    ActionEntry(305, "privacy.delete_account_confirm", requiresSession = false),
    ActionEntry(306, "privacy.delete_account", requiresSession = false),
    // Imports (340 to 359; ROADMAP G10.5): direct mode on the account; the value is the template's ordinal.
    ActionEntry(340, "import.template", requiresSession = false),
    // Sleep, food and report depth (360 to 389; ROADMAP G7.2, G9.2). Direct mode: "Nap" on the account; a bedtime chip
    // on the "I'm up" tap, its value the minute of the day; "Adjust times" on the episode, its value the two shifts in
    // steps of 15 minutes (see SleepCards.shifts); the report offer and Resume on the account, the value the kind.
    ActionEntry(360, "sleep.nap", requiresSession = false),
    ActionEntry(361, "sleep.bedtime", requiresSession = false),
    ActionEntry(362, "sleep.adjust", requiresSession = false),
    ActionEntry(363, "sleep.adjust_save", requiresSession = false),
    ActionEntry(364, "sleep.adjust_cancel", requiresSession = false),
    ActionEntry(365, "reminders.report_resume", requiresSession = false),
    ActionEntry(366, "reminders.report_offer_yes", requiresSession = false),
    ActionEntry(367, "reminders.report_offer_no", requiresSession = false),
    // The gamification switch on the /reminders hub (PRODUCT_SPEC R-GAM-5): value 1 turns the counts on, 0 off.
    ActionEntry(368, "reminders.counts", requiresSession = false),
    // The shareable card from /stats (VISUALS IMG-17): the picker on the account; a fact on the account, its value the
    // fact's code plus 16 once discreet mode was confirmed (see ShareChat).
    ActionEntry(369, "stats.share", requiresSession = false),
    ActionEntry(370, "stats.share_send", requiresSession = false),
    // Analytics depth (411 to 440; ROADMAP G9.4, G9.5): the trends of /stats, direct mode on the account, the value the
    // period's days (30 or 90). Its image is `stats.image` with the same value.
    ActionEntry(411, "stats.trends", requiresSession = false),
    // Meals changed in chat (412 to 421; review of 2026-11-27, BOT_UX section 11.3). Direct mode: the recent meals on
    // the account, value 1 back to the /food card; pick, edit, delete and restore on the meal, the edit's value 0 for the question and the meal type's
    // ordinal plus one for the answer.
    ActionEntry(412, "food.recent", requiresSession = false),
    ActionEntry(413, "food.pick", requiresSession = false),
    ActionEntry(414, "food.edit", requiresSession = false),
    ActionEntry(415, "food.delete", requiresSession = false),
    ActionEntry(416, "food.restore", requiresSession = false),
    // Analytics in chat (442 to 471; supervisor decision, 2026-11-27): /stats meds, direct mode on the account, the
    // value the period's days (7 or 14); its strip image (VISUALS IMG-07) with the same value.
    ActionEntry(442, "stats.meds", requiresSession = false),
    ActionEntry(443, "stats.meds_image", requiresSession = false),
    // Image round 5 (474 to 493; supervisor decision, 2026-11-28): the blob gallery of /mood history (VISUALS IMG-26),
    // direct mode on the account, value 0.
    ActionEntry(474, "mood.history_image", requiresSession = false),
    // Analytics round 6 (505 to 524; supervisor decision, 2026-11-28): /stats year, direct mode on the account, the
    // value the year; its one-year card (VISUALS IMG-30) with the same value. "What's new" after a release: value 0
    // stops these messages, value 1 turns them back on.
    ActionEntry(505, "stats.year", requiresSession = false),
    ActionEntry(506, "stats.year_image", requiresSession = false),
    ActionEntry(507, "whatsnew.switch", requiresSession = false),
    // The settings hub of /settings (518 to 547; supervisor decision, 2026-11-28; BOT_UX section 17): direct mode on
    // the account. A switch carries the state it sets (0 off, 1 on; the language's or the theme's ordinal), so a repeated
    // tap changes nothing. `settings.anchor_set` carries the anchor's ordinal times 10000 plus the minute of the day,
    // `settings.work_set` and `settings.quiet_set` the index of their choice.
    ActionEntry(518, "settings.open", requiresSession = false),
    ActionEntry(519, "settings.language", requiresSession = false),
    ActionEntry(520, "settings.theme", requiresSession = false),
    ActionEntry(521, "settings.discreet", requiresSession = false),
    ActionEntry(522, "settings.animated", requiresSession = false),
    ActionEntry(523, "settings.counts", requiresSession = false),
    ActionEntry(524, "settings.whatsnew", requiresSession = false),
    ActionEntry(525, "settings.day", requiresSession = false),
    ActionEntry(526, "settings.anchor_pick", requiresSession = false),
    ActionEntry(527, "settings.anchor_set", requiresSession = false),
    ActionEntry(528, "settings.work_pick", requiresSession = false),
    ActionEntry(529, "settings.work_set", requiresSession = false),
    ActionEntry(530, "settings.quiet_pick", requiresSession = false),
    ActionEntry(531, "settings.quiet_set", requiresSession = false),
    ActionEntry(532, "settings.timezone", requiresSession = false),
    ActionEntry(533, "settings.privacy", requiresSession = false),
    // The morning summary's time on the /settings card (images track, 564 to 583; supervisor decision, 2026-11-28):
    // `settings.summary_set` carries the minute of the day, or 1440 to turn the summary off.
    ActionEntry(564, "settings.summary_pick", requiresSession = false),
    ActionEntry(565, "settings.summary_set", requiresSession = false),
    // Two periods compared (compare track, 576 to 595; supervisor decision, 2026-11-28): /stats compare, direct mode on
    // the account, the value the selection's code (1 this week, 2 this month, from 1024 two months); its card (VISUALS
    // IMG-27) with the same value; the month picker, value 0 for the first month, else the first month's index.
    ActionEntry(576, "stats.compare", requiresSession = false),
    ActionEntry(577, "stats.compare_image", requiresSession = false),
    ActionEntry(578, "stats.compare_pick", requiresSession = false),
    // The rhythm of the day (rhythm track, 589 to 608; supervisor decision, 2026-11-28): /stats rhythm from the 30-day
    // card, direct mode on the account, value 0; its card (VISUALS IMG-28), value 0.
    ActionEntry(589, "stats.rhythm", requiresSession = false),
    ActionEntry(590, "stats.rhythm_image", requiresSession = false),
    // The record summary, version 2 (pdf track, 601 to 620; supervisor decision, 2026-11-28): direct mode on the
    // account. The month picker, value 0; the names question of a period, and the request of a period with or without
    // the names. A period's value is its days (30, 90, 365) or a month as yyyymm; the names add 2^32 (ExportActions).
    ActionEntry(601, "export.summary_month", requiresSession = false),
    ActionEntry(602, "export.summary_names", requiresSession = false),
    ActionEntry(603, "export.summary_make", requiresSession = false),
    // The month in motion (motion track, 614 to 633; supervisor decision, 2026-11-28): the "Animated recaps" switch of
    // the /settings card, direct mode on the account, value 1 on and 0 off.
    ActionEntry(614, "settings.recaps", requiresSession = false),
    // The last 30 nights (sleep track, 625 to 644; supervisor decision, 2026-11-28): /sleep history from the /sleep card
    // and the 30-day /stats, direct mode on the account, value 0; its card (VISUALS IMG-32), value 0.
    ActionEntry(625, "sleep.history", requiresSession = false),
    ActionEntry(626, "sleep.history_image", requiresSession = false),
    // The region of the /settings card (onboarding track, 645 to 664; ROADMAP G2.8): the picker, value 0, and the
    // choice, direct mode on the account, the value the region's ordinal.
    ActionEntry(645, "settings.region_pick", requiresSession = false),
    ActionEntry(646, "settings.region_set", requiresSession = false)
  )

  require(entries.forall(e => e.id >= 0 && e.id <= 0xffff), "action ids are UInt16")
  require(entries.map(_.id).distinct.size == entries.size, "duplicate action id")
  require(entries.map(_.name).distinct.size == entries.size, "duplicate action name")

  private val byIdIndex: Map[Int, ActionEntry] = entries.map(e => e.id -> e).toMap

  def byId(id: Int): Option[ActionEntry] = byIdIndex.get(id)
  def byName(name: String): Option[ActionEntry] = entries.find(_.name == name)
end ActionRegistry
