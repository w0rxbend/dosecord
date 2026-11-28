<script lang="ts">
  import { untrack } from 'svelte';
  import type { FieldError } from '../../api/client';
  import type { MoodCheckin, MoodStop } from '../../api/types';
  import { useApp } from '../../app/context';
  import Field from '../../ui/Field.svelte';
  import { editCopy } from './copy';
  import { correct, errorOf } from './edits';

  let { checkin, onChanged }: { checkin: MoodCheckin; onChanged: () => void } = $props();
  const app = useApp();
  const initial = untrack(() => checkin);
  let valence = $state(initial.valence);
  let note = $state(initial.note ?? '');
  let stops = $state<readonly MoodStop[]>([]);
  let busy = $state(false);
  let errors = $state<readonly FieldError[]>([]);

  // The words of each step come from the server's scale, as on the check-in screen (MINI_APP 7.9).
  $effect(() => {
    void app.api.moodScale().then(
      (scale) => (stops = scale.valence),
      () => (stops = []),
    );
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    busy = true;
    errors = await correct(
      app,
      {
        run: (key) => app.api.changeCheckin(initial.id, { valence, note }, key),
        undo: (changed, key) => app.api.changeCheckin(changed.checkin.id, { valence: initial.valence, note: initial.note }, key),
        done: editCopy.changed,
        undone: editCopy.undone,
      },
      onChanged,
    );
    busy = false;
  }
</script>

<form class="form" onsubmit={submit} novalidate aria-label={editCopy.mood}>
  <fieldset class="steps">
    <legend>{editCopy.valence}</legend>
    {#each stops as stop (stop.step)}
      <label class="step"><input type="radio" name="edit-valence" value={stop.step} bind:group={valence} /> {stop.label}</label>
    {/each}
  </fieldset>
  <Field id="edit-mood-note" label={editCopy.note} optional help={editCopy.noteHelp} error={errorOf(errors, 'note', { text_too_long: editCopy.noteTooLong })}>
    {#snippet children(attributes)}
      <textarea {...attributes} class="input" rows="3" maxlength="500" bind:value={note}></textarea>
    {/snippet}
  </Field>
  <button type="submit" class="btn btn-filled" disabled={busy}>{editCopy.save}</button>
</form>

<style>
  .form {
    display: grid;
    gap: var(--dg-space-3);
    justify-items: start;
  }

  .form :global(.field) {
    inline-size: 100%;
  }

  .steps {
    display: grid;
    border: 0;
    padding: 0;
    margin: 0;
  }

  .step {
    display: flex;
    align-items: center;
    gap: var(--dg-space-2);
    min-block-size: var(--dg-target);
  }
</style>
