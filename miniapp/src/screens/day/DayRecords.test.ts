import { fireEvent, render, screen, waitFor, within } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { OFF } from '../../api/types';
import { setLocale } from '../../i18n/index.svelte';
import { createHarness, type Harness } from '../../test/harness';
import TodayScreen from '../today/TodayScreen.svelte';
import { editCatalogues } from './copy';
import DayRecords from './DayRecords.svelte';

const TODAY = '2026-11-12';
const YESTERDAY = '2026-11-11';

function openDay(harness: Harness, date: string) {
  render(TodayScreen, { props: { date, title: 'Day' }, context: harness.context });
  return userEvent.setup();
}

const section = (name: string) => screen.findByRole('region', { name });
const sheet = (name: string) => screen.findByRole('dialog', { name });
const calls = (harness: Harness, resource: string) => harness.api.calls.filter((call) => call === resource);

async function setValue(field: HTMLElement, value: string): Promise<void> {
  await fireEvent.input(field, { target: { value } });
}

describe('Day detail records (MINI_APP S-13)', () => {
  // The day detail of the current date reads entries, not the summary: its water list must not be empty.
  it('lists the entries of today when the day is opened from the calendar', () => {
    const entry = { id: 'w-1', date: '2026-11-13', time: '21:36', amountMl: 300, text: '300 ml' };
    render(DayRecords, {
      props: { tracking: { water: { entries: [entry], presetsMl: [] }, mood: OFF, sleep: OFF, food: OFF }, onChanged: () => {} },
      context: createHarness().context,
    });

    expect(screen.getByText('Water, 300 ml')).toBeTruthy();
  });

  it('shows a named drink as the server wrote it (R-HYD-11)', () => {
    const entry = { id: 'w-tea', date: '2026-11-13', time: '21:36', amountMl: 200, text: 'Tea 200 ml' };
    render(DayRecords, {
      props: { tracking: { water: { entries: [entry], presetsMl: [] }, mood: OFF, sleep: OFF, food: OFF }, onChanged: () => {} },
      context: createHarness().context,
    });

    expect(screen.getByText('Tea 200 ml')).toBeTruthy();
  });

  it('changes a water entry with one request, and Undo puts the old amount back as another change', async () => {
    const harness = createHarness();
    const user = openDay(harness, TODAY);
    await user.click(within(await section('Water')).getByRole('button', { name: /Water, 500 ml/ }));

    const edit = await sheet('Water entry');
    await setValue(within(edit).getByLabelText('Amount, ml'), '400');
    await user.click(within(edit).getByRole('button', { name: 'Save' }));

    expect(await within(await section('Water')).findByText('Water, 400 ml')).toBeTruthy();
    expect(calls(harness, 'hydration/entries/{id}:update')).toHaveLength(1);
    expect(harness.toasts.current?.message).toBe('Entry changed');
    expect(screen.queryByRole('dialog')).toBeNull();

    harness.toasts.current?.action?.run();
    await waitFor(() => expect(calls(harness, 'hydration/entries/{id}:update')).toHaveLength(2));
    expect(await within(await section('Water')).findByText('Water, 500 ml')).toBeTruthy();
  });

  it('shows the server field error on the sheet and saves nothing', async () => {
    const harness = createHarness();
    const user = openDay(harness, TODAY);
    await user.click(within(await section('Water')).getByRole('button', { name: /Water, 700 ml/ }));

    const edit = await sheet('Water entry');
    await setValue(within(edit).getByLabelText('Amount, ml'), '9000');
    await user.click(within(edit).getByRole('button', { name: 'Save' }));

    expect(await within(edit).findByText('This value is outside the allowed range')).toBeTruthy();
    expect(within(await section('Water')).getByText('Water, 700 ml')).toBeTruthy();
  });

  it('deletes an entry, and Undo brings it back', async () => {
    const harness = createHarness();
    const user = openDay(harness, TODAY);
    await user.click(within(await section('Water')).getByRole('button', { name: /Water, 700 ml/ }));
    await user.click(within(await sheet('Water entry')).getByRole('button', { name: 'Delete' }));

    await waitFor(() => expect(within(screen.getByRole('region', { name: 'Water' })).queryByText('Water, 700 ml')).toBeNull());
    expect(harness.toasts.current?.message).toBe('Entry deleted');

    harness.toasts.current?.action?.run();
    expect(await within(await section('Water')).findByText('Water, 700 ml')).toBeTruthy();
    expect(calls(harness, 'hydration/entries/{id}/restorations')).toHaveLength(1);
  });

  it('shows an imported entry with its label, offers Delete and no field to change', async () => {
    const harness = createHarness();
    harness.api.tracking.importWater(TODAY, 6 * 60, 330);
    const user = openDay(harness, TODAY);
    await user.click(within(await section('Water')).getByRole('button', { name: /Water, 330 ml/ }));

    const edit = await sheet('Water entry');
    expect(within(edit).getByText('Imported entries can be deleted, not changed.')).toBeTruthy();
    expect(within(edit).getByText('Imported')).toBeTruthy();
    expect(within(edit).queryByRole('button', { name: 'Save' })).toBeNull();
    expect(within(edit).getByRole('button', { name: 'Delete' })).toBeTruthy();
  });

  it('changes a check-in and its note; the note is shown only in the day detail', async () => {
    const harness = createHarness();
    const user = openDay(harness, TODAY);
    await user.click(within(await section('Mood')).getByRole('button', { name: /Mood, / }));

    const edit = await sheet('Mood check-in');
    await user.click(await within(edit).findByLabelText('Very pleasant'));
    await user.type(within(edit).getByLabelText(/Note/), 'Long walk');
    await user.click(within(edit).getByRole('button', { name: 'Save' }));

    const mood = await section('Mood');
    expect(await within(mood).findByText('Long walk')).toBeTruthy();
    expect(within(mood).getByText(/Mood, Very pleasant/)).toBeTruthy();
    expect(calls(harness, 'mood/checkins/{id}:update')).toHaveLength(1);
  });

  it('changes a night with the sleep times as the person gave them', async () => {
    const harness = createHarness('empty');
    await harness.api.addSleep({ kind: 'night', onsetAt: `${YESTERDAY}T23:00:00+02:00`, wakeAt: `${TODAY}T07:00:00+02:00` }, 'k1');
    const user = openDay(harness, TODAY);
    await user.click(within(await section('Sleep')).getByRole('button', { name: /Night of/ }));

    const edit = await sheet('Night or nap');
    await setValue(within(edit).getByLabelText('Woke up, time'), '06:30');
    await user.click(within(edit).getByRole('button', { name: 'Save' }));

    expect(await within(await section('Sleep')).findByText(/23:00 to 06:30, 7 h 30 min/)).toBeTruthy();
    expect(calls(harness, 'sleep/episodes/{id}:update')).toHaveLength(1);
  });

  it('changes a meal from the same sheet as the food diary', async () => {
    const harness = createHarness('empty');
    await harness.api.addMeal({ mealType: 'lunch', occurredAt: `${YESTERDAY}T13:00:00+02:00`, description: 'Soup' }, 'k1');
    const user = openDay(harness, YESTERDAY);
    await user.click(within(await section('Food')).getByRole('button', { name: /Lunch at 13:00: Soup/ }));

    const edit = await screen.findByRole('form', { name: 'Change this meal' });
    await user.click(within(edit).getByLabelText('Dinner'));
    expect(harness.tg.mainButton.state).toMatchObject({ text: 'Save meal', visible: true });
    harness.tg.mainButton.press();

    expect(await within(await section('Food')).findByText(/Dinner at 13:00: Soup/)).toBeTruthy();
    expect(calls(harness, 'meals/{id}:update')).toHaveLength(1);
  });

  it('corrects a past dose to the time the person typed, with an Undo back to the time it had', async () => {
    const harness = createHarness();
    const user = openDay(harness, YESTERDAY);
    await user.click(await screen.findByRole('button', { name: 'Show earlier doses' }));
    await user.click(screen.getAllByRole('button', { name: /Medication C/ })[0]!);

    const dose = await sheet('Medication C');
    const field = await within(dose).findByLabelText('Taken at');
    expect((field as HTMLInputElement).value).toBe('07:34');
    await setValue(field, '08:05');
    await user.click(within(dose).getByRole('button', { name: 'Save the time' }));

    expect(await within(await sheet('Medication C')).findByText('Taken 08:05')).toBeTruthy();
    expect(harness.toasts.current?.message).toBe('Recorded as taken at 08:05');
    harness.toasts.current?.action?.run();
    expect(await within(await sheet('Medication C')).findByText('Taken 07:34')).toBeTruthy();
  });

  it('never fills in a taken time: a skipped dose starts empty and is not saved without one', async () => {
    const harness = createHarness();
    render(TodayScreen, { props: {}, context: harness.context });
    const user = userEvent.setup();
    await user.click(within(await section('Earlier (2)')).getByRole('button', { name: /Medication D/ }));

    const dose = await sheet('Medication D');
    const field = (await within(dose).findByLabelText('Taken at')) as HTMLInputElement;
    expect(field.value).toBe('');
    const before = calls(harness, 'occurrences/actions').length;
    await user.click(within(dose).getByRole('button', { name: 'Save the time' }));

    expect(within(dose).getByText('Enter the time you took it.')).toBeTruthy();
    expect(calls(harness, 'occurrences/actions')).toHaveLength(before);
    await user.click(within(dose).getByRole('button', { name: 'At scheduled time, 08:00' }));
    expect(field.value).toBe('08:00');
  });

  it('keeps the two languages of the edit sheets in step', () => {
    const keys = (catalogue: object) => Object.keys(catalogue).sort();
    expect(keys(editCatalogues.uk)).toEqual(keys(editCatalogues.en));
    setLocale('uk');
    try {
      const entry = { id: 'w-1', date: TODAY, time: '21:36', amountMl: 300, text: '300 мл' };
      render(DayRecords, {
        props: { tracking: { water: { entries: [entry], presetsMl: [] }, mood: OFF, sleep: OFF, food: OFF }, onChanged: () => {} },
        context: createHarness().context,
      });
      expect(screen.getByRole('region', { name: 'Вода' })).toBeTruthy();
    } finally {
      setLocale('en');
    }
  });
});
