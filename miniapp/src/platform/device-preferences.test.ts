import { describe, expect, it } from 'vitest';
import { devicePreferences, restoreDevicePreferences, setReduceMotion, setVibration } from './device-preferences';
import { FakeTelegramPort } from './fake';

describe('the switches of this device (MINI_APP 6.6)', () => {
  it('keeps "Vibration" and "Reduce motion" in CloudStorage and marks the root', () => {
    const tg = new FakeTelegramPort();
    const root = document.createElement('html');

    setVibration(tg, root, false);
    setReduceMotion(tg, root, true);

    expect(tg.preferences.values.get('ui_v1_haptics')).toBe('off');
    expect(tg.preferences.values.get('ui_v1_reduce_motion')).toBe('on');
    expect(devicePreferences(root)).toEqual({ vibration: false, reduceMotion: true });
    setReduceMotion(tg, root, false);
    expect(root.dataset.reducedMotion).toBeUndefined();
  });

  it('keeps reduced motion on a LOW device whatever the switch says', () => {
    const tg = new FakeTelegramPort({ performanceClass: 'LOW' });
    const root = document.createElement('html');
    setReduceMotion(tg, root, false);
    expect(root.dataset.reducedMotion).toBe('true');
  });

  it('applies what this device chose at the next launch, and nothing when nothing is stored', async () => {
    const tg = new FakeTelegramPort();
    const root = document.createElement('html');
    await restoreDevicePreferences(tg, root);
    expect(devicePreferences(root)).toEqual({ vibration: true, reduceMotion: false });

    tg.preferences.values.set('ui_v1_haptics', 'off');
    tg.preferences.values.set('ui_v1_reduce_motion', 'on');
    await restoreDevicePreferences(tg, root);
    expect(devicePreferences(root)).toEqual({ vibration: false, reduceMotion: true });
  });
});
