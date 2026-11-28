<script lang="ts">
  import type { LocalDate, Occurrence, OccurrenceAction } from '../../api/types';
  import { doseStatusText, t as en } from '../../i18n/index.svelte';

  interface Props {
    occurrence: Occurrence;
    /** Absent on a read-only day: the sheet shows the record and no corrections. */
    onAction?: (occurrence: Occurrence, action: OccurrenceAction) => void;
    /** A resolved dose's taken time is corrected in a sheet loaded on demand (MINI_APP S-13, R-INT-7). */
    onCorrected?: (occurrence: Occurrence) => void;
    date?: LocalDate;
    onClose: () => void;
  }

  let { occurrence, onAction, onCorrected, date, onClose }: Props = $props();
  const correction = () => import('../day');

  const openForAnswer = $derived(occurrence.state === 'due' || occurrence.state === 'pending' || occurrence.state === 'snoozed');
  const record = $derived(recordedAction(occurrence));
  const showSafety = $derived(onAction !== undefined && (occurrence.state === 'missed' || occurrence.state === 'unknown'));

  function recordedAction(current: Occurrence): { time: string; action: string } | undefined {
    const copy = en.todaySheet;
    switch (current.state) {
      case 'taken':
        return current.resolvedTime === undefined ? undefined : { time: current.resolvedTime, action: copy.taken };
      case 'taken_late':
        return current.resolvedTime === undefined ? undefined : { time: current.resolvedTime, action: copy.takenLate };
      case 'snoozed':
        return current.snoozedUntil === undefined ? undefined : { time: current.snoozedUntil, action: copy.snoozed };
      case 'skipped':
        return { time: current.scheduledTime, action: copy.skipped };
      case 'missed':
        return { time: current.scheduledTime, action: copy.missed };
      case 'unknown':
        return { time: current.scheduledTime, action: copy.unknown };
      default:
        return undefined;
    }
  }

  function correct(action: OccurrenceAction): void {
    onAction?.(occurrence, action);
  }
</script>

<div class="section" role="dialog" aria-labelledby="today-sheet-title">
  <div class="section-body pad sheet">
    <h2 id="today-sheet-title">{occurrence.medicationName}</h2>
    <p><span class="muted">{en.todaySheet.scheduled}</span> <span class="numeric">{occurrence.scheduledTime}</span></p>
    <p><span class="muted">{en.todaySheet.state}</span> <span>{doseStatusText(occurrence)}</span></p>
    {#if record}
      <ul aria-label={en.todaySheet.history}>
        <li><span class="numeric">{record.time}</span> <span>{record.action}</span></li>
      </ul>
    {/if}
    {#if onAction}
      <div class="btn-row">
        <button type="button" class="btn btn-filled" onclick={() => correct({ kind: 'taken' })}>{en.todaySheet.changeTaken}</button>
        <button type="button" class="btn btn-tinted" onclick={() => correct({ kind: 'skipped' })}>{en.todaySheet.changeSkipped}</button>
        {#if !openForAnswer}
          <button type="button" class="btn btn-tinted" onclick={() => correct({ kind: 'undo' })}>{en.todaySheet.undo}</button>
        {/if}
      </div>
      {#if openForAnswer && occurrence.snoozeChoicesMinutes.length > 0}
        <div class="btn-row" role="group" aria-label={en.todaySheet.snooze}>
          {#each occurrence.snoozeChoicesMinutes as minutes (minutes)}
            <button type="button" class="btn btn-tinted numeric" onclick={() => correct({ kind: 'snoozed', minutes })}>
              {en.todaySheet.snoozeFor(minutes)}
            </button>
          {/each}
        </div>
      {/if}
      <!-- MA-TODAY-6: the standing sentence, and nothing else about what to do. -->
      {#if showSafety}<p>{en.todaySheet.safety}</p>{/if}
    {/if}
    {#if onCorrected && date && !openForAnswer}
      {#key `${occurrence.state} ${occurrence.resolvedTime}`}
        {#await correction() then chunk}<chunk.DoseCorrection {occurrence} {date} offerSkip={!onAction} {onCorrected} />{/await}
      {/key}
    {/if}
    <button type="button" class="btn" onclick={onClose}>{en.todaySheet.close}</button>
  </div>
</div>

<style>
  .sheet {
    display: grid;
    gap: var(--dg-space-3);
  }

  h2 {
    font-size: var(--dg-text-title);
  }
</style>
