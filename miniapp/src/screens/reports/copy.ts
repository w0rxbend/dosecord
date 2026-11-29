// The words of the record summary's choices (MINI_APP S-14, VISUALS DOC-01 version 2). They live in the lazily loaded
// chunk of the reports screen, not in the main catalogue, so the first screen does not carry them (MINI_APP 10.2); the
// pair follows the account's language like every other string (ROADMAP G2.22).
import { locale } from '../../i18n/index.svelte';

const en = {
  period: 'Period',
  month: 'A month',
  monthLabel: 'Month',
  includeNames: 'Include medication names',
  includeNamesHelp: 'Discreet reminders are on, so the file numbers your medications unless you include their names.',
  makeSummary: 'Make record summary',
};

type SummaryCopy = typeof en;

const uk: SummaryCopy = {
  period: 'Період',
  month: 'Місяць',
  monthLabel: 'Місяць',
  includeNames: 'Додати назви ліків',
  includeNamesHelp: 'Стримані нагадування увімкнено, тож у файлі ліки пронумеровано, якщо не додати їхні назви.',
  makeSummary: 'Створити зведення записів',
};

const catalogues: Readonly<Record<'en' | 'uk', SummaryCopy>> = { en, uk };

/** The summary form's words in the current language; read on every access, so a language switch shows at once. */
export const summaryCopy: SummaryCopy = new Proxy({} as SummaryCopy, {
  get: (_target, key) => Reflect.get(catalogues[locale()], key),
});
