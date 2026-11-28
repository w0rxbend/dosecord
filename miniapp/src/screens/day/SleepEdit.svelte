<script lang="ts">
  import { untrack } from 'svelte';
  import type { FieldError } from '../../api/client';
  import type { SleepEpisode } from '../../api/types';
  import { useApp } from '../../app/context';
  import { localInstant } from '../../forms/instant';
  import { t as en } from '../../i18n/index.svelte';
  import Field from '../../ui/Field.svelte';
  import { editCopy } from './copy';
  import { correct, errorOf, wallClockOf } from './edits';

  let { episode, onChanged }: { episode: SleepEpisode; onChanged: () => void } = $props();
  const app = useApp();
  // The night sheet's fields (MINI_APP 7.10), filled from the episode; the server checks every rule again.
  const initial = untrack(() => episode);
  const onset = wallClockOf(initial.onsetAt);
  const wake = wallClockOf(initial.wakeAt);
  let onsetDate = $state(onset.date);
  let onsetTime = $state(onset.time);
  let wakeDate = $state(wake.date);
  let wakeTime = $state(wake.time);
  let busy = $state(false);
  let errors = $state<readonly FieldError[]>([]);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    busy = true;
    const times = { onsetAt: localInstant(onsetDate, onsetTime), wakeAt: localInstant(wakeDate, wakeTime) };
    errors = await correct(
      app,
      {
        run: (key) => app.api.changeSleep(initial.id, times, key),
        undo: (changed, key) => app.api.changeSleep(changed.id, { onsetAt: initial.onsetAt, wakeAt: initial.wakeAt }, key),
        done: editCopy.changed,
        undone: editCopy.undone,
      },
      onChanged,
    );
    busy = false;
  }
</script>

<form class="form" onsubmit={submit} novalidate aria-label={editCopy.sleep}>
  <div class="pair">
    <Field id="edit-sleep-onset-date" label={en.sleep.date(en.sleep.fellAsleep)} error={errorOf(errors, 'onsetAt')}>
      {#snippet children(attributes)}<input {...attributes} class="input numeric" type="date" bind:value={onsetDate} />{/snippet}
    </Field>
    <Field id="edit-sleep-onset-time" label={en.sleep.time(en.sleep.fellAsleep)}>
      {#snippet children(attributes)}<input {...attributes} class="input numeric" type="time" bind:value={onsetTime} />{/snippet}
    </Field>
  </div>
  <div class="pair">
    <Field id="edit-sleep-wake-date" label={en.sleep.date(en.sleep.wokeUp)} error={errorOf(errors, 'wakeAt')}>
      {#snippet children(attributes)}<input {...attributes} class="input numeric" type="date" bind:value={wakeDate} />{/snippet}
    </Field>
    <Field id="edit-sleep-wake-time" label={en.sleep.time(en.sleep.wokeUp)}>
      {#snippet children(attributes)}<input {...attributes} class="input numeric" type="time" bind:value={wakeTime} />{/snippet}
    </Field>
  </div>
  <button type="submit" class="btn btn-filled" disabled={busy}>{editCopy.save}</button>
</form>

<style>
  .form {
    display: grid;
    gap: var(--dg-space-3);
    justify-items: start;
  }

  .pair {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(8rem, 1fr));
    gap: var(--dg-space-3);
    inline-size: 100%;
  }
</style>
