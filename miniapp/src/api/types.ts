// What the screens work with. The wire types are generated from the backend's OpenAPI document
// (./schema.d.ts) and mapped to these in ./wire.ts.
// Conventions of MINI_APP 15.1: local dates YYYY-MM-DD, local times HH:MM, quantities as decimal
// strings, and every sentence about a schedule or a chart written by the server.

export type LocalDate = string;
export type LocalTime = string;
export type Decimal = string;

export type DoseState =
  | 'pending'
  | 'due'
  | 'snoozed'
  | 'taken'
  | 'taken_late'
  | 'skipped'
  | 'missed'
  | 'unknown';

export interface Occurrence {
  readonly id: string;
  readonly medicationName: string;
  readonly doseText: string;
  readonly scheduledTime: LocalTime;
  readonly state: DoseState;
  /** When the dose was recorded as taken. */
  readonly resolvedTime?: LocalTime;
  readonly snoozedUntil?: LocalTime;
  readonly dueForMinutes?: number;
  readonly snoozeChoicesMinutes: readonly number[];
}

export interface DayLineMark {
  readonly minute: number;
  readonly kind: 'dose' | 'water' | 'mood';
  readonly state?: DoseState;
}

export interface TodayView {
  readonly date: LocalDate;
  readonly dateLabel: string;
  readonly isToday: boolean;
  /** Future days list planned occurrences without actions (MA-TODAY-9). */
  readonly readOnly: boolean;
  /** Set when this backend records doses in the chat only; the day is shown, not answered. */
  readonly answerInChat?: boolean;
  readonly previousDate: LocalDate;
  readonly nextDate: LocalDate;
  readonly nowMinute?: number;
  readonly occurrences: readonly Occurrence[];
  readonly dayLine: readonly DayLineMark[];
}

export type OccurrenceAction =
  | { readonly kind: 'taken' | 'skipped' | 'undo' }
  | { readonly kind: 'snoozed'; readonly minutes: number }
  /** A resolved dose recorded as taken at the instant the person gave; never a time the app made up (R-INT-7). */
  | { readonly kind: 'corrected'; readonly effectiveAt: string };

export interface OccurrenceActionResult {
  readonly occurrence: Occurrence;
  /** Set when the occurrence was resolved elsewhere first (MA-TODAY-3); not an error. */
  readonly alreadyResolvedIn?: 'chat' | 'app';
  /** Set when the server's rules refused the answer (an undo past its window); nothing was recorded. */
  readonly refusal?: string;
}

export type MedicationStatus = 'active' | 'paused' | 'archived';

export interface MedicationSummary {
  readonly id: string;
  readonly name: string;
  readonly status: MedicationStatus;
  readonly detailText: string;
  /** One line from the server; the client composes no schedule sentence (MA-REG-2). */
  readonly scheduleSummary: string;
  readonly nextText?: string;
  readonly lowStockText?: string;
  readonly hasDueOccurrence: boolean;
  readonly colourTag: string;
  readonly shapeTag: string;
}

export interface MedicationDraft {
  readonly name: string;
  readonly form: string;
  readonly strengthValue: Decimal | null;
  readonly strengthUnit: string | null;
  readonly doseAmount: Decimal;
  readonly doseUnit: string;
  readonly colourTag: string;
  readonly shapeTag: string;
  readonly notes: string;
  readonly showNameInReminders: boolean;
}

export interface Medication extends MedicationDraft {
  readonly id: string;
  readonly status: MedicationStatus;
  readonly version: number;
  /** The dose unit's name in the account language, for display; `doseUnit` stays the stored code. */
  readonly doseUnitLabel: string;
}

export interface Choice {
  readonly value: string;
  readonly label: string;
}

export interface MedicationOptions {
  readonly forms: readonly Choice[];
  readonly strengthUnits: readonly Choice[];
  readonly doseUnits: readonly Choice[];
  readonly colourTags: readonly Choice[];
  readonly shapeTags: readonly Choice[];
  readonly limits: { readonly nameMax: number; readonly notesMax: number };
  /** Whether a medication can hide its name in reminders; without it the switch is not shown. */
  readonly reminderNameToggle: boolean;
}

export type SchedulePattern =
  | 'fixed_times'
  | 'weekly'
  | 'day_groups'
  | 'every_n_days'
  | 'every_n_weeks'
  | 'cycle'
  | 'interval_fixed_start'
  | 'as_needed';

/** One group of days with its own times: weekdays at 08:00, the weekend at 10:00 (ROADMAP G9.8). */
export interface DayGroup {
  /** ISO weekdays, 1 is Monday. */
  readonly weekdays: readonly number[];
  readonly rows: readonly TimeRow[];
}

export interface TimeRow {
  readonly time: LocalTime;
  readonly dose: Decimal;
}

