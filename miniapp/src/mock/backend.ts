// In-memory backend for browser development and tests. It must not ship (MA-TEST-2).
import { ApiError, type ApiClient, type FieldError } from '../api/client';
import type {
  DeletionRequest,
  ExportItem,
  ExportRequest,
  InventoryView,
  Medication,
  MedicationDraft,
  OccurrenceActionResult,
  Schedule,
  ScheduleDraft,
} from '../api/types';
import { parseDecimal, isPositive } from '../forms/decimal';
import {
  MEDICATION_OPTIONS,
  doseUnitLabel,
  SCHEDULE_PATTERNS,
  WEEKDAYS,
  seedMedications,
  seedSchedules,
  toSummary,
  type MedicationRecord,
} from './data';
import { toLocalDate } from './dates';
import { correctPastDose, MockDay, otherDay } from './day';
import { MockImports } from './imports';
import { buildInsightList, buildMonth, buildOverview, doseHistory } from './insights';
import { buildPreview } from './preview';
import { buildYear } from './year';
import { buildCompare } from './compare';
import { buildRhythm } from './rhythm';
import { MockReminders } from './reminders';
import { MockTracking } from './tracking';

export const MOCK_BACKEND_MARKER = 'dosegram-mock-backend';
const ZONE_LABEL = 'Europe/Kyiv';

export type MockScenario = 'typical' | 'empty' | 'error';

export interface MockBackendOptions {
  readonly now?: () => Date;
  readonly scenario?: MockScenario;
  readonly latencyMs?: number;
}

function draftErrors(draft: MedicationDraft, others: readonly Medication[]): FieldError[] {
  const errors: FieldError[] = [];
  const name = draft.name.trim().toLowerCase();
  if (name === '') errors.push({ field: 'name', code: 'name_required' });
  else if ([...name].length > MEDICATION_OPTIONS.limits.nameMax) errors.push({ field: 'name', code: 'name_too_long' });
  else if (others.some((other) => other.status !== 'archived' && other.name.toLowerCase() === name)) {
    errors.push({ field: 'name', code: 'name_taken' });
  }
  const dose = parseDecimal(draft.doseAmount, { integerDigits: 4, fractionDigits: 3 });
  if (dose === null || !isPositive(dose)) errors.push({ field: 'doseAmount', code: 'dose_invalid' });
  return errors;
}

export class MockBackend implements ApiClient {
  readonly marker = MOCK_BACKEND_MARKER;
  scenario: MockScenario;
  /** Every call, by resource name, in order. Tests assert on it. */
  readonly calls: string[] = [];

  private readonly now: () => Date;
  private readonly latencyMs: number;
  private records: MedicationRecord[] = [];
  private day = new MockDay(true);
  /** Water, mood, calendar, settings and consents. Tests reach in, for example to withdraw a consent. */
  tracking!: MockTracking;
  /** The reminders hub, the presets and the day profile (ADR-023). */
  reminderState!: MockReminders;
  private storedSchedules: Schedule[] = [];
  private readonly answered = new Map<string, OccurrenceActionResult>();
  /** The taken times given for doses of past days, by occurrence id. */
  private readonly pastCorrections = new Map<string, number>();
  private readonly replies = new Map<string, unknown>();
  private nextId = 1;
  /** The exports, newest first. Tests confirm one with `confirmExport`, as the chat would. */
  exportItems: ExportItem[] = [];
  /** Every export request as the app sent it, oldest first. */
  exportRequests: ExportRequest[] = [];
  /** The imports (ROADMAP G10.5): tests read the batches the server received and turn the consent off. */
  importState!: MockImports;

  constructor(options: MockBackendOptions = {}) {
    this.now = options.now ?? (() => new Date());
    this.latencyMs = options.latencyMs ?? 0;
    this.scenario = options.scenario ?? 'typical';
    this.reset();
  }

