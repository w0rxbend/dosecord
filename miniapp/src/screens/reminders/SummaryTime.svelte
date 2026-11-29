<script lang="ts">
  import type { ReminderKind } from '../../api/types';
  import Field from '../../ui/Field.svelte';
  import { rt } from './copy';
  import { dayAndClockIn } from './time';

  interface Props {
    kind: ReminderKind;
    timeZone: string;
    /** The quiet hours of the day; equal ends are off. */
    quietStart: string;
    quietEnd: string;
    busy: boolean;
    onSave: (at: string) => void;
    onTurnOff: (kind: string) => void;
  }

  let { kind, timeZone, quietStart, quietEnd, busy, onSave, onTurnOff }: Props = $props();

  /** The time a morning summary's preset id names: `report.daily.08` or `report.daily.0745`. */
  function timeOf(presetId: string | undefined): string | undefined {
    const digits = /^report\.daily\.(\d{2})(\d{2})?$/.exec(presetId ?? '');
    return digits ? `${digits[1]}:${digits[2] ?? '00'}` : undefined;
  }

  const minutes = (time: string): number => Number(time.slice(0, 2)) * 60 + Number(time.slice(3, 5));
  const stored = $derived(timeOf(kind.presetId));
  // The time the person types, to the minute (supervisor decision, 2026-11-28): no whole-hour chips.
  let typed = $state<string | undefined>(undefined);
  const at = $derived(typed ?? stored ?? '08:00');
  const inQuiet = $derived.by(() => {
    const [start, end, time] = [minutes(quietStart), minutes(quietEnd), minutes(at)];
    if (start === end) return false;
    return start < end ? time >= start && time < end : time >= start || time < end;
  });
  const valid = $derived(/^\d{2}:\d{2}$/.test(at) && !inQuiet);
</script>

<fieldset class="section">
  <legend class="section-title">
    {kind.name}: {kind.presetName ?? rt.off}
    {#if kind.nextAt}<span class="muted"> · {rt.next(dayAndClockIn(timeZone, kind.nextAt))}</span>{/if}
  </legend>
  <div class="section-body pad">
    <Field id="summary-time" label={rt.summaryTime} error={inQuiet ? rt.inQuietHours : undefined}>
      {#snippet children(attributes)}
        <input {...attributes} class="input numeric" type="time" step="60" value={at} disabled={busy} oninput={(event) => (typed = event.currentTarget.value)} />
      {/snippet}
    </Field>
    <p class="muted">{rt.summaryHelp}</p>
    <div class="row">
      <button class="btn btn-filled" type="button" disabled={busy || !valid || at === stored} onclick={() => onSave(at)}>
        {stored ? rt.saveTime : rt.turnOn}
      </button>
      {#if kind.presetId}
        <button class="btn btn-tinted" type="button" disabled={busy} onclick={() => onTurnOff(kind.kind)}>{rt.turnOff}</button>
      {/if}
    </div>
  </div>
</fieldset>

<style>
  .section-body {
    display: grid;
    gap: var(--dg-space-3);
  }

  .row {
    display: flex;
    flex-wrap: wrap;
    gap: var(--dg-space-3);
  }
</style>