export interface ScheduleDraft {
  readonly pattern: SchedulePattern;
  readonly rows: readonly TimeRow[];
  /** ISO weekdays, 1 is Monday. Used by the weekly pattern. */
  readonly weekdays: readonly number[];
  readonly startDate: LocalDate;
  readonly endDate: LocalDate | null;
  /** every_n_days: the period in days (ROADMAP G9.8). */
  readonly everyDays?: number;
  /** cycle: the days with reminders, then the days without. */
  readonly onDays?: number;
  readonly offDays?: number;
  /** every_n_weeks: the period in weeks; `weekdays` are its days. */
  readonly everyWeeks?: number;
  /** every_n_days, every_n_weeks and cycle count from this date; absent means the start date. */
  readonly anchorDate?: LocalDate;
  /** interval_fixed_start: the first dose of each day, the interval and `maxPerDay`; `weekdays` empty is every day. */
  readonly startTime?: LocalTime;
  readonly intervalMinutes?: number;
  /** day_groups: the groups, each a weekday in one group at most. */
  readonly groups?: readonly DayGroup[];
  /** as_needed: the limits the user entered, stated back as facts in the chat; absent means none.
   * interval_fixed_start: the most doses of a day. */
  readonly maxPerDay?: number;
  readonly minGapMinutes?: number;
}

export interface ScheduleOptions {
  readonly patterns: readonly { readonly value: SchedulePattern; readonly label: string }[];
  readonly weekdays: readonly { readonly value: number; readonly label: string }[];
  readonly maxRows: number;
  readonly today: LocalDate;
  /** Whether each time carries its own dose; without it the dose is the medication's. */
  readonly perTimeDose: boolean;
}

export interface PreviewOccurrence {
  readonly time: LocalTime;
  readonly doseText: string;
  /** The server's sentence for a clock change or quiet hours; never computed here. */
  readonly note?: string;
}

export interface PreviewDay {
  readonly date: LocalDate;
  readonly label: string;
  readonly occurrences: readonly PreviewOccurrence[];
}

export interface SchedulePreview {
  readonly summary: string;
  readonly zoneLabel: string;
  readonly days: readonly PreviewDay[];
  readonly moreCount: number;
}

export type ScheduleStatus = 'active' | 'paused' | 'ended';

export interface Schedule extends ScheduleDraft {
  readonly id: string;
  readonly medicationId: string;
  readonly status: ScheduleStatus;
  readonly revision: number;
  /** The server's sentence for the rule, as the registry row shows it (MA-REG-2). */
  readonly summary: string;
}

// Charts are scenes laid out by the server and painted by one client painter (MINI_APP 5.6).
// Colours are token names, never literal values. `mark` ties a node to the chart's mark of the
// same index, whose exact value is in `Chart.marks` (MA-INS-6).
export type SceneColour =
  | 'domain-medication'
  | 'domain-hydration'
  | 'domain-mood'
  | 'domain-sleep'
  | 'domain-nutrition'
  | 'recorded'
  | 'text'
  | 'text-muted'
  | 'separator';

export type SceneNode =
  | {
      readonly kind: 'rect';
      readonly x: number;
      readonly y: number;
      readonly width: number;
      readonly height: number;
      readonly radius?: number;
      readonly fill: SceneColour;
      readonly opacity?: number;
      readonly outlined?: boolean;
      readonly dashed?: boolean;
      readonly mark?: number;
    }
  | {
      readonly kind: 'line';
      readonly x1: number;
      readonly y1: number;
      readonly x2: number;
      readonly y2: number;
      readonly stroke: SceneColour;
      readonly dashed?: boolean;
    }
  | {
      readonly kind: 'circle';
      readonly x: number;
      readonly y: number;
      readonly r: number;
      readonly fill: SceneColour;
      readonly mark?: number;
    }
  | {
      /** An invisible area over one mark: what a tap selects. */
      readonly kind: 'hit';
      readonly x: number;
      readonly y: number;
      readonly width: number;
      readonly height: number;
      readonly mark: number;
    }
  | {
      readonly kind: 'text';
      readonly x: number;
      readonly y: number;
      readonly text: string;
      readonly fill: SceneColour;
      readonly anchor?: 'start' | 'middle' | 'end';
    };

export interface Scene {
  readonly width: number;
  readonly height: number;
  readonly nodes: readonly SceneNode[];
}

export interface ChartTable {
  readonly caption: string;
  readonly columns: readonly string[];
  readonly rows: readonly (readonly string[])[];
}

export interface Chart {
  readonly id: string;
  readonly title: string;
  /** One sentence generated from the same data; the chart's accessible name (MA-INS-5). */
  readonly summary: string;
  readonly scene: Scene;
  readonly table: ChartTable;
  /** The exact value of each selectable mark, in reading order (MA-INS-6). */
  readonly marks: readonly string[];
  /** The local day of each mark when every mark is one day: picking it opens that day (S-13). */
  readonly markDates?: readonly LocalDate[];
}