  /** Reloads the seed data for the current scenario. */
  reset(): void {
    const empty = this.scenario === 'empty';
    this.records = empty ? [] : seedMedications();
    this.storedSchedules = empty ? [] : seedSchedules(this.localToday());
    this.day = new MockDay(!empty);
    this.tracking = new MockTracking(() => this.localToday(), () => this.minute(), !empty);
    // A new account has never saved its day: set-up offers it (supervisor decision, 2026-11-14).
    this.reminderState = new MockReminders(!empty);
    this.importState = new MockImports(this.now);
  }

  resolveInChat(occurrenceId: string): void {
    this.day.resolveInChat(occurrenceId, this.minute());
  }

  private minute(): number {
    const now = this.now();
    return now.getHours() * 60 + now.getMinutes();
  }

  private localToday(): string {
    return toLocalDate(this.now());
  }

  private async respond<T>(resource: string, produce: () => T): Promise<T> {
    this.calls.push(resource);
    if (this.latencyMs > 0) await new Promise((resolve) => setTimeout(resolve, this.latencyMs));
    if (this.scenario === 'error') throw new ApiError('server', 'MOCK-0001');
    return produce();
  }

  private find(id: string): MedicationRecord {
    const record = this.records.find((candidate) => candidate.medication.id === id);
    if (!record) throw new ApiError('not_found', 'MOCK-0404');
    return record;
  }

  private checked(draft: MedicationDraft, exceptId?: string): void {
    const others = this.records.map((record) => record.medication).filter((other) => other.id !== exceptId);
    const errors = draftErrors(draft, others);
    if (errors.length > 0) throw new ApiError('validation', 'MOCK-0422', errors);
  }

  today: ApiClient['today'] = (date) =>
    this.respond('today', () => {
      if (!this.tracking.isOn('medication')) throw new ApiError('consent_required', 'MOCK-0403');
      const today = this.localToday();
      const withOccurrences = this.scenario !== 'empty';
      return date === undefined || date === today
        ? this.day.view(today, this.minute())
        : otherDay(date, today, withOccurrences, this.pastCorrections);
    });

  actOnOccurrence: ApiClient['actOnOccurrence'] = (id, action, key) =>
    this.respond('occurrences/actions', () => {
      const replay = this.answered.get(key);
      if (replay) return replay;
      const date = id.slice(-10);
      const result = this.day.act(id, action, this.minute()) ?? correctPastDose(this.pastCorrections, id, action, date);
      if (!result) throw new ApiError('not_found', 'MOCK-0404');
      this.answered.set(key, result);
      return result;
    });

  nutritionSummary: ApiClient['nutritionSummary'] = (from, to) =>
    this.respond('nutrition/summary', () => this.tracking.food.summary(from, to));

  meals: ApiClient['meals'] = (from, to) => this.respond('meals', () => this.tracking.food.mealsIn(from, to));

  addMeal: ApiClient['addMeal'] = (input, key) =>
    this.respond('meals:create', () => this.once(key, () => this.tracking.food.add(input)));

  removeMeal: ApiClient['removeMeal'] = (id) => this.respond('meals/{id}:delete', () => this.tracking.food.remove(id));

  recentMeals: ApiClient['recentMeals'] = (mealType) =>
    this.respond('meals/recent', () => this.tracking.food.recent(mealType));

  nutritionSettings: ApiClient['nutritionSettings'] = () =>
    this.respond('nutrition/settings', () => this.tracking.food.settings());

  saveNutritionSettings: ApiClient['saveNutritionSettings'] = (planned, version) =>
    this.respond('nutrition/settings:update', () => this.tracking.food.saveSettings(planned, version));

  sleepSummary: ApiClient['sleepSummary'] = () => this.respond('sleep/summary', () => this.tracking.sleep.summary());

  sleepNights: ApiClient['sleepNights'] = () => this.respond('sleep/nights', () => this.tracking.sleep.nights());

  sleepEpisodes: ApiClient['sleepEpisodes'] = (from, to) =>
    this.respond('sleep/episodes', () => this.tracking.sleep.episodesIn(from, to));

  addSleep: ApiClient['addSleep'] = (input, key) =>
    this.respond('sleep/episodes:create', () => this.once(key, () => this.tracking.sleep.add(input)));

  removeSleep: ApiClient['removeSleep'] = (id) =>
    this.respond('sleep/episodes/{id}:delete', () => this.tracking.sleep.remove(id));

