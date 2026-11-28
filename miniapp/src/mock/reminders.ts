// The reminders of the in-memory backend (ADR-023): the hub, the presets, the day profile, the pause and
// tomorrow's timeline. The kinds and preset names are the server's (PromptCopy); the server computes the real times.
import { ApiError } from '../api/client';
import type {
  DayProfile,
  DayProfileInput,
  PromptPreset,
  ReminderKind,
  ReminderPresets,
  Reminders,
  ReminderTimeline,
  WaterInterval,
} from '../api/types';

const KINDS: readonly (readonly [string, string])[] = [
  ['water', 'Water'],
  ['mood', 'Mood'],
  ['sleep_bedtime', 'Bedtime'],
  ['sleep_morning', 'Morning'],
  ['meal', 'Meals'],
  ['report_weekly', 'Weekly summary'],
  ['report_monthly', 'Monthly summary'],
  ['report_daily', 'Morning summary'],
];

const PRESETS: readonly PromptPreset[] = [
  { id: 'water.work_hours_30', kind: 'water', name: 'Work hours, every 30 min', available: true, preview: ['2026-11-17T07:30:00Z', '2026-11-17T08:00:00Z'] },
  { id: 'water.hourly', kind: 'water', name: 'Every hour, 08:00–21:00', available: true, preview: ['2026-11-17T07:00:00Z'] },
  { id: 'water.gentle', kind: 'water', name: 'Gentle: 4 at meal times', available: true, preview: ['2026-11-17T05:30:00Z'] },
  { id: 'mood.evening', kind: 'mood', name: 'Once in the evening', available: true, preview: ['2026-11-17T18:00:00Z'] },
  { id: 'sleep.bedtime', kind: 'sleep_bedtime', name: '30 min before bedtime', available: true, preview: ['2026-11-17T20:30:00Z'] },
  { id: 'sleep.morning', kind: 'sleep_morning', name: 'At wake time', available: true, preview: ['2026-11-17T05:00:00Z'] },
  { id: 'meal.anchors', kind: 'meal', name: 'If a meal is not logged', available: true, preview: ['2026-11-17T06:00:00Z', '2026-11-17T11:00:00Z'] },
  { id: 'report.weekly', kind: 'report_weekly', name: 'Monday at 09:00', available: true, preview: ['2026-11-23T07:00:00Z'] },
  { id: 'report.monthly', kind: 'report_monthly', name: 'On the 1st', available: true, preview: ['2026-12-01T08:00:00Z'] },
  { id: 'report.daily.08', kind: 'report_daily', name: 'Every day at 08:00', available: true, preview: ['2026-11-17T06:00:00Z'] },
];

interface Plan {
  readonly presetId: string;
  readonly name: string;
  readonly nextAt: string;
}

const minutes = (time: string): number => Number(time.slice(0, 2)) * 60 + Number(time.slice(3, 5));

export class MockReminders {
  /** `daySaved` false is an account whose day profile is still the product's default. */
  constructor(daySaved = true) {
    this.day = { ...this.day, saved: daySaved };
  }

  private plans = new Map<string, Plan>();
  private pausedUntil: string | undefined;
  private day: DayProfile = {
    version: 1,
    wake: '07:00',
    breakfast: '08:00',
    lunch: '13:00',
    dinner: '19:00',
    bedtime: '23:00',
    workDays: [1, 2, 3, 4, 5],
    workStart: '09:00',
    workEnd: '18:00',
    quietStart: '22:00',
    quietEnd: '07:00',
  };

  view(): Reminders {
    const kinds: ReminderKind[] = KINDS.map(([kind, name]) => {
      const plan = this.plans.get(kind);
      return plan ? { kind, name, available: true, presetId: plan.presetId, presetName: plan.name, nextAt: plan.nextAt } : { kind, name, available: true };
    });
    return { timeZone: 'Europe/Kyiv', kinds, medicationSchedules: 2, day: this.day, pausedUntil: this.pausedUntil };
  }

  presets(): ReminderPresets {
    return { prompts: PRESETS };
  }

  turnOn(presetId: string): Reminders {
    const preset = PRESETS.find((candidate) => candidate.id === presetId && candidate.available);
    if (!preset) throw new ApiError('validation', 'MOCK-0422', [{ field: 'presetId', code: 'unavailable' }]);
    this.plans.set(preset.kind, { presetId: preset.id, name: preset.name, nextAt: preset.preview[0] ?? '2026-11-17T06:00:00Z' });
    return this.view();
  }

  /** As the server: any minute, refused inside the quiet hours. Kyiv is UTC+2 in November. */
  turnOnMorningSummary(at: string): Reminders {
    if (this.inQuiet(at)) throw new ApiError('validation', 'MOCK-0422', [{ field: 'at', code: 'in_quiet_hours' }]);
    const utc = (minutes(at) - 120 + 1440) % 1440;
    const nextAt = `2026-11-17T${String(Math.floor(utc / 60)).padStart(2, '0')}:${String(utc % 60).padStart(2, '0')}:00Z`;
    const id = at.endsWith(':00') ? `report.daily.${at.slice(0, 2)}` : `report.daily.${at.replace(':', '')}`;
    this.plans.set('report_daily', { presetId: id, name: `Every day at ${at}`, nextAt });
    return this.view();
  }

  turnOnWaterInterval(plan: WaterInterval): Reminders {
    if (plan.everyMinutes < 30 || plan.everyMinutes > 720) {
      throw new ApiError('validation', 'MOCK-0422', [{ field: 'everyMinutes', code: 'out_of_range' }]);
    }
    this.plans.set('water', { presetId: 'water.custom', name: 'Custom interval', nextAt: '2026-11-17T07:00:00Z' });
    return this.view();
  }

  turnOff(kind: string): Reminders {
    this.plans.delete(kind);
    return this.view();
  }

  pause(hours: number): Reminders {
    this.pausedUntil = hours > 0 ? '2026-11-16T12:00:00Z' : undefined;
    return this.view();
  }

  saveDay(input: DayProfileInput, version: number): DayProfile {
    if (version !== this.day.version) throw new ApiError('version_conflict', 'MOCK-0412');
    if (input.workStart >= input.workEnd) throw new ApiError('validation', 'MOCK-0422', [{ field: 'workStart', code: 'order' }]);
    this.day = { ...input, version: this.day.version + 1, saved: true };
    return this.day;
  }

  /** Quiet hours as the settings page saves them; off is equal ends, as the server stores it. */
  setQuiet(quiet: { start: string; end: string } | undefined): void {
    this.day = { ...this.day, quietStart: quiet?.start ?? '00:00', quietEnd: quiet?.end ?? '00:00', version: this.day.version + 1 };
  }

  timeline(): ReminderTimeline {
    const entries = [...this.plans.entries()].map(([kind, plan]) => ({ at: plan.nextAt, kind, name: plan.name }));
    return { date: '2026-11-17', entries: [...entries, { at: '2026-11-17T06:00:00Z', kind: 'medication', name: 'Medication' }] };
  }

  private inQuiet(at: string): boolean {
    const [from, to, time] = [minutes(this.day.quietStart), minutes(this.day.quietEnd), minutes(at)];
    if (from === to) return false;
    return from < to ? time >= from && time < to : time >= from || time < to;
  }
}