export interface InsightBlock {
  readonly id: TrackedDomain;
  readonly title: string;
  /** Headline and other figures, all in the server's words. */
  readonly lines: readonly string[];
  /** Set when the period has too little data; then there are no charts (MA-INS-4). */
  readonly noDataText?: string;
  readonly charts: readonly Chart[];
  readonly vessel?: { readonly valueMl: number; readonly goalMl: number; readonly label: string };
  /** The user's own previous period of the same length, in words with both figures (MA-INS-3). */
  readonly comparison?: string;
  /** A small decorative line of the period by bucket; its text is `lines`. */
  readonly spark?: Scene;
  /** Further figures: bedtime regularity, a gate still to reach. */
  readonly details?: readonly string[];
  /** Medication only: each medication's own counts for the period. */
  readonly medications?: readonly InsightMedicationRow[];
}

export type InsightRange = 7 | 30 | 90;

export interface InsightsOverview {
  readonly rangeDays: InsightRange;
  readonly rangeLabel: string;
  /** The periods the backend computes; the screen offers these and no other. */
  readonly ranges: readonly InsightRange[];
  /** One block per domain the account has turned on. */
  readonly blocks: readonly InsightBlock[];
  /** The server's sentence for an account with no block at all. */
  readonly notice?: string;
  /** The hit days of this Monday week, with the counts switch on (PRODUCT_SPEC R-GAM-1, ROADMAP G9.4). */
  readonly counts?: string;
}

/** One domain of a month: its lines when it met the month's gate, else the gate with its progress. */
export interface InsightMonthDomain {
  readonly id: Domain;
  readonly title: string;
  readonly recordedDays: number;
  readonly meetsGate: boolean;
  readonly lines: readonly string[];
  readonly gateText?: string;
}

/** One medication of the month, with its own counts; `percent` only from five resolved doses. */
export interface InsightMedicationRow {
  readonly id: string;
  readonly name: string;
  readonly archived: boolean;
  /** The row in the server's words, the counts first. */
  readonly line: string;
  readonly taken: number;
  readonly resolved: number;
  readonly percent?: number;
  readonly asNeededLogs: number;
}

export interface InsightMonth {
  readonly month: string;
  readonly monthLabel: string;
  readonly previousMonth: string;
  readonly nextMonth?: string;
  readonly reportable: boolean;
  readonly daysWithRecords: number;
  readonly summary: string;
  readonly domains: readonly InsightMonthDomain[];
  readonly medications: readonly InsightMedicationRow[];
  readonly notice?: string;
}

/** One pattern that passed the checks, with how it was worked out (VISUALS VA-IN-03). */
export interface InsightItem {
  readonly id: string;
  readonly text: string;
  /** The period the pattern read, and each of its two rows with what it counts. */
  readonly period: string;
  readonly evidence: string;
  readonly howWorkedOut: readonly string[];
  /** Its pattern card, which every rule has (supervisor decision, 2026-11-28). */
  readonly chart: Chart;
}

/** One month of an area of the year: `text` is the cell as `/stats year` prints it. */
export interface InsightYearMonth {
  readonly month: string;
  readonly label: string;
  readonly recordedDays: number;
  readonly text: string;
}

/** One area of the year: its months, the year in words, and the weeks as a chart (never for medication). */
export interface InsightYearArea {
  readonly id: Domain;
  readonly title: string;
  readonly recordedDays: number;
  readonly months: readonly InsightYearMonth[];
  readonly total?: string;
  readonly heat?: Chart;
}

/** The calendar year of `/stats year` (MINI_APP 7.11, the Year tab); `lines` are the chat's text word for word. */
export interface InsightYear {
  readonly year: number;
  readonly yearLabel: string;
  readonly previousYear?: number;
  readonly nextYear?: number;
  readonly days: number;
  readonly daysWithRecords: number;
  readonly summary: string;
  readonly outageNote?: string;
  readonly gateNote?: string;
  readonly areas: readonly InsightYearArea[];
  readonly lines: readonly string[];
  readonly notice?: string;
}

/** One period of an area: `text` as `/stats compare` prints it; below the gate no `figure` and no `value`. */
export interface InsightCompareCell {
  readonly text: string;
  readonly recordedDays: number;
  readonly figure?: string;
  readonly value?: number;
}

/** One area of a comparison: both periods and the difference in words when both show a figure. */
export interface InsightCompareArea {
  readonly id: Domain;
  readonly title: string;
  readonly earlier: InsightCompareCell;
  readonly later: InsightCompareCell;
  readonly difference?: string;
}

/** One side of a comparison: its name, its days and its days with records. */
export interface InsightComparePeriod {
  readonly label: string;
  readonly start: LocalDate;
  readonly end: LocalDate;
  readonly days: number;
  readonly daysWithRecords: number;
  readonly summary: string;
}