  sleepCheckIn: ApiClient['sleepCheckIn'] = (kind, key) =>
    this.respond('sleep/checkins:create', () => this.once(key, () => this.tracking.sleep.checkIn(kind)));

  sleepSettings: ApiClient['sleepSettings'] = () => this.respond('sleep/settings', () => this.tracking.sleep.settings());

  saveSleepSettings: ApiClient['saveSleepSettings'] = (goalMinutes, version) =>
    this.respond('sleep/settings:update', () => this.tracking.sleep.saveSettings(goalMinutes, version));

  reminders: ApiClient['reminders'] = () => this.respond('reminders', () => this.reminderState.view());

  reminderPresets: ApiClient['reminderPresets'] = () =>
    this.respond('reminders/presets', () => this.reminderState.presets());

  turnOnReminder: ApiClient['turnOnReminder'] = (presetId, key) =>
    this.respond('reminders/plans:create', () => this.once(key, () => this.reminderState.turnOn(presetId)));

  turnOnMorningSummary: ApiClient['turnOnMorningSummary'] = (at, key) =>
    this.respond('reminders/plans:create', () => this.once(key, () => this.reminderState.turnOnMorningSummary(at)));

  turnOnWaterInterval: ApiClient['turnOnWaterInterval'] = (plan, key) =>
    this.respond('reminders/plans:create', () => this.once(key, () => this.reminderState.turnOnWaterInterval(plan)));

  turnOffReminder: ApiClient['turnOffReminder'] = (kind) =>
    this.respond('reminders/plans/{kind}:delete', () => this.reminderState.turnOff(kind));

  pauseReminders: ApiClient['pauseReminders'] = (hours, key) =>
    this.respond('reminders/pause:create', () => this.once(key, () => this.reminderState.pause(hours)));

  saveDayProfile: ApiClient['saveDayProfile'] = (input, version) =>
    this.respond('reminders/day:update', () => this.reminderState.saveDay(input, version));

  reminderTimeline: ApiClient['reminderTimeline'] = () =>
    this.respond('reminders/timeline', () => this.reminderState.timeline());

  waterSummary: ApiClient['waterSummary'] = () => this.respond('hydration/summary', () => this.tracking.waterSummary());

  waterEntries: ApiClient['waterEntries'] = (from, to) =>
    this.respond('hydration/entries', () => this.tracking.waterEntries(from, to));

  addWater: ApiClient['addWater'] = (amountMl, key, drink) =>
    this.respond('hydration/entries:create', () => this.once(key, () => this.tracking.addWater(amountMl, drink)));

  removeWater: ApiClient['removeWater'] = (id) =>
    this.respond('hydration/entries/{id}:delete', () => this.tracking.removeWater(id));

  waterSettings: ApiClient['waterSettings'] = () => this.respond('hydration/settings', () => this.tracking.waterSettings());

  saveWaterSettings: ApiClient['saveWaterSettings'] = (input, version) =>
    this.respond('hydration/settings:update', () => this.tracking.saveWaterSettings(input, version));

  moodScale: ApiClient['moodScale'] = () => this.respond('mood/scale', () => this.tracking.moodScale());

  blobStates: ApiClient['blobStates'] = () => this.respond('mood/blob-states', () => this.tracking.blobStates());

  moodSummary: ApiClient['moodSummary'] = () => this.respond('mood/summary', () => this.tracking.moodSummary());

  moodCheckins: ApiClient['moodCheckins'] = (from, to) =>
    this.respond('mood/checkins', () => this.tracking.moodCheckins(from, to));

  checkIn: ApiClient['checkIn'] = (input, key) =>
    this.respond('mood/checkins:create', () => this.once(key, () => this.tracking.checkIn(input)));

  removeCheckin: ApiClient['removeCheckin'] = (id) =>
    this.respond('mood/checkins/{id}:delete', () => this.tracking.removeCheckin(id));

  changeWater: ApiClient['changeWater'] = (id, input, key) =>
    this.respond('hydration/entries/{id}:update', () => this.once(key, () => this.tracking.changeWater(id, input)));

