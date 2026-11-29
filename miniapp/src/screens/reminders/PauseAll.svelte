<script lang="ts">
  import { rt } from './copy';
  import { dayAndClockIn } from './time';

  interface Props {
    pausedUntil: string | undefined;
    timeZone: string;
    busy: boolean;
    /** Hours to pause every prompt for; 0 resumes them. */
    onPause: (hours: number) => void;
  }

  const PAUSES: readonly number[] = [1, 3];
  let { pausedUntil, timeZone, busy, onPause }: Props = $props();
</script>

<section class="section" aria-labelledby="rem-pause">
  <h2 class="section-title" id="rem-pause">
    {pausedUntil ? rt.pausedUntil(dayAndClockIn(timeZone, pausedUntil)) : rt.pauseTitle}
  </h2>
  <div class="section-body pad row">
    {#if pausedUntil}
      <button class="btn btn-tinted" type="button" disabled={busy} onclick={() => onPause(0)}>{rt.resume}</button>
    {:else}
      {#each PAUSES as hours (hours)}
        <button class="btn btn-tinted" type="button" disabled={busy} onclick={() => onPause(hours)}>{rt.pause(hours)}</button>
      {/each}
    {/if}
    <p class="muted">{rt.pauseNote}</p>
  </div>
</section>

<style>
  .row {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: var(--dg-space-3);
  }
</style>