/** What a comparison puts side by side: the fixed pairs, or two months (YYYY-MM) in either order. */
export type CompareChoice =
  | { readonly kind: 'weeks' }
  | { readonly kind: 'months' }
  | { readonly kind: 'pair'; readonly first: string; readonly second: string };

/** Two periods of `/stats compare` (MINI_APP 7.11, the Compare view); `lines` are the chat's text word for word. */
export interface InsightCompare {
  readonly selection: CompareChoice['kind'];
  readonly earlier: InsightComparePeriod;
  readonly later: InsightComparePeriod;
  readonly gateNote?: string;
  readonly differenceNote: string;
  readonly areas: readonly InsightCompareArea[];
  readonly months: readonly { readonly month: string; readonly label: string }[];
  readonly lines: readonly string[];
  readonly notice?: string;
}

/** One area of the rhythm: `text` as `/stats rhythm` prints it; from its 14-day gate the 24 hours from 00:00. */
export interface InsightRhythmArea {
  readonly id: Domain;
  readonly title: string;
  /** What `hours` counts: entries, check-ins, doses taken, nights asleep, meals. */
  readonly counts: string;
  readonly recordedDays: number;
  readonly days: string;
  readonly text: string;
  readonly summary?: string;
  readonly hours?: readonly number[];
}

/** The rhythm of the day of `/stats rhythm` (MINI_APP 7.11, the Rhythm view); `lines` are the chat's text. */
export interface InsightRhythm {
  readonly summary: string;
  readonly gateNote?: string;
  readonly clockNote: string;
  readonly areas: readonly InsightRhythmArea[];
  readonly lines: readonly string[];
  readonly notice?: string;
}

export interface InsightList {
  readonly windowLabel: string;
  readonly crossDomain: boolean;
  readonly items: readonly InsightItem[];
  /** The patterns close to their minimum data, with the count still needed. */
  readonly close: readonly string[];
  readonly notice?: string;
  /** With no pattern shown: the areas a pattern could read that are not turned on. */
  readonly areasOff?: string;
}

// ---------- tracking domains (MINI_APP 7.7, 7.9, 7.12) ----------
// Amounts are whole millilitres, the stored unit (MA-HYD-3). Every sentence is the server's.

export type Domain = 'medication' | 'hydration' | 'mood' | 'sleep' | 'nutrition';

/** A domain with a consent of its own; every one has a calendar and a block of the month. */
export type TrackedDomain = Domain;

/** A read of a domain whose consent is missing: the screen shows "turned off", not an error. */
export const OFF = 'off';
export type Off = typeof OFF;

export interface WaterDay {
  readonly date: LocalDate;
  readonly totalMl: number;
  readonly entries: number;
  readonly text: string;
  readonly goalMl?: number;
  readonly percent?: number;
  /** The vessel's accessible name: value, goal and percent (MA-HYD-2). */
  readonly vesselLabel?: string;
}

/** A drink type. Every type counts in full toward the goal. Water is the default (R-HYD-11). */
export type DrinkKind = 'water' | 'tea' | 'coffee' | 'juice' | 'milk' | 'soft_drink' | 'other';

export interface WaterEntry {
  readonly id: string;
  readonly date: LocalDate;
  readonly time: LocalTime;
  readonly amountMl: number;
  readonly text: string;
  /** Brought in by an import; shown as such (ROADMAP G10.5). */
  readonly imported?: boolean;
}

export interface WaterLogged {
  readonly entry: WaterEntry;
  readonly day: WaterDay;
  /** True only for the entry that first takes the day to the goal (MA-HYD-5). */
  readonly goalReachedNow: boolean;
}

export interface WaterLimits {
  readonly entryMinMl: number;
  readonly entryMaxMl: number;
  readonly goalMinMl: number;
  readonly goalMaxMl: number;
  readonly presetsMax: number;
}

export interface WaterSettings {
  readonly presetsMl: readonly number[];
  readonly goalMl?: number;
  readonly limits: WaterLimits;
  readonly version: number;
}

export interface WaterSettingsInput {
  readonly presetsMl: readonly number[];
  readonly goalMl?: number;
}

export interface WaterSummary {
  readonly today: WaterDay;
  readonly presetsMl: readonly number[];
  readonly chart?: Chart;
  readonly noDataText?: string;
}

export interface MoodStop {
  readonly step: number;
  readonly label: string;
}

export interface MoodScale {
  readonly valence: readonly MoodStop[];
  readonly energy: readonly MoodStop[];
  readonly blobRevision: string;
  /** "Dosegram records how you feel. It does not assess it." (MA-MOOD-7) */
  readonly statement: string;
}

export interface BlobColours {
  readonly fillInner: string;
  readonly fillOuter: string;
  readonly outline: string;
  readonly ground: string;
  readonly background: string;
}