  restoreWater: ApiClient['restoreWater'] = (id, key) =>
    this.respond('hydration/entries/{id}/restorations', () => this.once(key, () => this.tracking.restoreWater(id)));

  changeCheckin: ApiClient['changeCheckin'] = (id, input, key) =>
    this.respond('mood/checkins/{id}:update', () => this.once(key, () => this.tracking.changeCheckin(id, input)));

  restoreCheckin: ApiClient['restoreCheckin'] = (id, key) =>
    this.respond('mood/checkins/{id}/restorations', () => this.once(key, () => this.tracking.restoreCheckin(id)));

  changeSleep: ApiClient['changeSleep'] = (id, input, key) =>
    this.respond('sleep/episodes/{id}:update', () => this.once(key, () => this.tracking.sleep.change(id, input)));

  restoreSleep: ApiClient['restoreSleep'] = (id, key) =>
    this.respond('sleep/episodes/{id}/restorations', () => this.once(key, () => this.tracking.sleep.restore(id)));

  changeMeal: ApiClient['changeMeal'] = (id, input, key) =>
    this.respond('meals/{id}:update', () => this.once(key, () => this.tracking.food.change(id, input)));

  restoreMeal: ApiClient['restoreMeal'] = (id, key) =>
    this.respond('meals/{id}/restorations', () => this.once(key, () => this.tracking.food.restore(id)));

  calendar: ApiClient['calendar'] = (domain, month) =>
    this.respond('insights/calendar', () =>
      this.tracking.calendar(domain, month, (date) => {
        const [day] = doseHistory([date]);
        return this.scenario === 'empty' || !day ? [0, 0] : [day.taken, day.scheduled];
      }),
    );

  settings: ApiClient['settings'] = () => this.respond('settings', () => this.tracking.settings());

  saveSettings: ApiClient['saveSettings'] = (input, version) =>
    this.respond('settings:update', () => this.tracking.saveSettings(input, version));

  notificationSettings: ApiClient['notificationSettings'] = () =>
    this.respond('notification-settings', () => this.tracking.notificationSettings());

  saveNotificationSettings: ApiClient['saveNotificationSettings'] = (input, version) =>
    this.respond('notification-settings:update', () => {
      const saved = this.tracking.saveNotificationSettings(input, version);
      this.reminderState.setQuiet(saved.quietHours);
      return saved;
    });

  timeZones: ApiClient['timeZones'] = () => this.respond('time-zones', () => this.tracking.timeZones());

  previewTimeZone: ApiClient['previewTimeZone'] = (timeZone) =>
    this.respond('time-zone-previews', () => this.tracking.previewTimeZone(timeZone));

  consents: ApiClient['consents'] = () => this.respond('consents', () => this.tracking.consents());

  /** A repeated idempotency key answers the first result (MA-HYD-1). */
  private once<T>(key: string, run: () => T): T {
    const replay = this.replies.get(key);
    if (replay !== undefined) return replay as T;
    const result = run();
    this.replies.set(key, result);
    return result;
  }

  medications: ApiClient['medications'] = () =>
    this.respond('medications', () => {
      const due = this.day.dueMedicationIds(this.minute());
      return this.records.map((record) => toSummary(record, due.has(record.medication.id)));
    });

  medication: ApiClient['medication'] = (id) => this.respond('medications/{id}', () => this.find(id).medication);

  medicationOptions: ApiClient['medicationOptions'] = () => this.respond('medication-options', () => MEDICATION_OPTIONS);

  createMedication: ApiClient['createMedication'] = (draft) =>
    this.respond('medications:create', () => {
      this.checked(draft);
      const medication: Medication = {
        ...draft,
        id: `med-new-${this.nextId++}`,
        status: 'active',
        version: 1,
        doseUnitLabel: doseUnitLabel(draft.doseUnit),
      };
      this.records.push({ medication, scheduleSummary: 'No schedule' });
      return medication;
    });

