<script lang="ts">
  import { toApiError } from '../../api/client';
  import type { LocalDate, Medication, Schedule } from '../../api/types';
  import { useApp } from '../../app/context';
  import { t as en, errorText, fieldErrorText } from '../../i18n/index.svelte';
  import Field from '../../ui/Field.svelte';

  // Pause until a date and "course ends on" (ROADMAP G9.12, PRODUCT_SPEC R-REG-5, R-SCH-4): the same state changes
  // the chat makes with "Pause for..." and "Extend". Nothing here suggests a date.
  interface Props {
    medication: Medication;
    schedule: Schedule;
    today: LocalDate;
  }

  let { medication, schedule, today }: Props = $props();
  const { api, tg, toasts } = useApp();
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  // The panel starts from what the screen loaded, then keeps its own copy (as the Count panel does).
  const loadedMedication = (): Medication => medication;
  const loadedSchedule = (): Schedule => schedule;
  let current = $state(loadedMedication());
  let plan = $state(loadedSchedule());
  let resumeOn = $state('');
  let endDate = $state(loadedSchedule().endDate ?? '');
  let busy = $state(false);
  let problem = $state<string | null>(null);

  // A pause ends on a later day; a course ends today or later. ISO dates order as text.
  const pauseValid = $derived(DATE.test(resumeOn) && resumeOn > today);
  const endValid = $derived(DATE.test(endDate) && endDate >= today);

  async function run(action: () => Promise<void>, done: string): Promise<void> {
    if (busy) return;
    busy = true;
    problem = null;
    try {
      await action();
      tg.haptic('success');
      toasts.show(done);
    } catch (cause) {
      const error = toApiError(cause);
      const [field] = error.fields;
      problem = field ? fieldErrorText(field.code) : errorText(error.code);
      tg.haptic('error');
    } finally {
      busy = false;
    }
  }

  async function reload(): Promise<void> {
    plan = await api.schedule(plan.id);
  }

  function pause(): void {
    if (!pauseValid) return;
    void run(async () => {
      current = await api.pauseMedication(current.id, resumeOn, current.version);
      await reload();
    }, en.editor.pausedUntil(resumeOn));
  }

  function resume(): void {
    void run(async () => {
      current = await api.resumeMedication(current.id, current.version);
      await reload();
    }, en.editor.resumed);
  }

  function saveEnd(): void {
    if (!endValid) return;
    void run(async () => {
      plan = await api.setCourseEnd(plan.id, endDate, plan.revision);
    }, en.editor.endSaved(endDate));
  }
</script>

<section class="section" aria-labelledby="pause-title">
  <h2 class="section-title" id="pause-title">{en.editor.pauseTitle}</h2>
  <div class="section-body pad stack">
    {#if plan.status === 'paused'}
      <p aria-live="polite">{plan.resumeOn ? en.editor.pausedUntil(plan.resumeOn) : en.editor.pausedNoDate}</p>
      <button type="button" class="btn btn-tinted" disabled={busy} onclick={resume}>{en.editor.resumeNow}</button>
    {:else}
      <Field id="pause-resumeOn" label={en.editor.pauseUntil} help={en.editor.pauseHelp}>
        {#snippet children(attributes)}
          <input {...attributes} class="input numeric" type="date" min={today} bind:value={resumeOn} />
        {/snippet}
      </Field>
      <button type="button" class="btn btn-tinted" disabled={busy || !pauseValid} onclick={pause}>{en.editor.pause}</button>
      <Field id="pause-endDate" label={en.editor.courseEnds} help={en.editor.courseEndsHelp}>
        {#snippet children(attributes)}
          <input {...attributes} class="input numeric" type="date" min={today} bind:value={endDate} />
        {/snippet}
      </Field>
      <button type="button" class="btn btn-tinted" disabled={busy || !endValid} onclick={saveEnd}>{en.editor.saveEnd}</button>
    {/if}
    {#if problem}<p class="error" role="alert">{problem}</p>{/if}
  </div>
</section>

<style>
  .stack {
    display: grid;
    gap: var(--dg-space-3);
  }

  .error {
    color: var(--dg-danger);
    font-size: var(--dg-text-secondary);
    font-weight: 600;
  }
</style>
