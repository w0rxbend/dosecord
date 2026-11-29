<script lang="ts">
  import { untrack } from 'svelte';
  import type { SleepNights, SleepUsualTimes } from '../../api/types';
  import { useApp } from '../../app/context';
  import { nightsWords } from '../../i18n/nights';
  import { Resource } from '../../state/resource.svelte';
  import AsyncView from '../../ui/AsyncView.svelte';

  // The last 30 nights of /sleep history in the server's words (MINI_APP 7.10, the Nights view; supervisor
  // decision, 2026-11-28): the table of nights is the text equivalent and always shown; the timeline above it
  // repeats the table for the eye, 18:00 to 12:00, and is hidden from assistive technology. `version` changes
  // when the screen records or removes a night, and the view reads again.
  interface Props {
    version: number;
  }

  let { version }: Props = $props();

  const { api, tg } = useApp();
  const nights = new Resource<SleepNights>(() => api.sleepNights());
  const words = $derived(nightsWords());
  /** The axis runs 18 hours, 1080 minutes, from 18:00 of the evening before. */
  const AXIS = 1080;
  const at = (minute: number): number => (Math.min(AXIS, Math.max(0, minute)) / AXIS) * 100;
  const onAxis = (clock: number): number => (clock - 18 * 60 + 1440) % 1440;

  /** The usual bedtime and wake time as bands of their spread either side, each only when on the axis. */
  function bands(usual: SleepUsualTimes): { from: number; width: number }[] {
    return [
      [usual.bedtimeMinute, usual.bedtimeSpreadMinutes],
      [usual.wakeMinute, usual.wakeSpreadMinutes],
    ]
      .map(([clock, spread]) => [onAxis(clock!), spread!] as const)
      .filter(([middle]) => middle <= AXIS)
      .map(([middle, spread]) => ({ from: at(middle - spread), width: Math.max(1, at(middle + spread) - at(middle - spread)) }));
  }

  // The resource reads once when made; a later change of `version` reads again, as does a return to the app.
  let seen = untrack(() => version);
  $effect(() => {
    if (version === seen) return;
    seen = version;
    void nights.load();
  });
  $effect(() => tg.onActivated(() => void nights.load()));
</script>

<section class="section" aria-labelledby="sleep-thirty">
  <h2 class="section-title" id="sleep-thirty">{words.title}</h2>
  <AsyncView resource={nights} loadingLabel={words.loading} skeletonRows={3}>
    {#snippet children(data)}
      <div class="section-body pad stack">
        <p class="numeric">{data.summary}</p>
        {#if data.usualText}<p class="numeric muted">{data.usualText}</p>{/if}
        {#if data.notice}
          <p class="muted">{data.notice}</p>
        {:else}
          <div class="timeline" aria-hidden="true">
            {#each data.usual ? bands(data.usual) : [] as band, index (index)}
              <span class="usual" style:inset-inline-start="{band.from}%" style:inline-size="{band.width}%"></span>
            {/each}
            {#each data.days as day (day.date)}
              <span class="row">
                {#if day.night}
                  <span class="night" style:inset-inline-start="{Math.min(98, at(day.night.from))}%" style:inline-size="{Math.max(2, at(day.night.to) - at(day.night.from))}%"></span>
                {/if}
                {#each day.naps.slice(0, 3) as _, nap (nap)}<span class="nap" style:inset-inline-end="{-8 - nap * 6}px"></span>{/each}
              </span>
            {/each}
          </div>
          <p class="muted axis" aria-hidden="true">{words.axis}</p>
          <div class="scroll">
            <table class="numeric">
              <caption>{words.table}</caption>
              <thead>
                <tr><th scope="col">{words.night}</th><th scope="col">{words.bedtime}</th><th scope="col">{words.wake}</th><th scope="col">{words.length}</th><th scope="col">{words.naps}</th></tr>
              </thead>
              <tbody>
                {#each data.days as day (day.date)}
                  <tr>
                    <th scope="row">{day.label}</th>
                    <td>{day.night?.bedtime ?? '—'}</td>
                    <td>{day.night?.wakeTime ?? '—'}</td>
                    <td>{day.night?.duration ?? '—'}</td>
                    <td>{day.naps.length === 0 ? '—' : day.naps.map((nap) => nap.duration).join(', ')}</td>
                  </tr>
                {/each}
              </tbody>
            </table>
          </div>
        {/if}
        {#if data.lines.length > 0}
          <details>
            <summary>{words.text}</summary>
            {#each data.lines as line, index (index)}<p class="numeric">{line}</p>{/each}
          </details>
        {/if}
      </div>
    {/snippet}
  </AsyncView>
</section>

<style>
  .stack {
    display: grid;
    gap: var(--dg-space-3);
  }

  .timeline {
    position: relative;
    display: grid;
    grid-auto-rows: 8px;
    margin-inline-end: 24px;
  }

  .row {
    position: relative;
  }

  .night,
  .usual,
  .nap {
    position: absolute;
  }

  .night {
    inset-block: 1px;
    border-radius: 3px;
    background: var(--dg-domain-sleep);
  }

  .usual {
    inset-block: 0;
    border-inline: 1px dashed var(--dg-text-muted);
    background: var(--dg-separator);
  }

  .nap {
    inset-block-start: 2px;
    inline-size: 4px;
    block-size: 4px;
    border-radius: 50%;
    background: var(--dg-domain-sleep);
  }

  .axis {
    font-size: var(--dg-text-secondary);
  }

  .scroll {
    overflow-x: auto;
  }

  table {
    inline-size: 100%;
    border-collapse: collapse;
    font-size: var(--dg-text-secondary);
  }

  caption {
    text-align: start;
    color: var(--dg-text-muted);
    padding-block-end: var(--dg-space-2);
  }

  th,
  td {
    padding: var(--dg-space-1) var(--dg-space-2);
    border-block-end: 1px solid var(--dg-separator);
    text-align: start;
    font-weight: 400;
  }

  thead th {
    font-weight: 600;
  }

  summary {
    min-block-size: var(--dg-target);
    display: flex;
    align-items: center;
    cursor: pointer;
  }
</style>