  updateMedication: ApiClient['updateMedication'] = (id, draft, version) =>
    this.respond('medications/{id}:update', () => {
      const record = this.find(id);
      if (record.medication.version !== version) throw new ApiError('version_conflict', 'MOCK-0412');
      this.checked(draft, id);
      record.medication = { ...record.medication, ...draft, version: version + 1, doseUnitLabel: doseUnitLabel(draft.doseUnit) };
      return record.medication;
    });

  scheduleOptions: ApiClient['scheduleOptions'] = () =>
    this.respond('schedule-options', () => ({
      patterns: SCHEDULE_PATTERNS,
      weekdays: WEEKDAYS,
      maxRows: 12,
      today: this.localToday(),
      perTimeDose: true,
    }));

  previewSchedule: ApiClient['previewSchedule'] = (medicationId, draft) =>
    this.respond('schedule-previews', () => this.preview(medicationId, draft));

  createSchedule: ApiClient['createSchedule'] = (medicationId, draft) =>
    this.respond('medications/{id}/schedules:create', () => {
      const record = this.find(medicationId);
      record.scheduleSummary = this.preview(medicationId, draft).summary.replace(/, from .*$/, '');
      const schedule: Schedule = {
        ...draft,
        id: `sch-${this.nextId++}`,
        medicationId,
        status: 'active',
        revision: 1,
        summary: record.scheduleSummary,
      };
      this.storedSchedules.push(schedule);
      return schedule;
    });

  schedules: ApiClient['schedules'] = (medicationId) =>
    this.respond('medications/{id}/schedules', () => this.storedSchedules.filter((s) => s.medicationId === medicationId));

  schedule: ApiClient['schedule'] = (id) => this.respond('schedules/{id}', () => this.findSchedule(id));

  private readonly inventories = new Map<string, InventoryView>();

  /** A plain count: the mock has no schedule walk, so it states the count without a days figure. */
  private inventoryOf(onHand: string, perIntake: string, thresholdDays: number | null, version: number, lastRefill: string | null): InventoryView {
    return {
      onHand,
      perIntake,
      thresholdDays,
      thresholdUnits: null,
      lastRefill,
      daysOfSupply: null,
      coversUntil: null,
      belowThreshold: false,
      countMayBeOff: false,
      summary: `${onHand} by your count.`,
      version,
    };
  }

  inventory: ApiClient['inventory'] = (medicationId) =>
    this.respond('medications/{id}/inventory', () => this.inventories.get(medicationId) ?? null);

  saveInventory: ApiClient['saveInventory'] = (medicationId, input, version) =>
    this.respond('medications/{id}/inventory:save', () => {
      const current = this.inventories.get(medicationId);
      if ((current?.version ?? null) !== version) throw new ApiError('version_conflict', 'MOCK-0412');
      const saved = this.inventoryOf(input.onHand, input.perIntake, input.thresholdDays ?? 7, (version ?? 0) + 1, current?.lastRefill ?? null);
      this.inventories.set(medicationId, saved);
      return saved;
    });

  refill: ApiClient['refill'] = (medicationId, quantity) =>
    this.respond('medications/{id}/refills', () => {
      const current = this.inventories.get(medicationId);
      if (!current) throw new ApiError('not_found', 'MOCK-0404');
      const onHand = String(Number(current.onHand) + Number(quantity));
      const saved = this.inventoryOf(onHand, current.perIntake, current.thresholdDays, current.version + 1, quantity);
      this.inventories.set(medicationId, saved);
      return saved;
    });

  reviseSchedule: ApiClient['reviseSchedule'] = (id, draft, revision) =>
    this.respond('schedules/{id}/revisions', () => {
      const current = this.findSchedule(id);
      if (current.revision !== revision) throw new ApiError('version_conflict', 'MOCK-0412');
      const summary = this.preview(current.medicationId, draft).summary.replace(/, from .*$/, '');
      this.find(current.medicationId).scheduleSummary = summary;
      const revised: Schedule = { ...current, ...draft, revision: revision + 1, summary };
      this.storedSchedules = this.storedSchedules.map((s) => (s.id === id ? revised : s));
      return revised;
    });

  private findSchedule(id: string): Schedule {
    const found = this.storedSchedules.find((s) => s.id === id);
    if (!found) throw new ApiError('not_found', 'MOCK-0404');
    return found;
  }