export interface BlobFace {
  readonly ink: string;
  readonly eyes: readonly (readonly number[])[];
  readonly mouth: readonly number[];
  readonly strokeWidth: number;
  readonly brows: readonly (readonly number[])[];
  /** Details (VISUALS 4.4, 2026-11-15): a circle `cx, cy, r` in each open eye, in `glint`. */
  readonly glint?: string;
  readonly glints?: readonly (readonly number[])[];
  /** Details: an ellipse `cx, cy, rx, ry` under each eye of a pleasant state, in `cheek`. */
  readonly cheek?: string;
  readonly cheeks?: readonly (readonly number[])[];
}

/** One drawn state in units of the blob radius; the geometry is the server's (MINI_APP 7.9). */
export interface BlobState {
  readonly id: string;
  readonly outline: readonly number[];
  readonly outlineWidth: number;
  readonly isDotted: boolean;
  readonly gradient: readonly number[];
  readonly ground: readonly number[];
  readonly light: BlobColours;
  readonly dark: BlobColours;
  readonly face?: BlobFace;
}

export interface BlobAsset {
  readonly revision: string;
  readonly states: readonly BlobState[];
}

export interface MoodCheckin {
  readonly id: string;
  readonly date: LocalDate;
  readonly time: LocalTime;
  readonly valence: number;
  readonly energy?: number;
  readonly label: string;
  readonly blobState: string;
  readonly imported?: boolean;
  /** The person's own words; only in the list of a range and in the answer to a change (MA-MOOD-6). */
  readonly note?: string;
}

export interface MoodCheckinInput {
  readonly valence: number;
  readonly energy?: number;
}

export interface MoodDay {
  readonly date: LocalDate;
  readonly checkIns: number;
  readonly text: string;
  readonly blobState: string;
  readonly latest?: MoodCheckin;
}

export interface MoodRecorded {
  readonly checkin: MoodCheckin;
  readonly day: MoodDay;
}

export interface MoodSummaryDay {
  readonly date: LocalDate;
  readonly label: string;
  /** The day in words, for the accessible name of its small blob. */
  readonly name: string;
  readonly blobState: string;
  readonly checkIns: number;
}

export interface MoodSummary {
  readonly today: MoodDay;
  readonly days: readonly MoodSummaryDay[];
}

// ---------- sleep (MINI_APP 7.10) ----------
// Every value carries its source in words (MA-SLEEP-1); no score and no reference duration (MA-SLEEP-3, MA-SLEEP-4).

export type SleepKind = 'night' | 'nap';

export interface SleepEpisode {
  readonly id: string;
  readonly kind: SleepKind;
  /** The sleep day: the local date on which the episode ended. */
  readonly date: LocalDate;
  readonly onsetAt: string;
  readonly wakeAt: string;
  readonly bedtime: LocalTime;
  readonly wakeTime: LocalTime;
  readonly minutes: number;
  readonly duration: string;
  readonly source: string;
  readonly text: string;
  readonly quality?: number;
  readonly imported?: boolean;
}

export interface SleepEpisodeInput {
  readonly kind: SleepKind;
  /** Instants, ISO 8601 with offset. */
  readonly onsetAt: string;
  readonly wakeAt: string;
}

export type SleepCheckinKind = 'going_to_sleep' | 'awake';

export interface SleepStatus {
  readonly text: string;
  /** The clock time of an open "Going to sleep"; the primary button is then "I'm up". */
  readonly openSince?: LocalTime;
  readonly lastNight?: SleepEpisode;
  readonly goalMinutes?: number;
  readonly goalText?: string;
  /** "I'm up" found no open night: nothing is guessed, the night is asked (R-SLP-4). */
  readonly needsBedtime: boolean;
}

export interface SleepSettings {
  readonly goalMinutes?: number;
  readonly limits: { readonly goalMinMinutes: number; readonly goalMaxMinutes: number };
  readonly version: number;
}

export interface SleepSummaryDay {
  readonly date: LocalDate;
  readonly label: string;
  readonly name: string;
  readonly minutes?: number;
}

export interface SleepSummary {
  readonly status: SleepStatus;
  readonly lines: readonly string[];
  readonly days: readonly SleepSummaryDay[];
  readonly chart?: Chart;
  readonly noDataText?: string;
}

/** One recorded sleep of the last 30 nights; `from` and `to` are minutes after 18:00 of the evening before. */
export interface SleepNightSpan {
  readonly bedtime: LocalTime;
  readonly wakeTime: LocalTime;
  readonly minutes: number;
  readonly duration: string;
  readonly from: number;
  readonly to: number;
}

/** One sleep day of the last 30 nights: its line as /sleep history prints it, its night and its naps. */
export interface SleepNightsDay {
  readonly date: LocalDate;
  readonly label: string;
  readonly text: string;
  readonly night?: SleepNightSpan;
  readonly naps: readonly SleepNightSpan[];
}

