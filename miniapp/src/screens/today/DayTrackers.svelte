<script lang="ts">
  import { OFF } from '../../api/types';
  import { useApp } from '../../app/context';
  import MoodBlob from '../../charts/MoodBlob.svelte';
  import Vessel from '../../charts/Vessel.svelte';
  import type { MealKind } from '../../api/types';
  import { t as en } from '../../i18n/index.svelte';
  import DayFood from './DayFood.svelte';
  import MoodInline from './MoodInline.svelte';
  import type { DayTracking } from './tracking';

  interface Props {
    tracking: DayTracking;
    onAddWater: (amountMl: number) => void;
    onLogMeal: (mealType: MealKind) => void;
    onMoodRecorded?: () => void;
  }

  let { tracking, onAddWater, onLogMeal, onMoodRecorded = () => {} }: Props = $props();
  const { router } = useApp();
  const go = (event: MouseEvent, path: string) => {
    event.preventDefault();
    void router.navigate(path);
  };
</script>

<!-- Today: water with one tap per amount and the latest check-in. A day opened by its date lists its entries in the
     day detail's own chunk (screens/day, MINI_APP 7.13). -->
{#if tracking.water !== OFF}
  {@const water = tracking.water}
  <section class="section" aria-labelledby="day-water">
    <h2 class="section-title" id="day-water">{en.today.water}</h2>
    <div class="section-body pad card">
      {#if water.day}
        <div class="lead">
          {#if water.day.goalMl !== undefined && water.day.vesselLabel}
            <Vessel valueMl={water.day.totalMl} goalMl={water.day.goalMl} label={water.day.vesselLabel} size={40} />
          {/if}
          <p class="numeric figure">{water.day.text}</p>
        </div>
      {:else}
        <p class="muted">{en.water.nothing}</p>
      {/if}
      {#if water.presetsMl.length > 0}
        <div class="presets">
          {#each water.presetsMl as amount (amount)}
            <button type="button" class="btn btn-tinted numeric" aria-label={en.water.addLabel(amount)} onclick={() => onAddWater(amount)}>
              {en.water.add(amount)}
            </button>
          {/each}
        </div>
      {/if}
      <a class="link" href={router.hrefFor('/log/water')} onclick={(event) => go(event, '/log/water')}>{en.today.openWater}</a>
    </div>
  </section>
{/if}

{#if tracking.mood !== OFF}
  {@const mood = tracking.mood}
  <section class="section" aria-labelledby="day-mood">
    <h2 class="section-title" id="day-mood">{en.log.mood}</h2>
    <div class="section-body pad card">
      {#if mood.checkins.length === 0}
        <p class="muted">{mood.day?.text ?? en.mood.empty}</p>
      {/if}
      <ul class="entries">
        {#each mood.checkins as checkin (checkin.id)}
          <li class="checkin">
            {#if tracking.assets}<MoodBlob asset={tracking.assets.asset} stateId={checkin.blobState} size={40} />{/if}
            <span><span class="time numeric">{checkin.time}</span> {checkin.label}</span>
          </li>
        {/each}
      </ul>
      <MoodInline checkedIn={mood.checkins.length > 0} onRecorded={onMoodRecorded} />
    </div>
  </section>
{/if}

{#if tracking.sleep !== OFF}
  {@const sleep = tracking.sleep}
  <section class="section" aria-labelledby="day-sleep">
    <h2 class="section-title" id="day-sleep">{en.log.sleep}</h2>
    <div class="section-body pad card">
      {#if sleep.status}
        <p class="figure">{sleep.status.text}</p>
        {#if sleep.status.lastNight && sleep.status.openSince === undefined}<p class="muted">{sleep.status.lastNight.source}</p>{/if}
      {/if}
      <a class="link" href={router.hrefFor('/log/sleep')} onclick={(event) => go(event, '/log/sleep')}>{en.today.openSleep}</a>
    </div>
  </section>
{/if}

{#if tracking.food !== OFF}
  <DayFood food={tracking.food} {onLogMeal} />
{/if}

<style>
  .card {
    display: grid;
    gap: var(--dg-space-3);
  }

  /* The amounts share one row at 320 px instead of wrapping one onto a line of its own. */
  .presets {
    display: grid;
    grid-auto-columns: minmax(0, 1fr);
    grid-auto-flow: column;
    gap: var(--dg-space-2);
  }

  .presets .btn {
    padding-inline: var(--dg-space-2);
  }

  .lead {
    display: flex;
    align-items: center;
    gap: var(--dg-space-3);
  }

  .figure {
    flex: 1;
    font-weight: 600;
  }

  .entries {
    display: grid;
    gap: var(--dg-space-2);
  }

  .checkin {
    display: flex;
    align-items: center;
    gap: var(--dg-space-3);
  }

  .time {
    color: var(--dg-text-muted);
  }
</style>