  /** The cards the person has shared, by kind; tests read it. */
  readonly sharedCards: string[] = [];
  /** Discreet mode as the settings would have it; tests turn it on. */
  discreet = false;

  reportCards: ApiClient['reportCards'] = () =>
    this.respond('report-cards', () => ({
      available: true,
      discreet: this.discreet,
      warning:
        'Pick one fact for a card you can forward. The card shows no name, date, time or medication. Anyone you send this to can keep it.',
      cards: this.tracking.isOn('mood') ? [{ kind: 'share-week-mood', sentence: 'Mood logged on 4 of 7 days' }] : [],
      builder: [
        { card: 'week-glance', title: 'Week at a glance', periods: [{ days: 7, label: '7 days', kind: 'week-glance-7' }] },
        {
          card: 'trends',
          title: 'Trends',
          periods: [
            { days: 30, label: '30 days', kind: 'trends-30' },
            { days: 90, label: '90 days', kind: 'trends-90' },
          ],
        },
      ],
      builderTitle: 'Send a card to your chat',
      builderWarning:
        'These cards show your own figures and the dates they cover. The card goes to your chat with you; anyone you forward it to can keep it.',
    }));

  /** The kinds the person previewed, in order; tests read it. */
  readonly previewedCards: string[] = [];

  previewReportCard: ApiClient['previewReportCard'] = (kind) =>
    this.respond('report-cards/preview', () => {
      this.previewedCards.push(kind);
      const days = kind.split('-').pop() ?? '7';
      const title = kind.startsWith('trends') ? `Trends · last ${days} days` : 'Week at a glance';
      return {
        kind,
        // The eight signature bytes of a PNG stand in for the drawn card.
        png: 'iVBORw0KGgo=',
        altText: `${title}. Water: average 1.6 l a day. Previous ${days} days: average 1.4 l a day.`,
      };
    });

  deliverReportCard: ApiClient['deliverReportCard'] = async (kind, confirmed, key) => {
    await this.respond('report-cards/deliveries', () =>
      this.once(key, () => {
        if (this.discreet && !confirmed) throw new ApiError('validation', 'MOCK-0422', [{ field: 'confirmed', code: 'required' }]);
        this.sharedCards.push(kind);
        return kind;
      }),
    );
  };

  insightsOverview: ApiClient['insightsOverview'] = (rangeDays) =>
    this.respond('insights/overview', () =>
      buildOverview(rangeDays, this.localToday(), this.tracking, this.scenario !== 'empty'),
    );

  insightMonth: ApiClient['insightMonth'] = (month) =>
    this.respond('insights/month', () =>
      buildMonth(
        month,
        this.localToday(),
        this.tracking,
        this.records.map(({ medication }) => ({
          id: medication.id,
          name: medication.name,
          archived: medication.status === 'archived',
        })),
        this.scenario !== 'empty',
      ),
    );

  insightList: ApiClient['insightList'] = () =>
    this.respond('insights/correlations', () => buildInsightList(this.tracking, this.scenario !== 'empty'));

  insightYear: ApiClient['insightYear'] = (year) =>
    this.respond('insights/year', () => {
      if (year !== undefined && year > Number(this.localToday().slice(0, 4))) {
        throw new ApiError('validation', 'MOCK-0422', [{ field: 'year', code: 'in_future' }]);
      }
      return buildYear(year, this.localToday(), this.tracking);
    });

  insightCompare: ApiClient['insightCompare'] = (choice) =>
    this.respond('insights/compare', () => buildCompare(choice, this.localToday(), this.tracking));

  insightRhythm: ApiClient['insightRhythm'] = () =>
    this.respond('insights/rhythm', () => buildRhythm(this.localToday(), this.tracking));

  private preview(medicationId: string, draft: ScheduleDraft) {
    const { doseUnit } = this.find(medicationId).medication;
    const preview = buildPreview(draft, { today: this.localToday(), doseUnit, zoneLabel: ZONE_LABEL });
    if (draft.pattern !== 'as_needed' && preview.days.length === 0) {
      throw new ApiError('validation', 'MOCK-0422', [{ field: 'schedule', code: 'no_occurrences' }]);
    }
    return preview;
  }

