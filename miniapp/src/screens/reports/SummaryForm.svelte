<script lang="ts">
  import type { ExportRequest } from '../../api/types';
  import { dateLocale, t as en } from '../../i18n/index.svelte';
  import { summaryCopy as copy } from './copy';

  /**
   * The record summary's choices (VISUALS DOC-01, version 2): the last 30, 90 or 365 days or a month of the last
   * twelve, and, while discreet reminders are on, whether the file names the medications.
   */
  interface Props {
    discreet: boolean;
    busy: boolean;
    onrequest: (request: ExportRequest) => void;
  }

  const { discreet, busy, onrequest }: Props = $props();

  const SUMMARY_DAYS: readonly number[] = [30, 90, 365];
  /** The month picker offers the current month and the eleven before it, as the chat does. */
  const PICKER_MONTHS = 12;

  const months: readonly { value: string; label: string }[] = Array.from({ length: PICKER_MONTHS }, (_, back) => {
    const now = new Date();
    const middle = new Date(Date.UTC(now.getFullYear(), now.getMonth() - back, 15));
    const value = `${middle.getUTCFullYear()}-${String(middle.getUTCMonth() + 1).padStart(2, '0')}`;
    return { value, label: middle.toLocaleDateString(dateLocale(), { month: 'long', year: 'numeric', timeZone: 'UTC' }) };
  });

  let period = $state<number | 'month'>(90);
  let month = $state(months[0]?.value ?? '');
  let includeNames = $state(false);

  function summaryRequest(): ExportRequest {
    const names = discreet ? { includeNames } : {};
    return period === 'month'
      ? { kind: 'record_summary_pdf', month, ...names }
      : { kind: 'record_summary_pdf', days: period, ...names };
  }
</script>

<fieldset>
  <legend class="muted">{copy.period}</legend>
  <div class="chips">
    {#each SUMMARY_DAYS as option (option)}
      <label class="chip">
        <input type="radio" name="summary-days" value={option} bind:group={period} />
        <span>{en.reports.days(option)}</span>
      </label>
    {/each}
    <label class="chip">
      <input type="radio" name="summary-days" value="month" bind:group={period} />
      <span>{copy.month}</span>
    </label>
  </div>
</fieldset>
{#if period === 'month'}
  <label class="field">
    <span class="muted">{copy.monthLabel}</span>
    <select bind:value={month}>
      {#each months as option (option.value)}
        <option value={option.value}>{option.label}</option>
      {/each}
    </select>
  </label>
{/if}
{#if discreet}
  <label class="check">
    <input type="checkbox" bind:checked={includeNames} />
    <span>{copy.includeNames}</span>
  </label>
  <p class="muted">{copy.includeNamesHelp}</p>
{/if}
<button class="btn btn-tinted" type="button" disabled={busy} onclick={() => onrequest(summaryRequest())}
  >{copy.makeSummary}</button
>

<style>
  fieldset {
    border: 0;
    margin: 0;
    padding: 0;
    display: grid;
    gap: var(--dg-space-2);
  }

  .field,
  .check {
    display: flex;
    align-items: center;
    gap: var(--dg-space-2);
    min-block-size: var(--dg-target);
  }

  .field {
    flex-direction: column;
    align-items: start;
  }
</style>
