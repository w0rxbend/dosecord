import { afterEach, describe, expect, it } from 'vitest';
import { setLocale } from '../../i18n/index.svelte';
import { catalogues, rt } from './copy';

/** Every leaf with its path: strings, string arrays, and functions called with sample arguments. */
function leaves(value: unknown, path = ''): Array<[string, unknown]> {
  if (typeof value === 'string') return [[path, value]];
  if (Array.isArray(value)) return value.map((item, index) => [`${path}[${index}]`, item] as [string, unknown]);
  if (typeof value === 'function') {
    const samples = ['3', '7', 'chat'];
    return [[`${path}()`, (value as (...args: unknown[]) => unknown)(...samples.slice(0, value.length))]];
  }
  if (typeof value === 'object' && value !== null) {
    return Object.entries(value).flatMap(([key, child]) => leaves(child, path ? `${path}.${key}` : key));
  }
  return [[path, value]];
}

describe('the copy of the Reminders screen (ROADMAP G2.22)', () => {
  afterEach(() => setLocale('en'));
  const { en, uk } = catalogues;

  it('has every English key in Ukrainian, translated, with the same numbers', () => {
    expect(leaves(uk).map(([path]) => path)).toEqual(leaves(en).map(([path]) => path));
    const english = new Map(leaves(en));
    const untranslated = leaves(uk).filter(([path, text]) => text === english.get(path) || !/\p{Script=Cyrillic}/u.test(String(text)));
    expect(untranslated).toEqual([]);
    const numbers = (text: unknown) => String(text).match(/\d+/g)?.sort() ?? [];
    expect(leaves(uk).filter(([path, text]) => numbers(text).join() !== numbers(english.get(path)).join())).toEqual([]);
  });

  it('follows the account language', () => {
    expect(rt.title).toBe('Reminders');
    setLocale('uk');
    expect(rt.title).toBe('Нагадування');
    expect(rt.medication(3)).toBe('3 розклади ліків');
  });
});
