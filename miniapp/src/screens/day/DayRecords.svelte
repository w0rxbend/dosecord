<script lang="ts">
  import { OFF, type Meal, type MoodCheckin, type SleepEpisode, type WaterEntry } from '../../api/types';
  import { useApp } from '../../app/context';
  import { t as en } from '../../i18n/index.svelte';
  import type { DayTracking } from '../today/tracking';
  import { editCopy } from './copy';
  import { correct } from './edits';
  import EntrySheet from './EntrySheet.svelte';
  import MealEdit from './MealEdit.svelte';
  import MoodEdit from './MoodEdit.svelte';
  import RecordList from './RecordList.svelte';
  import SleepEdit from './SleepEdit.svelte';
  import WaterEdit from './WaterEdit.svelte';

  interface Props {
    tracking: DayTracking;
    /** Reads the day again after a change, a delete or an Undo: the server is the authority (MA-DAY-3). */
    onChanged: () => void;
  }

  type Opened =
    | { readonly kind: 'water'; readonly entry: WaterEntry }
    | { readonly kind: 'mood'; readonly entry: MoodCheckin }
    | { readonly kind: 'sleep'; readonly entry: SleepEpisode }
    | { readonly kind: 'meal'; readonly entry: Meal };

  let { tracking, onChanged }: Props = $props();
  const app = useApp();
  let opened = $state<Opened | null>(null);
  let busy = $state(false);

  const water = $derived(tracking.water === OFF ? undefined : tracking.water.entries);
  const moods = $derived(tracking.mood === OFF ? undefined : tracking.mood.checkins);
  const nights = $derived(tracking.sleep === OFF ? undefined : tracking.sleep.episodes);
  const meals = $derived(tracking.food === OFF ? undefined : tracking.food.meals);

  function changed(): void {
    opened = null;
    onChanged();
  }

  /** The delete of an entry and the restore that is its Undo. */
  function deletion(entry: Opened): readonly [() => Promise<unknown>, (key: string) => Promise<unknown>] {
    const { api } = app;
    const id = entry.entry.id;
    switch (entry.kind) {
      case 'water':
        return [() => api.removeWater(id), (key) => api.restoreWater(id, key)];
      case 'mood':
        return [() => api.removeCheckin(id), (key) => api.restoreCheckin(id, key)];
      case 'sleep':
        return [() => api.removeSleep(id), (key) => api.restoreSleep(id, key)];
      case 'meal':
        return [() => api.removeMeal(id), (key) => api.restoreMeal(id, key)];
    }
  }

  /** The delete of the open entry, with an Undo that brings it back (supervisor decision, 2026-11-28). */
  async function remove(entry: Opened): Promise<void> {
    const [run, restore] = deletion(entry);
    busy = true;
    await correct(app, { run, undo: (_, key) => restore(key), done: editCopy.deleted, undone: editCopy.restored }, changed);
    busy = false;
  }

  const titleOf = (entry: Opened): string => editCopy[entry.kind];
  const summaryOf = (entry: Opened): string =>
    entry.kind === 'water' ? editCopy.waterText(entry.entry.text) : entry.kind === 'mood' ? editCopy.moodText(entry.entry.label) : entry.entry.text;
</script>

<!-- Another day, or a day opened by its date: everything recorded, in time order, each entry editable (MINI_APP 7.13). -->
{#if water}
  <RecordList
    id="day-water"
    title={en.today.water}
    empty={editCopy.noWater}
    items={water.map((entry) => ({
      id: entry.id,
      time: entry.time,
      text: editCopy.waterText(entry.text),
      imported: entry.imported,
      open: () => (opened = { kind: 'water', entry }),
    }))}
    link={{ label: en.today.openWater, path: '/log/water' }}
  />
{/if}
{#if moods}
  <RecordList
    id="day-mood"
    title={en.log.mood}
    empty={editCopy.noMood}
    items={moods.map((checkin) => ({
      id: checkin.id,
      time: checkin.time,
      text: editCopy.moodText(checkin.label),
      detail: checkin.note,
      imported: checkin.imported,
      blobState: checkin.blobState,
      open: () => (opened = { kind: 'mood', entry: checkin }),
    }))}
    assets={tracking.assets}
    link={{ label: en.log.mood, path: '/log/mood' }}
  />
{/if}
{#if nights}
  <RecordList
    id="day-sleep"
    title={en.log.sleep}
    empty={editCopy.noSleep}
    items={nights.map((episode) => ({
      id: episode.id,
      text: episode.text,
      detail: episode.source,
      imported: episode.imported,
      open: () => (opened = { kind: 'sleep', entry: episode }),
    }))}
    link={{ label: en.today.openSleep, path: '/log/sleep' }}
  />
{/if}
{#if meals}
  <RecordList
    id="day-food"
    title={en.food.title}
    empty={editCopy.noFood}
    items={meals.map((meal) => ({
      id: meal.id,
      time: meal.time,
      text: meal.text,
      imported: meal.imported,
      open: () => (opened = { kind: 'meal', entry: meal }),
    }))}
    link={{ label: en.today.openFood, path: '/log/food' }}
  />
{/if}

{#if opened}
  {@const entry = opened}
  <EntrySheet
    title={titleOf(entry)}
    summary={summaryOf(entry)}
    imported={entry.entry.imported === true}
    {busy}
    onDelete={() => void remove(entry)}
    onClose={() => (opened = null)}
  >
    {#key entry.entry.id}
      {#if entry.kind === 'water'}
        <WaterEdit entry={entry.entry} onChanged={changed} />
      {:else if entry.kind === 'mood'}
        <MoodEdit checkin={entry.entry} onChanged={changed} />
      {:else if entry.kind === 'sleep'}
        <SleepEdit episode={entry.entry} onChanged={changed} />
      {:else}
        <MealEdit meal={entry.entry} onChanged={changed} onClose={() => (opened = null)} />
      {/if}
    {/key}
  </EntrySheet>
{/if}
