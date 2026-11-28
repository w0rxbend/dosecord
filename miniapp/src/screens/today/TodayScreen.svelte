<script lang="ts">
  import { newIdempotencyKey, unlessOff } from '../../api/client';
  import { OFF, type MealKind, type Occurrence, type OccurrenceAction, type OccurrenceActionResult, type Off, type TodayView } from '../../api/types';
  import { useApp } from '../../app/context';
  import { dayPath } from '../../app/routes';
  import { t as en } from '../../i18n/index.svelte';
  import { Resource } from '../../state/resource.svelte';
  import AsyncView from '../../ui/AsyncView.svelte';
  import EmptyState from '../../ui/EmptyState.svelte';
  import Screen from '../../ui/Screen.svelte';
  import DayLine from './DayLine.svelte';
  import DayTrackers from './DayTrackers.svelte';
  import { nextDueDose, optimistic, replaceOccurrence } from './group';
  import QuickActions from './QuickActions.svelte';
  import SetupCard from './SetupCard.svelte';
  import TodayBody from './TodayBody.svelte';
  import { readTracking, trackingMarks, type DayTracking } from './tracking';

  /** `title` is set when the day is opened from the history calendar (S-13). */
  let { date, title }: { date?: string; title?: string } = $props();

  const { api, tg, router, toasts } = useApp();
  const day = new Resource<TodayView | Off>(() => unlessOff(api.today(date)));
  const tracking = new Resource<DayTracking>(() => readTracking(api, date));
  // A day opened by its date lists every entry with its edit sheet, in a chunk of its own (MINI_APP S-13).
  const records = () => import('../day');

  // Without a change feed, the visible screen is fetched again when the app returns (8.7).
  $effect(() =>
    tg.onActivated(() => {
      void day.load();
      void tracking.load();
    }),
  );

  function show(occurrence: Occurrence): void {
    const view = day.data;
    if (view && view !== OFF) day.set({ ...view, occurrences: replaceOccurrence(view.occurrences, occurrence) });
  }

  function announce(result: OccurrenceActionResult, action: OccurrenceAction): void {
    const { occurrence, alreadyResolvedIn, refusal } = result;
    const undo = { label: en.common.undo, run: () => void act(occurrence, { kind: 'undo' }) };
    if (refusal) {
      tg.haptic('error');
      toasts.show(en.today.refused);
    } else if (alreadyResolvedIn) {
      const time = occurrence.resolvedTime;
      toasts.show(time ? en.today.alreadyTaken(time, alreadyResolvedIn) : en.today.alreadyResolved(alreadyResolvedIn));
    } else if (action.kind === 'taken') {
      tg.haptic('success');
      toasts.show(en.today.markedTaken(occurrence.resolvedTime ?? occurrence.scheduledTime), undo);
    } else if (action.kind === 'skipped') {
      toasts.show(en.today.markedSkipped, undo);
    } else if (action.kind === 'snoozed') {
      tg.haptic('impact-light');
      toasts.show(en.today.snoozedUntil(occurrence.snoozedUntil ?? ''), undo);
    } else if (action.kind === 'undo') {
      toasts.show(en.today.undone);
    }
  }

  async function act(occurrence: Occurrence, action: OccurrenceAction): Promise<void> {
    // The key is made when the person acts, so a retry repeats it (MA-CONC-1).
    const key = newIdempotencyKey();
    show(optimistic(occurrence, action, new Date()));
    try {
      const result = await api.actOnOccurrence(occurrence.id, action, key);
      show(result.occurrence);
      announce(result, action);
      void day.load();
    } catch {
      show(occurrence);
      tg.haptic('error');
      toasts.show(en.errors.notSaved);
    }
  }

  // One tap adds water; the figures follow at once and are rolled back if the request fails.
  async function addWater(amountMl: number): Promise<void> {
    const current = tracking.data;
    if (!current || current.water === OFF || !current.water.day) return;
    const before = current;
    const water = current.water;
    const day = water.day!;
    tracking.set({ ...current, water: { ...water, day: { ...day, totalMl: day.totalMl + amountMl, entries: day.entries + 1 } } });
    try {
      const logged = await api.addWater(amountMl, newIdempotencyKey());
      tg.haptic(logged.goalReachedNow ? 'success' : 'impact-light');
      toasts.show(en.today.waterAdded(amountMl), { label: en.common.undo, run: () => void takeBack(() => api.removeWater(logged.entry.id)) });
      void tracking.load();
    } catch {
      tracking.set(before);
      tg.haptic('error');
      toasts.show(en.errors.notSaved);
    }
  }

  // A meal needs only its type and time, so one tap records it now (MINI_APP S-08 behaviour 1).
  async function logMeal(mealType: MealKind): Promise<void> {
    try {
      const recorded = await api.addMeal({ mealType }, newIdempotencyKey());
      tg.haptic('impact-light');
      toasts.show(en.today.mealLogged(en.food.kinds[mealType]), {
        label: en.common.undo,
        run: () => void takeBack(() => api.removeMeal(recorded.meal.id)),
      });
      void tracking.load();
    } catch {
      tg.haptic('error');
      toasts.show(en.errors.notSaved);
    }
  }

  /** The Undo of a quick entry: the entry is voided and the day read again. */
  async function takeBack(remove: () => Promise<unknown>): Promise<void> {
    try {
      await remove();
      toasts.show(en.food.removed);
    } catch {
      toasts.show(en.errors.notSaved);
    }
    void tracking.load();
  }

  const quickDose = (view: TodayView | Off): Occurrence | undefined =>
    view === OFF || view.readOnly ? undefined : nextDueDose(view.occurrences);
  const quickVessel = (current: DayTracking | undefined): number | undefined =>
    current && current.water !== OFF && current.water.day ? current.water.presetsMl[0] : undefined;

  const everythingOff = (view: TodayView | Off) =>
    view === OFF && tracking.data !== undefined && tracking.data.water === OFF && tracking.data.mood === OFF;
