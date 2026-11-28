<script lang="ts">
  import { newIdempotencyKey, toApiError } from '../../api/client';
  import type { ReminderKind, ReminderPresets, Reminders, ReminderTimeline, WaterInterval } from '../../api/types';
  import { useApp } from '../../app/context';
  import { errorText } from '../../i18n/index.svelte';
  import { Resource } from '../../state/resource.svelte';
  import AsyncView from '../../ui/AsyncView.svelte';
  import LinkRow from '../../ui/LinkRow.svelte';
  import Screen from '../../ui/Screen.svelte';
  import { rt } from './copy';
  import KindPresets from './KindPresets.svelte';
  import PauseAll from './PauseAll.svelte';
  import SummaryTime from './SummaryTime.svelte';
  import { clockIn } from './time';

  interface Loaded {
    readonly view: Reminders;
    readonly presets: ReminderPresets;
    readonly timeline: ReminderTimeline;
  }

  // Every reminder the account has in one place (supervisor decision, 2026-11-28): the nudges and check-ins, the
  // summaries, then the medication schedules, the quiet hours and the day they all follow.
  const NUDGES: readonly string[] = ['water', 'mood', 'sleep_bedtime', 'sleep_morning', 'meal'];
  const REPORTS: readonly string[] = ['report_weekly', 'report_monthly'];
  const SUMMARY = 'report_daily';
  const { api, tg, toasts } = useApp();
  const loaded = new Resource<Loaded>(async () => {
    const [view, presets, timeline] = await Promise.all([api.reminders(), api.reminderPresets(), api.reminderTimeline()]);
    return { view, presets, timeline };
  });
  $effect(() => tg.onActivated(() => void loaded.load()));

  let busy = $state(false);
  let failure = $state('');

  /** The server's refusal in the words of this screen: a time in quiet hours, an area without its consent. */
  function refusal(cause: unknown): string {
    const error = toApiError(cause);
    if (error.fields.some((field) => field.code === 'in_quiet_hours')) return rt.inQuietHours;
    if (error.code === 'consent_required') return rt.consentNeeded;
    return errorText(error.code);
  }

  /** Every change answers with the whole hub; the timeline is read again because it follows the plans. */
  async function change(write: () => Promise<Reminders>, done?: string): Promise<void> {
    const before = loaded.data;
    if (!before) return;
    busy = true;
    failure = '';
    try {
      const view = await write();
      loaded.set({ ...before, view, timeline: await api.reminderTimeline() });
      tg.haptic('success');
      if (done) toasts.show(done);
    } catch (cause) {
      failure = refusal(cause);
      tg.haptic('error');
    } finally {
      busy = false;
    }
  }

  function nameOf(view: Reminders, kind: string): string {
    return view.kinds.find((candidate) => candidate.kind === kind)?.presetName ?? '';
  }

  function turnOn(presetId: string): void {
    const name = loaded.data?.presets.prompts.find((preset) => preset.id === presetId)?.name ?? '';
    void change(() => api.turnOnReminder(presetId, newIdempotencyKey()), rt.on(name));
  }

  function turnOnInterval(plan: WaterInterval): void {
    void change(() => api.turnOnWaterInterval(plan, newIdempotencyKey()), rt.on(rt.custom));
  }

  async function saveSummary(at: string): Promise<void> {
    let name = '';
    await change(async () => {
      const view = await api.turnOnMorningSummary(at, newIdempotencyKey());
      name = nameOf(view, SUMMARY);
      return view;
    });
    if (!failure) toasts.show(rt.on(name));
  }

  function turnOff(kind: string): void {
    void change(() => api.turnOffReminder(kind), rt.turnedOff);
  }

  function pause(hours: number): void {
    void change(() => api.pauseReminders(hours, newIdempotencyKey()));
  }

  function kindsOf(view: Reminders, ids: readonly string[]): readonly ReminderKind[] {
    return ids.flatMap((id) => view.kinds.filter((kind) => kind.kind === id && kind.available));
  }
</script>

<Screen title={rt.title}>
  {#if failure}<p class="section error" role="alert">{failure}</p>{/if}
  <AsyncView resource={loaded} loadingLabel={rt.loading} skeletonRows={6}>
    {#snippet children(data)}
      <p class="note section">{rt.intro(data.view.timeZone)}</p>

      <PauseAll pausedUntil={data.view.pausedUntil} timeZone={data.view.timeZone} {busy} onPause={pause} />

      <section class="section" aria-labelledby="rem-medication">
        <h2 class="section-title" id="rem-medication">{rt.medicationTitle}</h2>
        <div class="section-body">
          <LinkRow path="/meds" label={rt.medication(data.view.medicationSchedules)} hint={rt.medicationHint} />
        </div>
      </section>

      <h2 class="group-title">{rt.nudges}</h2>
      {#each kindsOf(data.view, NUDGES) as kind (kind.kind)}
        <KindPresets
          {kind}
          presets={data.presets.prompts.filter((preset) => preset.kind === kind.kind && preset.available)}
          timeZone={data.view.timeZone}
          {busy}
          onTurnOn={turnOn}
          onTurnOff={turnOff}
          onTurnOnInterval={kind.kind === 'water' ? turnOnInterval : undefined}
        />
      {/each}

      <h2 class="group-title">{rt.summaries}</h2>
      {#each kindsOf(data.view, [SUMMARY]) as kind (kind.kind)}
        <SummaryTime
          {kind}
          timeZone={data.view.timeZone}
          quietStart={data.view.day.quietStart}
          quietEnd={data.view.day.quietEnd}
          {busy}
          onSave={(at) => void saveSummary(at)}
          onTurnOff={turnOff}
        />
      {/each}
      {#each kindsOf(data.view, REPORTS) as kind (kind.kind)}
        <KindPresets
          {kind}
          presets={data.presets.prompts.filter((preset) => preset.kind === kind.kind && preset.available)}
          timeZone={data.view.timeZone}
          {busy}
          onTurnOn={turnOn}
          onTurnOff={turnOff}
        />
      {/each}

      <div class="section section-body">
        <LinkRow
          path="/settings/notif"
          label={rt.quiet}
          value={data.view.day.quietStart === data.view.day.quietEnd ? rt.off : rt.quietRange(data.view.day.quietStart, data.view.day.quietEnd)}
          hint={rt.quietHint}
        />
        <LinkRow path="/settings/day" label={rt.dayLink} hint={rt.dayHint} />
      </div>

      <section class="section" aria-labelledby="rem-tomorrow">
        <h2 class="section-title" id="rem-tomorrow">{rt.tomorrow}</h2>
        <ol class="section-body pad timeline">
          {#each data.timeline.entries as entry (`${entry.at}-${entry.kind}`)}
            <li><span class="numeric">{clockIn(data.view.timeZone, entry.at)}</span> {entry.name}</li>
          {:else}
            <li class="muted">{rt.tomorrowEmpty}</li>
          {/each}
        </ol>
      </section>
    {/snippet}
  </AsyncView>
</Screen>

<style>
  .timeline {
    display: grid;
    gap: var(--dg-space-2);
    margin: 0;
    list-style: none;
  }

  .note {
    padding: 0;
  }

  .group-title {
    margin: var(--dg-space-5) 0 var(--dg-space-2);
    font-size: var(--dg-text-title);
  }

  .error {
    color: var(--dg-danger);
    font-weight: 600;
  }
</style>
