<script lang="ts">
  import { untrack } from 'svelte';
  import { ApiError, type FieldError } from '../../api/client';
  import type { LocalDate, Occurrence } from '../../api/types';
  import { useApp } from '../../app/context';
  import { localInstant } from '../../forms/instant';
  import { t as en } from '../../i18n/index.svelte';
  import Field from '../../ui/Field.svelte';
  import { editCopy } from './copy';
  import { correct, errorOf } from './edits';

  interface Props {
    occurrence: Occurrence;
    /** The local day of the dose; the time field is a time of that day. */
    date: LocalDate;
    /** On a day that is not today the sheet has no answer buttons; a dose without a record can still be skipped. */
    offerSkip: boolean;
    onCorrected: (occurrence: Occurrence) => void;
  }

  let { occurrence, date, offerSkip, onCorrected }: Props = $props();
  const app = useApp();
  const initial = untrack(() => occurrence);
  const wasTaken = initial.state === 'taken' || initial.state === 'taken_late';
  // A recorded taken time is the person's own; any other dose starts empty, and the server never fills it in (R-INT-7).
  let time = $state(wasTaken ? (initial.resolvedTime ?? '') : '');
  let busy = $state(false);
  let errors = $state<readonly FieldError[]>([]);

  /** One answer through the chat's use case; a refusal by the dose rules is shown on the time field. */
  async function answer(action: Parameters<typeof app.api.actOnOccurrence>[1], key: string) {
    const result = await app.api.actOnOccurrence(initial.id, action, key);
    if (result.refusal) throw new ApiError('validation', undefined, [{ field: 'effectiveAt', code: result.refusal }]);
    onCorrected(result.occurrence);
    return result;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    if (time === '') {
      errors = [{ field: 'effectiveAt', code: 'required' }];
      return;
    }
    busy = true;
    const previous = wasTaken && initial.resolvedTime ? localInstant(date, initial.resolvedTime) : undefined;
    errors = await correct(
      app,
      {
        run: (key) => answer({ kind: 'corrected', effectiveAt: localInstant(date, time) }, key),
        // Only a taken time can be put back; a skipped or unconfirmed dose made taken has no way back (ADR-012).
        undo: previous === undefined ? undefined : (_, key) => answer({ kind: 'corrected', effectiveAt: previous }, key),
        done: editCopy.correctedTo(time),
        undone: editCopy.undone,
      },
      () => {},
    );
    busy = false;
  }

  async function skip(): Promise<void> {
    busy = true;
    errors = await correct(app, { run: (key) => answer({ kind: 'skipped' }, key), done: en.today.markedSkipped, undone: '' }, () => {});
    busy = false;
  }

  const messages = $derived({
    required: editCopy.timeRequired,
    too_early: editCopy.tooEarly,
    invalid_time: en.fieldErrors.in_future ?? '',
  });
</script>

<form onsubmit={submit} novalidate>
  <Field id="dose-taken-at" label={editCopy.takenAt} help={editCopy.takenAtHelp} error={errorOf(errors, 'effectiveAt', messages)}>
    {#snippet children(attributes)}<input {...attributes} class="input numeric" type="time" bind:value={time} />{/snippet}
  </Field>
  <div class="btn-row">
    <button type="button" class="btn btn-tinted numeric" onclick={() => (time = initial.scheduledTime)}>
      {editCopy.atScheduled(initial.scheduledTime)}
    </button>
    <button type="submit" class="btn btn-filled" disabled={busy}>{editCopy.saveTime}</button>
    {#if offerSkip && (initial.state === 'missed' || initial.state === 'unknown')}
      <button type="button" class="btn btn-tinted" disabled={busy} onclick={() => void skip()}>{en.todaySheet.changeSkipped}</button>
    {/if}
  </div>
</form>