</script>

<Screen title={title ?? en.today.title} subtitle={day.data && day.data !== OFF ? day.data.dateLabel : undefined}>
  {#snippet actions()}
    {#if day.data && day.data !== OFF}
      {@const view = day.data}
      <button type="button" class="btn" aria-label={en.today.previousDay} onclick={() => router.replace(dayPath(view.previousDate))}>
        <svg viewBox="0 0 24 24" width="24" height="24" aria-hidden="true"><path d="M15 5l-7 7 7 7" /></svg>
      </button>
      <button type="button" class="btn" aria-label={en.today.nextDay} onclick={() => router.replace(dayPath(view.nextDate))}>
        <svg viewBox="0 0 24 24" width="24" height="24" aria-hidden="true"><path d="M9 5l7 7-7 7" /></svg>
      </button>
    {/if}
    {#if date === undefined}
      <!-- The native settings item sits in a context menu; Today carries a visible control (MA-NAV-3). -->
      <button type="button" class="btn" aria-label={en.settings.open} onclick={() => router.navigate('/settings')}>
        <svg viewBox="0 0 24 24" width="24" height="24" aria-hidden="true">
          <path d="M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6zM19 12l2-1-1-3-2 .2-1.3-1.3.2-2-3-1-1 2h-1.8l-1-2-3 1 .2 2L6 7.2 4 7l-1 3 2 1v1.8l-2 1 1 3 2-.2 1.3 1.3-.2 2 3 1 1-2h1.8l1 2 3-1-.2-2 1.3-1.3 2 .2 1-3-2-1z" />
        </svg>
      </button>
    {/if}
  {/snippet}

  <AsyncView resource={day} loadingLabel={en.today.loading} skeletonRows={4}>
    {#snippet children(view)}
      {#if date === undefined}
        <QuickActions
          dose={quickDose(view)}
          vesselMl={quickVessel(tracking.data)}
          moodOn={tracking.data !== undefined && tracking.data.mood !== OFF}
          onTake={(occurrence) => act(occurrence, { kind: 'taken' })}
          onAddWater={addWater}
        />
      {/if}
      {#if view !== OFF}
        {#if !view.isToday && title === undefined}
          <p class="section"><button type="button" class="btn btn-tinted" onclick={() => router.replace('/')}>{en.today.backToToday}</button></p>
        {/if}
        {#if date === undefined}<SetupCard />{/if}
        <div class="section section-body pad"><DayLine marks={[...view.dayLine, ...trackingMarks(tracking.data)]} nowMinute={view.nowMinute} /></div>
        <TodayBody {view} onAction={act} onCorrected={(occurrence) => (show(occurrence), void day.load())} />
      {:else if everythingOff(view)}
        <div class="section">
          <EmptyState message={en.log.empty} actionLabel={en.log.choose} onAction={() => router.navigate('/settings/privacy')} art="all" />
        </div>
      {/if}
      {#if tracking.data && date === undefined}
        <DayTrackers tracking={tracking.data} onAddWater={addWater} onLogMeal={logMeal} onMoodRecorded={() => void tracking.load()} />
      {:else if tracking.data}
        {@const data = tracking.data}
        {#await records() then chunk}<chunk.DayRecords tracking={data} onChanged={() => void tracking.load()} />{/await}
      {/if}
    {/snippet}
  </AsyncView>
</Screen>

<style>
  svg {
    fill: none;
    stroke: currentColor;
    stroke-width: 2;
    stroke-linecap: round;
    stroke-linejoin: round;
  }
</style>
