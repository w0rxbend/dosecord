<script lang="ts">
  import type { PromptPreset, ReminderKind, WaterInterval } from '../../api/types';
  import Field from '../../ui/Field.svelte';
  import { rt } from './copy';
  import { dayAndClockIn } from './time';

  interface Props {
    kind: ReminderKind;
    presets: readonly PromptPreset[];
    timeZone: string;
    busy: boolean;
    onTurnOn: (presetId: string) => void;
    onTurnOff: (kind: string) => void;
    /** Offers the custom interval of the water plan when present (BOT_UX `/reminders water every 45 09:00-18:00`). */
    onTurnOnInterval?: (plan: WaterInterval) => void;
  }

  const CUSTOM = 'custom';
  let { kind, presets, timeZone, busy, onTurnOn, onTurnOff, onTurnOnInterval }: Props = $props();
  // Nothing is preselected: the preview shows after a choice, and only "Turn on" saves (ADR-023).
  let chosen = $state<string | undefined>(undefined);
  const preview = $derived(presets.find((preset) => preset.id === chosen));
  let every = $state(60);
  let from = $state('09:00');
  let until = $state('18:00');
  const intervalValid = $derived(Number.isInteger(every) && every >= 30 && every <= 720 && from < until);
</script>

<fieldset class="section">
  <legend class="section-title">
    {kind.name}: {kind.presetName ?? rt.off}
    {#if kind.nextAt}<span class="muted"> · {rt.next(dayAndClockIn(timeZone, kind.nextAt))}</span>{/if}
  </legend>
  <div class="section-body pad">
    <div class="chips">
      {#each presets as preset (preset.id)}
        <label class="chip">
          <input type="radio" name={`preset-${kind.kind}`} value={preset.id} bind:group={chosen} disabled={busy} />
          <span>{preset.name}</span>
        </label>
      {/each}
      {#if onTurnOnInterval}
        <label class="chip">
          <input type="radio" name={`preset-${kind.kind}`} value={CUSTOM} bind:group={chosen} disabled={busy} />
          <span>{rt.custom}</span>
        </label>
      {/if}
    </div>
    {#if preview}
      <p class="muted" role="status">
        {preview.preview.length > 0
          ? rt.preview(preview.preview.map((at) => dayAndClockIn(timeZone, at)).join(', '))
          : rt.noPreview}
      </p>
      <button class="btn btn-filled" type="button" disabled={busy} onclick={() => onTurnOn(preview.id)}>{rt.turnOn}</button>
    {:else if chosen === CUSTOM && onTurnOnInterval}
      <div class="interval">
        <Field id={`${kind.kind}-every`} label={rt.everyMinutes}>
          {#snippet children(attributes)}
            <input {...attributes} class="input numeric" type="number" min="30" max="720" step="5" bind:value={every} disabled={busy} />
          {/snippet}
        </Field>
        <Field id={`${kind.kind}-from`} label={rt.from}>
          {#snippet children(attributes)}
            <input {...attributes} class="input numeric" type="time" bind:value={from} disabled={busy} />
          {/snippet}
        </Field>
        <Field id={`${kind.kind}-until`} label={rt.until}>
          {#snippet children(attributes)}
            <input {...attributes} class="input numeric" type="time" bind:value={until} disabled={busy} />
          {/snippet}
        </Field>
      </div>
      <p class="muted">{rt.customHelp}</p>
      <button
        class="btn btn-filled"
        type="button"
        disabled={busy || !intervalValid}
        onclick={() => onTurnOnInterval({ everyMinutes: every, from, until })}>{rt.turnOn}</button
      >
    {/if}
    {#if kind.presetId}
      <button class="btn btn-tinted" type="button" disabled={busy} onclick={() => onTurnOff(kind.kind)}>{rt.turnOff}</button>
    {/if}
  </div>
</fieldset>

<style>
  .section-body {
    display: grid;
    gap: var(--dg-space-3);
  }

  .interval {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: var(--dg-space-3);
  }
</style>