/** The usual bedtime and wake time with how much each varied, from 14 nights. */
export interface SleepUsualTimes {
  readonly bedtime: LocalTime;
  readonly bedtimeMinute: number;
  readonly bedtimeSpreadMinutes: number;
  readonly wakeTime: LocalTime;
  readonly wakeMinute: number;
  readonly wakeSpreadMinutes: number;
}

/** The last 30 nights of /sleep history (MINI_APP 7.10, the Nights view); `lines` are the chat's text. */
export interface SleepNights {
  readonly nightsRecorded: number;
  readonly naps: number;
  readonly summary: string;
  readonly usualText?: string;
  readonly usual?: SleepUsualTimes;
  readonly days: readonly SleepNightsDay[];
  readonly lines: readonly string[];
  readonly notice?: string;
}

// ---------- food (MINI_APP 7.8) ----------
// A meal journal: a type, a time and the person's own words. No energy, no target, no rating (MA-FOOD-1).

export type MealKind = 'breakfast' | 'lunch' | 'dinner' | 'snack';

export interface Meal {
  readonly id: string;
  readonly date: LocalDate;
  readonly time: LocalTime;
  readonly occurredAt: string;
  readonly mealType: MealKind;
  readonly label: string;
  /** The meal in words, the row's accessible name. */
  readonly text: string;
  readonly description?: string;
  readonly imported?: boolean;
}

export interface MealInput {
  readonly mealType: MealKind;
  /** An instant, ISO 8601 with offset; absent is now. */
  readonly occurredAt?: string;
  readonly description?: string;
  /** The meal this one replaces (an edit). */
  readonly supersedes?: string;
}

/** The corrections of the day detail (MINI_APP S-13): each replaces the entry by a new one; instants are ISO 8601. */
export interface WaterChange {
  readonly amountMl: number;
  readonly occurredAt: string;
}

export interface MoodChange {
  readonly valence: number;
  /** Absent or blank for no note. */
  readonly note?: string;
}

export interface SleepChange {
  readonly onsetAt: string;
  readonly wakeAt: string;
}

export interface MealChange {
  readonly mealType: MealKind;
  readonly occurredAt: string;
  readonly description?: string;
}

/** Which planned main meals a day has; `planned` is 0 when the person plans none (a count, never a rate). */
export interface NutritionDay {
  readonly date: LocalDate;
  readonly label: string;
  readonly text: string;
  readonly meals: number;
  readonly snacks: number;
  readonly planned: number;
  readonly plannedLogged: number;
  readonly logged: readonly MealKind[];
  readonly notLogged: readonly MealKind[];
}

export interface MealRecorded {
  readonly meal: Meal;
  readonly day: NutritionDay;
}

export interface NutritionSummary {
  readonly today: NutritionDay;
  readonly days: readonly NutritionDay[];
  readonly perMeal: readonly { readonly mealType: MealKind; readonly label: string; readonly days: number }[];
  /** The weekly line in the server's words (MA-FOOD-4). */
  readonly text: string;
}

export interface NutritionSettings {
  readonly planned: readonly MealKind[];
  readonly version: number;
}

export interface CalendarSwatch {
  readonly state: 'value' | 'empty' | 'future';
  readonly step?: number;
  readonly hasNoRecord: boolean;
  readonly blobState?: string;
}

export interface CalendarDay {
  readonly date: LocalDate;
  readonly swatch: CalendarSwatch;
  /** The date and the value in words (MA-HIST-1). */
  readonly name: string;
  /** The short value printed in the cell on request (MA-HIST-3). */
  readonly value?: string;
}

export interface InsightCalendar {
  readonly domain: Domain;
  readonly month: string;
  readonly monthLabel: string;
  readonly previousMonth: string;
  readonly nextMonth?: string;
  readonly steps: number;
  readonly weekStart: number;
  readonly days: readonly CalendarDay[];
  readonly legend: readonly { readonly label: string; readonly swatch: CalendarSwatch }[];
  readonly summary: string;
  readonly domains: readonly Domain[];
}

// ---------- settings and consent (MINI_APP 7.15) ----------

export type ImageTheme = 'auto' | 'light' | 'dark';

export interface AccountSettings {
  readonly language: string;
  readonly languages: readonly Choice[];
  readonly timeZone: string;
  readonly imageTheme: ImageTheme;
  /** "Animated mood": the answer to a mood check-in in the chat moves (VISUALS section 4.6). */
  readonly animatedMood: boolean;
  /** The mood consent is given: only then is "Animated mood" shown and can it be turned on (BOT_UX BUX-SET-09). */
  readonly animatedMoodOffered: boolean;
  /** "Counts in reports" (PRODUCT_SPEC R-GAM-5), the switch of the chat's /settings. */
  readonly countsInReports: boolean;
  /** "Notes after updates" (BOT_UX section 6.5), the switch of the chat's /settings. */
  readonly whatsNew: boolean;
  /** "Animated recaps": the monthly report ends with the month in motion (VISUALS IMG-31). */
  readonly animatedRecaps: boolean;
  /** The region declared at onboarding (ROADMAP G2.8); absent for an account created before onboarding asked it. */
  readonly region?: string;
  /** The regions it may be set to, named in the reader's language. */
  readonly regions: readonly Choice[];
  readonly version: number;
}

