<script lang="ts">
  import { useApp } from '../../app/context';
  import { t as en } from '../../i18n/index.svelte';
  import { devicePreferences, motionReducedByDevice, setReduceMotion, setVibration } from '../../platform/device-preferences';

  interface Props {
    /** Told whenever reduced motion applies or stops applying, by the switch or by the device. */
    onReducedMotion: (reduced: boolean) => void;
  }

  let { onReducedMotion }: Props = $props();
  const { tg } = useApp();
  const root = document.documentElement;
  // "Vibration" and "Reduce motion" are this device's, kept by Telegram (MINI_APP 6.6). Reduced motion the system or a
  // LOW device asks for cannot be lifted here (MA-DS-5).
  const byDevice = motionReducedByDevice(tg.performanceClass);
  let device = $state(devicePreferences(root));
  $effect(() => onReducedMotion(byDevice || device.reduceMotion));

  function changeVibration(on: boolean): void {
    setVibration(tg, root, on);
    device = devicePreferences(root);
    tg.haptic('selection');
  }

  function changeReduceMotion(on: boolean): void {
    setReduceMotion(tg, root, on);
    device = devicePreferences(root);
  }
</script>

<section class="section" aria-labelledby="set-device">
  <h2 class="section-title" id="set-device">{en.settings.device}</h2>
  <div class="section-body">
    <label class="toggle">
      <span class="text"><span>{en.settings.vibration}</span><span class="muted">{en.settings.vibrationHelp}</span></span>
      <input type="checkbox" role="switch" checked={device.vibration} onchange={(event) => changeVibration(event.currentTarget.checked)} />
    </label>
    <label class="toggle">
      <span class="text">
        <span>{en.settings.reduceMotion}</span>
        <span class="muted">{byDevice ? en.settings.reduceMotionDevice : en.settings.reduceMotionHelp}</span>
      </span>
      <input
        type="checkbox"
        role="switch"
        checked={byDevice || device.reduceMotion}
        disabled={byDevice}
        onchange={(event) => changeReduceMotion(event.currentTarget.checked)}
      />
    </label>
  </div>
  <p class="note">{en.settings.deviceHelp}</p>
</section>

<style>
  .toggle {
    display: flex;
    align-items: center;
    gap: var(--dg-space-3);
    min-block-size: var(--dg-row-two-line);
    padding: var(--dg-space-2) var(--dg-space-4);
  }

  .text {
    display: grid;
    flex: 1;
  }
</style>
