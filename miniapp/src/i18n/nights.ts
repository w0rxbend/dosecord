// The fixed words of the Nights view of the Sleep screen (MINI_APP 7.10; supervisor decision, 2026-11-28), in both
// shipped languages. They live apart from the catalogues so that they load with the Sleep chunk, not with the initial
// JavaScript (MINI_APP 10.2); every other word of the view is the server's.
import { locale, type Locale } from './index.svelte';

interface NightsWords {
  readonly title: string;
  readonly loading: string;
  readonly table: string;
  readonly night: string;
  readonly bedtime: string;
  readonly wake: string;
  readonly length: string;
  readonly naps: string;
  readonly axis: string;
  readonly text: string;
}

const words: Readonly<Record<Locale, NightsWords>> = {
  en: {
    title: 'Last 30 nights',
    loading: 'Loading the nights',
    table: 'Nights, oldest first',
    night: 'Night of',
    bedtime: 'Bedtime',
    wake: 'Wake time',
    length: 'Length',
    naps: 'Naps',
    axis: 'From 18:00 to 12:00; a dot is a nap that day',
    text: 'Text of the nights',
  },
  uk: {
    title: 'Останні 30 ночей',
    loading: 'Завантаження ночей',
    table: 'Ночі, від найдавнішої',
    night: 'Ніч на',
    bedtime: 'Відхід до сну',
    wake: 'Підйом',
    length: 'Тривалість',
    naps: 'Денний сон',
    axis: 'Від 18:00 до 12:00; крапка — денний сон того дня',
    text: 'Текст ночей',
  },
};

/** The words of the current language. */
export const nightsWords = (): NightsWords => words[locale()];