export interface AccountSettingsInput {
  readonly language: string;
  readonly timeZone: string;
  readonly imageTheme: ImageTheme;
  readonly animatedMood: boolean;
  /** Absent keeps the stored choice, as the server does for a client written before it. */
  readonly countsInReports?: boolean;
  readonly whatsNew?: boolean;
  readonly animatedRecaps?: boolean;
  readonly region?: string;
}

export interface QuietHours {
  readonly start: LocalTime;
  readonly end: LocalTime;
}

export interface NotificationSettings {
  readonly discreet: boolean;
  readonly quietHours?: QuietHours;
  /** What each setting does today, in the server's words. */
  readonly notes: readonly string[];
  readonly version: number;
}

export interface NotificationSettingsInput {
  readonly discreet: boolean;
  readonly quietHours?: QuietHours;
}

export interface TimeZoneChoice {
  readonly id: string;
  readonly offset: string;
}

export interface TimeZonePreview {
  readonly timeZone: string;
  readonly localTime: string;
  readonly lines: readonly string[];
}

export interface ConsentItem {
  readonly purpose: string;
  readonly title: string;
  readonly granted: boolean;
  readonly text: string;
}

export interface Consents {
  readonly items: readonly ConsentItem[];
  readonly notes: readonly string[];
}

// ---------- reminders (ADR-023) ----------

/** The day the presets refer to: anchors, work hours (ISO weekdays, Monday 1) and quiet hours. */
export interface DayProfile {
  readonly version: number;
  readonly wake: LocalTime;
  readonly breakfast: LocalTime;
  readonly lunch: LocalTime;
  readonly dinner: LocalTime;
  readonly bedtime: LocalTime;
  readonly workDays: readonly number[];
  readonly workStart: LocalTime;
  readonly workEnd: LocalTime;
  readonly quietStart: LocalTime;
  readonly quietEnd: LocalTime;
  /** Whether the person ever saved it; until then it is the product's default and set-up offers it. */
  readonly saved?: boolean;
}

export type DayProfileInput = Omit<DayProfile, 'version' | 'saved'>;

/** One prompt kind; `presetId` is present when a plan is on. */
export interface ReminderKind {
  readonly kind: string;
  readonly name: string;
  readonly available: boolean;
  readonly presetId?: string;
  readonly presetName?: string;
  readonly nextAt?: string;
}

export interface Reminders {
  readonly timeZone: string;
  readonly kinds: readonly ReminderKind[];
  readonly medicationSchedules: number;
  readonly day: DayProfile;
  readonly pausedUntil?: string;
}

export interface PromptPreset {
  readonly id: string;
  readonly kind: string;
  readonly name: string;
  readonly available: boolean;
  readonly preview: readonly string[];
}

export interface ReminderPresets {
  readonly prompts: readonly PromptPreset[];
}

/** The custom water plan: a reminder every `everyMinutes` (30 to 720) from `from` until `until`. */
export interface WaterInterval {
  readonly everyMinutes: number;
  readonly from: LocalTime;
  readonly until: LocalTime;
}

export interface ReminderTimelineEntry {
  readonly at: string;
  readonly kind: string;
  readonly name: string;
}

export interface ReminderTimeline {
  readonly date: LocalDate;
  readonly entries: readonly ReminderTimelineEntry[];
}

// ---------- exports (MINI_APP S-14, ARCHITECTURE 9.7) ----------

export type ExportKind = 'full_zip' | 'record_summary_pdf';

/** MA-REP-5: the states the page shows while it is open. */
export type ExportState = 'awaiting_confirmation' | 'preparing' | 'ready' | 'downloaded' | 'expired' | 'failed';

export interface ExportItem {
  readonly id: string;
  readonly kind: ExportKind;
  readonly state: ExportState;
  readonly from?: LocalDate;
  readonly to?: LocalDate;
  readonly fileName?: string;
  readonly byteSize?: number;
  readonly createdAt: string;
  readonly expiresAt?: string;
}

/** The latest exports; `discreet` says a record summary numbers the medications unless `includeNames` is sent. */
export interface ExportList {
  readonly items: readonly ExportItem[];
  readonly discreet: boolean;
}

export interface ExportRequest {
  readonly kind: ExportKind;
  /** The record summary of the last so many days, in the account's time zone. */
  readonly days?: number;
  readonly from?: LocalDate;
  readonly to?: LocalDate;
  /** The record summary of a calendar month, `2026-11`: the current one (to today) or one of the eleven before it. */
  readonly month?: string;
  /** Keep the medication names while discreet reminders are on; otherwise the file numbers the medications. */
  readonly includeNames?: boolean;
}

