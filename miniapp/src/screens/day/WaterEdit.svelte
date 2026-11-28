<script lang="ts">
  import { untrack } from 'svelte';
  import type { FieldError } from '../../api/client';
  import type { WaterEntry } from '../../api/types';
  import { useApp } from '../../app/context';
  import { localInstant } from '../../forms/instant';
  import Field from '../../ui/Field.svelte';
  import { editCopy } from './copy';
  import { correct, errorOf } from './edits';

  let { entry, onChanged }: { entry: WaterEntry; onChanged: () => void } = $props();
  const app = useApp();
  // The sheet starts from the entry it was opened with and is the person's from then on.
  const initial = untrack(() => entry);
  let amount = $state<number | null>(initial.amountMl);
  let time = $state(initial.time);
  let busy = $state(false);
  let errors = $state<readonly FieldError[]>([]);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    busy = true;
    const before = { amountMl: initial.amountMl, occurredAt: localInstant(initial.date, initial.time) };
    errors = await correct(
      app,
      {
        run: (key) => app.api.changeWater(initial.id, { amountMl: amount ?? 0, occurredAt: localInstant(initial.date, time) }, key),
        undo: (changed, key) => app.api.changeWater(changed.entry.id, before, key),
        done: editCopy.changed,
        undone: editCopy.undone,
      },
      onChanged,
    );
    busy = false;
  }
</script>

<form class="form" onsubmit={submit} novalidate aria-label={editCopy.water}>
  <Field id="edit-water-amount" label={editCopy.amount} error={errorOf(errors, 'amountMl')}>
    {#snippet children(attributes)}
      <input {...attributes} class="input numeric" type="number" inputmode="numeric" min="1" max="5000" bind:value={amount} />
    {/snippet}
  </Field>
  <Field id="edit-water-time" label={editCopy.time} error={errorOf(errors, 'occurredAt')}>
    {#snippet children(attributes)}<input {...attributes} class="input numeric" type="time" bind:value={time} />{/snippet}
  </Field>
  <button type="submit" class="btn btn-filled" disabled={busy}>{editCopy.save}</button>
</form>

<style>
  .form {
    display: grid;
    gap: var(--dg-space-3);
    justify-items: start;
  }
</style>