  // ---------- exports (MINI_APP S-14) ----------

  exports: ApiClient['exports'] = () =>
    this.respond('exports', () => ({
      items: [...this.exportItems],
      discreet: this.tracking.notificationSettings().discreet,
    }));

  /** The deletion requests the app sent (MA-SET-7): each waits for its confirmation in the chat. */
  deletionRequests: readonly string[] = [];

  requestAccountDeletion: ApiClient['requestAccountDeletion'] = () =>
    this.respond('deletion:account', () => this.deletionSent('account'));

  requestDomainDeletion: ApiClient['requestDomainDeletion'] = (domain) =>
    this.respond('deletion:domain', () => this.deletionSent(domain));

  private deletionSent(target: string): DeletionRequest {
    this.deletionRequests = [...this.deletionRequests, target];
    return { status: 'confirmation_sent', expiresAt: new Date(this.now().getTime() + 600_000).toISOString() };
  }

  exportItem: ApiClient['exportItem'] = (id) => this.respond('exports:item', () => this.findExport(id));

  requestExport: ApiClient['requestExport'] = (request, key) =>
    this.respond('exports:create', () =>
      this.once(key, () => {
        const since = this.now().getTime() - 24 * 3_600_000;
        const recent = this.exportItems.filter((item) => Date.parse(item.createdAt) > since);
        if (recent.length >= 3) throw new ApiError('rate_limited', 'MOCK-0429', [], 3600);
        this.exportRequests = [...this.exportRequests, request];
        const item: ExportItem = {
          id: `export-${this.nextId++}`,
          kind: request.kind,
          state: 'awaiting_confirmation',
          from: request.from,
          to: request.to,
          createdAt: this.now().toISOString(),
        };
        this.exportItems = [item, ...this.exportItems];
        return item;
      }),
    );

  downloadTicket: ApiClient['downloadTicket'] = (id) =>
    this.respond('exports:ticket', () => {
      const item = this.findExport(id);
      if (item.state === 'awaiting_confirmation') throw new ApiError('stepup_pending', 'MOCK-0409');
      if (item.state !== 'ready') throw new ApiError('not_found', 'MOCK-0404');
      return {
        url: `http://localhost/api/v1/downloads/mock-${id}`,
        fileName: item.fileName ?? 'export',
        expiresAt: item.expiresAt ?? '',
      };
    });

  /** The confirming tap in the chat and the worker, in one step: the export is ready for 15 minutes. */
  confirmExport(id: string): void {
    const ready = new Date(this.now().getTime() + 15 * 60_000).toISOString();
    this.exportItems = this.exportItems.map((item) =>
      item.id === id
        ? {
            ...item,
            state: 'ready',
            fileName: item.kind === 'full_zip' ? 'dosegram-export-20261114.zip' : 'dosegram-report-20261114.pdf',
            byteSize: 48_213,
            expiresAt: ready,
          }
        : item,
    );
  }

  // ---------- imports (ROADMAP G10.5, G10.7) ----------

  imports: ApiClient['imports'] = () => this.respond('imports', () => [...this.importState.items]);

  startImport: ApiClient['startImport'] = (source, key) =>
    this.respond('imports:create', () => this.once(key, () => this.importState.start(source)));

  addImportBatch: ApiClient['addImportBatch'] = (id, batch, key) =>
    this.respond('imports:batch', () => this.once(key, () => this.importState.addBatch(id, batch)));

  commitImport: ApiClient['commitImport'] = (id, key) =>
    this.respond('imports:commit', () => this.once(key, () => this.importState.commit(id)));

  removeImport: ApiClient['removeImport'] = (id) => this.respond('imports:remove', () => this.importState.remove(id));

  importTemplateUrl: ApiClient['importTemplateUrl'] = (kind) => `http://localhost/api/v1/import-templates/${kind}`;

  private findExport(id: string): ExportItem {
    const found = this.exportItems.find((item) => item.id === id);
    if (!found) throw new ApiError('not_found', 'MOCK-0404');
    return found;
  }

}