/** `url` is absolute: the Telegram client fetches it with downloadFile (MA-NATIVE-13). */
export interface ExportTicket {
  readonly url: string;
  readonly fileName: string;
  readonly expiresAt: string;
}

/** A count the user keeps for one medication (ROADMAP G9.10); decimals are strings. */
export interface InventoryView {
  readonly onHand: Decimal;
  readonly perIntake: Decimal;
  readonly thresholdDays: number | null;
  readonly thresholdUnits: Decimal | null;
  readonly lastRefill: Decimal | null;
  /** From the user's own schedule; null for as needed or a count that outlasts the horizon. */
  readonly daysOfSupply: number | null;
  readonly coversUntil: LocalDate | null;
  readonly belowThreshold: boolean;
  readonly countMayBeOff: boolean;
  /** The same facts as one sentence, written by the server. */
  readonly summary: string;
  readonly version: number;
}

export interface InventoryInput {
  readonly onHand: Decimal;
  readonly perIntake: Decimal;
  readonly thresholdDays?: number;
}

/** A domain whose records can be deleted on their own (ROADMAP G5.7, PRODUCT_SPEC R-IDC-20). */
export type DeletionDomain = 'medication' | 'hydration' | 'mood' | 'sleep' | 'nutrition';

/** A deletion request: the confirmation waits in the chat until `expiresAt` (MINI_APP 8.8). */
export interface DeletionRequest {
  readonly status: 'confirmation_sent';
  readonly expiresAt: string;
}

// ---------- imports (ROADMAP G10.5, G10.7; MINI_APP S-14) ----------

export type ImportSource = 'dosegram_csv' | 'apple_health';
export type ImportState = 'open' | 'committed' | 'cancelled' | 'undone';
export type ImportTemplateKind = 'water' | 'mood' | 'sleep' | 'meals';

/** The records of one domain in an import: new, duplicates, conflicts and, once committed, imported. */
export interface ImportDomainCounts {
  readonly domain: string;
  readonly fresh: number;
  readonly duplicates: number;
  readonly conflicts: number;
  readonly imported: number;
}

/** A refused row: its file line (or record number), the column and a code; never the value. */
export interface ImportRowError {
  readonly line: number;
  readonly field: string;
  readonly code: string;
}

/** An import and its preview (PRODUCT_SPEC R-IMX-8). */
export interface ImportView {
  readonly id: string;
  readonly source: ImportSource;
  readonly state: ImportState;
  readonly createdAt: string;
  readonly committedAt?: string;
  readonly closedAt?: string;
  readonly domains: readonly ImportDomainCounts[];
  readonly invalid: number;
  readonly skipped: number;
  readonly ignored: number;
  readonly withoutConsent: number;
  readonly noOffset: number;
  readonly errors: readonly ImportRowError[];
  readonly from?: LocalDate;
  readonly to?: LocalDate;
}

/** A normalised device record (the raw file never leaves the device, R-IMX-7). */
export interface ImportDeviceRecord {
  readonly type: 'water' | 'sleep_main' | 'sleep_nap';
  readonly at?: string;
  readonly amountMl?: number;
  readonly onset?: string;
  readonly wake?: string;
}

/** One batch: CSV rows with their header, or device records. */
export interface ImportBatch {
  readonly csv?: string;
  readonly firstLine?: number;
  readonly records?: readonly ImportDeviceRecord[];
  readonly ignored?: number;
  readonly firstIndex?: number;
}

/** A card the app may send to the chat, by its kind and the sentence the card states (VISUALS IMG-17). */
export interface ReportCardOffer {
  readonly kind: string;
  readonly sentence: string;
}

/** The shareable cards on offer now; `available` is false without the images-in-chat consent. */
export interface ReportCards {
  readonly available: boolean;
  /** Discreet mode is on: the person confirms before a card is sent. */
  readonly discreet: boolean;
  /** The sentence shown before any card is sent, in the server's words. */
  readonly warning: string;
  readonly cards: readonly ReportCardOffer[];
  /** The cards of the share builder (MINI_APP 7.11): each over its own periods, under its own title and warning. */
  readonly builder: readonly ReportCardChoice[];
  readonly builderTitle?: string;
  readonly builderWarning?: string;
}

/** One period a builder card is drawn over, and the kind that names that card. */
export interface ReportCardPeriod {
  readonly days: number;
  readonly label: string;
  readonly kind: string;
}

/** One card of the share builder: its title and its periods. */
export interface ReportCardChoice {
  readonly card: string;
  readonly title: string;
  readonly periods: readonly ReportCardPeriod[];
}

/** A card as the chat would receive it: its PNG, base64, and its text equivalent; no PNG when no image can be drawn. */
export interface ReportCardPreview {
  readonly kind: string;
  readonly altText: string;
  readonly png?: string;
}
