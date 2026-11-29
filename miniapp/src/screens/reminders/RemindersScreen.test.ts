import { render, screen, within } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { createHarness, type Harness } from '../../test/harness';
import RemindersScreen from './RemindersScreen.svelte';

function open(harness: Harness) {
  render(RemindersScreen, { context: harness.context });
  return userEvent.setup();
}

describe('Reminders', () => {
  it('lists every kind as off, with nothing preselected and nothing saved by a preview', async () => {
    const harness = createHarness();
    const user = open(harness);

    expect(await screen.findByText(/Water: Off/)).toBeTruthy();
    expect(within(screen.getByRole('group', { name: /^Water/ })).queryByRole('button', { name: 'Turn on' })).toBeNull();
    await user.click(screen.getByRole('radio', { name: 'Work hours, every 30 min' }));

    expect(screen.getByRole('status').textContent).toContain('Next:');
    expect(harness.api.calls).not.toContain('reminders/plans:create');
  });

  it('turns a preset on with an idempotency key, then shows it in the hub and the timeline', async () => {
    const harness = createHarness();
    const user = open(harness);

    await user.click(await screen.findByRole('radio', { name: 'Work hours, every 30 min' }));
    await user.click(within(screen.getByRole('group', { name: /^Water/ })).getByRole('button', { name: 'Turn on' }));

    expect(await screen.findByText(/Water: Work hours, every 30 min/)).toBeTruthy();
    expect(harness.api.calls).toContain('reminders/plans:create');
    expect(screen.getAllByText(/Work hours, every 30 min/).length).toBeGreaterThan(1);
    await user.click(within(screen.getByRole('group', { name: /^Water/ })).getByRole('button', { name: 'Turn off' }));
    expect(await screen.findByText(/Water: Off/)).toBeTruthy();
  });

  it('pauses every prompt and says medication reminders are not affected', async () => {
    const harness = createHarness();
    const user = open(harness);

    await user.click(await screen.findByRole('button', { name: 'Pause 1 h' }));

    expect(await screen.findByRole('button', { name: 'Resume' })).toBeTruthy();
    expect(screen.getByText('Medication reminders are not affected.')).toBeTruthy();
  });

  it('lists every kind of reminder with its next time, the medication schedules, quiet hours and the day', async () => {
    const harness = createHarness();
    open(harness);

    expect(await screen.findByText(/Everything Dosegram reminds you of, with times in Europe\/Kyiv/)).toBeTruthy();
    for (const name of ['Water', 'Mood', 'Bedtime', 'Morning', 'Meals', 'Weekly summary', 'Monthly summary', 'Morning summary']) {
      expect(screen.getByText(new RegExp(`^\\s*${name}: Off`))).toBeTruthy();
    }
    expect(screen.getByRole('link', { name: /^2 medication schedules/ }).getAttribute('href')).toBe('/meds');
    expect(screen.getByRole('link', { name: /^Quiet hours/ }).textContent).toContain('22:00 to 07:00');
    expect(screen.getByRole('link', { name: /^Your day/ }).getAttribute('href')).toBe('/settings/day');
    expect(harness.tg.mainButton.state.visible).toBe(false);
  });

  it('sets the morning summary to the minute, shows its next time, and refuses a time in quiet hours', async () => {
    const harness = createHarness();
    const user = open(harness);

    const time = (await screen.findByLabelText('Time')) as HTMLInputElement;
    await user.clear(time);
    await user.type(time, '23:30');
    expect(screen.getByText('This time is inside your quiet hours, so the summary would never come.')).toBeTruthy();
    const summary = screen.getByRole('group', { name: /^Morning summary/ });
    expect((within(summary).getByRole('button', { name: 'Turn on' }) as HTMLButtonElement).disabled).toBe(true);

    await user.clear(time);
    await user.type(time, '07:45');
    await user.click(within(summary).getByRole('button', { name: 'Turn on' }));

    expect(await screen.findByText(/Morning summary: Every day at 07:45/)).toBeTruthy();
    expect(screen.getByRole('group', { name: /^Morning summary/ }).textContent).toMatch(/Next \S+ 07:45/);
    expect(harness.api.calls).toContain('reminders/plans:create');
    expect(within(screen.getByRole('group', { name: /^Morning summary/ })).getByRole('button', { name: 'Save time' })).toBeTruthy();
  });

  it('turns on a custom water interval, a weekly summary and bedtime from their blocks', async () => {
    const harness = createHarness();
    const user = open(harness);

    const water = await screen.findByRole('group', { name: /^Water/ });
    await user.click(within(water).getByRole('radio', { name: 'Custom interval' }));
    const every = within(water).getByLabelText('Every, in minutes');
    await user.clear(every);
    await user.type(every, '10');
    expect((within(water).getByRole('button', { name: 'Turn on' }) as HTMLButtonElement).disabled).toBe(true);
    await user.clear(every);
    await user.type(every, '45');
    await user.click(within(water).getByRole('button', { name: 'Turn on' }));
    expect(await screen.findByText(/Water: Custom interval/)).toBeTruthy();

    const weekly = screen.getByRole('group', { name: /^Weekly summary/ });
    await user.click(within(weekly).getByRole('radio', { name: 'Monday at 09:00' }));
    await user.click(within(weekly).getByRole('button', { name: 'Turn on' }));
    expect(await screen.findByText(/Weekly summary: Monday at 09:00/)).toBeTruthy();

    const bedtime = screen.getByRole('group', { name: /^Bedtime/ });
    await user.click(within(bedtime).getByRole('radio', { name: '30 min before bedtime' }));
    await user.click(within(bedtime).getByRole('button', { name: 'Turn on' }));
    expect(await screen.findByText(/Bedtime: 30 min before bedtime/)).toBeTruthy();
  });

  it('shows quiet hours turned off as off', async () => {
    const harness = createHarness();
    const read = await harness.api.notificationSettings();
    await harness.api.saveNotificationSettings({ discreet: false }, read.version);
    open(harness);

    expect((await screen.findByRole('link', { name: /^Quiet hours/ })).textContent).toContain('Off');
  });
});
