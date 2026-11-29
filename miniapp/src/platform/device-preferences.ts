// "Vibration" and "Reduce motion" of S-15 (MINI_APP 6.3, 6.6, MA-DS-5): kept per device in Telegram's CloudStorage,
// never on the server, and applied as marks on the document root that the haptics of the port and the motion rules read.
// Loaded lazily, by the settings screen and after launch, so the initial bundle does not carry it (MINI_APP 10.2).
import type { PerformanceClass, TelegramPort } from './port';

const HAPTICS = 'ui_v1_haptics';
const REDUCE_MOTION = 'ui_v1_reduce_motion';

export interface DevicePreferences {
  readonly vibration: boolean;
  readonly reduceMotion: boolean;
}

/** Reduced motion that no switch can lift: the system asks for it, or the device is of performance class LOW. */
export function motionReducedByDevice(performanceClass: PerformanceClass): boolean {
  if (performanceClass === 'LOW') return true;
  return typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

/** The two switches as the document root holds them now. */
export function devicePreferences(root: HTMLElement): DevicePreferences {
  return { vibration: root.dataset.haptics !== 'off', reduceMotion: root.dataset.reducedMotion === 'true' };
}

export function setVibration(tg: TelegramPort, root: HTMLElement, on: boolean): void {
  root.dataset.haptics = on ? 'on' : 'off';
  tg.preferences.set(HAPTICS, on ? 'on' : 'off');
}

export function setReduceMotion(tg: TelegramPort, root: HTMLElement, on: boolean): void {
  if (on || motionReducedByDevice(tg.performanceClass)) root.dataset.reducedMotion = 'true';
  else delete root.dataset.reducedMotion;
  tg.preferences.set(REDUCE_MOTION, on ? 'on' : 'off');
}

/** Applies what this device chose before; a missing or slow value leaves the defaults (MA-STORE-2). */
export async function restoreDevicePreferences(tg: TelegramPort, root: HTMLElement): Promise<void> {
  const [haptics, motion] = await Promise.all([tg.preferences.get(HAPTICS), tg.preferences.get(REDUCE_MOTION)]);
  if (haptics === 'off') root.dataset.haptics = 'off';
  if (motion === 'on') root.dataset.reducedMotion = 'true';
}
