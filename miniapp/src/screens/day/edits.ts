// One correction from the day detail (MINI_APP S-13, MA-DAY-2 to MA-DAY-4): the request carries the key made when the
// person saved, the outcome is said in a toast with an Undo, and the day is read again from the server, which is the
// authority (MA-DAY-3). An Undo is itself a request: the old values as a new correction, or the deleted entry brought
// back, so the record keeps what was there before (MA-DAY-4).
import { newIdempotencyKey, toApiError, type FieldError } from '../../api/client';
import type { AppContext } from '../../app/context';
import { errorText, fieldErrorText, t as en } from '../../i18n/index.svelte';
import { editCopy } from './copy';

export interface Correction<T> {
  /** The change, a delete or a restore, with the key made for it. */
  readonly run: (key: string) => Promise<T>;
  /** The request that takes it back, given what the change answered; absent when nothing can (a dose made taken). */
  readonly undo?: (result: T, key: string) => Promise<unknown>;
  readonly done: string;
  readonly undone: string;
}

type Shell = Pick<AppContext, 'tg' | 'toasts'>;

/** Runs the correction; answers the field errors to show, empty when it was saved or refused for another reason. */
export async function correct<T>(app: Shell, correction: Correction<T>, onChanged: () => void): Promise<readonly FieldError[]> {
  try {
    const result = await correction.run(newIdempotencyKey());
    app.tg.haptic('success');
    const undo = correction.undo;
    app.toasts.show(
      correction.done,
      undo && { label: en.common.undo, run: () => void takeBack(app, (key) => undo(result, key), correction.undone, onChanged) },
    );
    onChanged();
    return [];
  } catch (cause) {
    app.tg.haptic('error');
    const error = toApiError(cause);
    if (error.code === 'validation') return error.fields;
    // An entry changed or deleted elsewhere is gone from this sheet; the day is read again (MA-CONC-7).
    app.toasts.show(error.code === 'not_found' ? editCopy.gone : errorText(error.code));
    if (error.code === 'not_found') onChanged();
    return [];
  }
}

async function takeBack(app: Shell, run: (key: string) => Promise<unknown>, undone: string, onChanged: () => void): Promise<void> {
  try {
    await run(newIdempotencyKey());
    app.toasts.show(undone);
  } catch (cause) {
    app.tg.haptic('error');
    app.toasts.show(errorText(toApiError(cause).code));
  }
  onChanged();
}

/** The words for the error of a field, if the server named one; `overrides` replaces a code's general wording. */
export function errorOf(
  errors: readonly FieldError[],
  field: string,
  overrides: Readonly<Record<string, string>> = {},
): string | undefined {
  const found = errors.find((error) => error.field === field);
  return found && (overrides[found.code] ?? fieldErrorText(found.code));
}

const pad = (value: number): string => String(value).padStart(2, '0');

/** An instant as this device's wall clock, the way the time fields hold it (forms/instant makes the reverse). */
export function wallClockOf(instant: string): { readonly date: string; readonly time: string } {
  const at = new Date(instant);
  return {
    date: `${at.getFullYear()}-${pad(at.getMonth() + 1)}-${pad(at.getDate())}`,
    time: `${pad(at.getHours())}:${pad(at.getMinutes())}`,
  };
}
