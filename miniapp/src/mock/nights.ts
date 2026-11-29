// The last 30 nights of the mock, for development and the component tests. The sentences follow the server's
// (core/src/dosegram/core/domain/copy/NightsCopy.scala), but the server stays the authority.
import type { LocalDate, SleepEpisode, SleepNightSpan, SleepNights, SleepNightsDay } from '../api/types';
import { formatDate, toTime } from './dates';
import { lastDays } from './scenes';

const DAYS = 30;
const GATE = 14;
const DAY_MINUTES = 24 * 60;
/** The axis starts at 18:00 of the evening before a sleep day. */
const AXIS_START = 18 * 60;

const duration = (minutes: number): string =>
  minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${String(minutes % 60).padStart(2, '0')} min`;
const plural = (count: number, noun: string): string => `${count} ${count === 1 ? noun : `${noun}s`}`;
const minuteOf = (time: string): number => Number(time.slice(0, 2)) * 60 + Number(time.slice(3, 5));
const clamp = (minute: number): number => Math.min(DAY_MINUTES, Math.max(0, minute));

function span(episode: SleepEpisode): SleepNightSpan {
  const wake = minuteOf(episode.wakeTime);
  const onsetSameDay = episode.onsetAt.slice(0, 10) === episode.date;
  const onset = minuteOf(episode.bedtime) - (onsetSameDay ? 0 : DAY_MINUTES);
  return {
    bedtime: episode.bedtime,
    wakeTime: episode.wakeTime,
    minutes: episode.minutes,
    duration: episode.duration,
    from: clamp(onset + DAY_MINUTES - AXIS_START),
    to: clamp(wake + DAY_MINUTES - AXIS_START),
  };
}

/** The circular median of clock minutes: the observed time nearest, around the clock, to all the others. */
function circularMedian(minutes: readonly number[]): number {
  const distance = (a: number, b: number) => Math.min(Math.abs(a - b), DAY_MINUTES - Math.abs(a - b));
  const total = (candidate: number) => minutes.reduce((sum, other) => sum + distance(candidate, other), 0);
  return [...minutes].sort((a, b) => total(a) - total(b) || a - b)[0]!;
}

function circularSpread(minutes: readonly number[]): number {
  const angles = minutes.map((minute) => (2 * Math.PI * minute) / DAY_MINUTES);
  const c = angles.reduce((sum, angle) => sum + Math.cos(angle), 0) / angles.length;
  const s = angles.reduce((sum, angle) => sum + Math.sin(angle), 0) / angles.length;
  const r = Math.min(1, Math.hypot(c, s));
  return Math.round((Math.sqrt(-2 * Math.log(r)) * DAY_MINUTES) / (2 * Math.PI));
}

function dayLine(day: SleepNightsDay): string {
  const night = day.night ? `${day.night.bedtime} to ${day.night.wakeTime}, ${day.night.duration}` : 'no night logged';
  const naps = day.naps.length === 0 ? [] : [`${day.naps.length === 1 ? 'nap' : 'naps'} ${day.naps.map((nap) => nap.duration).join(', ')}`];
  return `${day.label}: ${[night, ...naps].join(' · ')}`;
}

/** The 30 sleep days ending `today`, from the episodes of those days. */
export function buildNights(today: LocalDate, episodes: readonly SleepEpisode[]): SleepNights {
  const days = lastDays(today, DAYS).map((date): SleepNightsDay => {
    const own = episodes.filter((episode) => episode.date === date);
    const night = own.filter((episode) => episode.kind === 'night').at(-1);
    const label = formatDate(date, { weekday: 'short', day: 'numeric', month: 'short' }).replace(',', '');
    const day = { date, label, text: '', night: night && span(night), naps: own.filter((e) => e.kind === 'nap').map(span) };
    return { ...day, text: dayLine(day) };
  });
  const nights = days.flatMap((day) => (day.night ? [day.night] : []));
  const naps = days.reduce((sum, day) => sum + day.naps.length, 0);
  const average = nights.length >= 10 ? [`average ${duration(Math.round(nights.reduce((sum, n) => sum + n.minutes, 0) / nights.length))}`] : [];
  const summary =
    nights.length === 0
      ? ['no night logged']
      : [`${plural(nights.length, 'night')} logged`, ...average, 'your records', `${nights.length} of ${DAYS} days have data`];
  const bedtimes = nights.map((night) => minuteOf(night.bedtime));
  const wakes = nights.map((night) => minuteOf(night.wakeTime));
  const usual =
    nights.length >= GATE
      ? {
          bedtime: toTime(circularMedian(bedtimes)),
          bedtimeMinute: circularMedian(bedtimes),
          bedtimeSpreadMinutes: circularSpread(bedtimes),
          wakeTime: toTime(circularMedian(wakes)),
          wakeMinute: circularMedian(wakes),
          wakeSpreadMinutes: circularSpread(wakes),
        }
      : undefined;
  const usualText = usual
    ? `Usual bedtime ${usual.bedtime}, varied by about ${duration(usual.bedtimeSpreadMinutes)} · usual wake time ${usual.wakeTime}, varied by about ${duration(usual.wakeSpreadMinutes)}`
    : `Usual times show from ${GATE} nights; ${plural(GATE - nights.length, 'more night')} needed.`;
  const head = `Sleep, last 30 nights · ${formatDate(days[0]!.date, { day: 'numeric', month: 'short' })} to ${formatDate(today, { day: 'numeric', month: 'short' })} · Europe/Kyiv`;
  const text = [...summary, ...(naps > 0 ? [plural(naps, 'nap')] : [])].join(' · ');
  const hasRecords = nights.length > 0 || naps > 0;
  const recent = [...days].reverse().slice(0, 7).map((day) => day.text);
  return {
    nightsRecorded: nights.length,
    naps,
    summary: text.charAt(0).toUpperCase() + text.slice(1),
    usualText,
    usual,
    days,
    lines: hasRecords ? [head, text, usualText, 'Last 7 nights:', ...recent] : [head, 'No night logged in the last 30 nights.'],
    notice: hasRecords ? undefined : 'No night logged in the last 30 nights.',
  };
}
