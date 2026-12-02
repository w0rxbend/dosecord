// The words of the day detail's lists and edit sheets (MINI_APP S-13). They live in the lazily loaded chunk of the day detail,
// not in the main catalogue, so the first screen does not carry them (MINI_APP 10.2); the pair follows the account's
// language like every other string (ROADMAP G2.22).
import { locale } from '../../i18n/index.svelte';

const en = {
  open: (text: string) => `Change: ${text}`,
  water: 'Water entry',
  mood: 'Mood check-in',
  sleep: 'Night or nap',
  meal: 'Meal',
  amount: 'Amount, ml',
  time: 'Time',
  valence: 'How it felt',
  note: 'Note',
  noteHelp: 'Only you see it. At most 500 characters.',
  save: 'Save',
  delete: 'Delete',
  close: 'Close',
  imported: 'Imported entries can be deleted, not changed.',
  changed: 'Entry changed',
  deleted: 'Entry deleted',
  restored: 'Entry back',
  undone: 'Change undone',
  gone: 'This entry was changed or removed elsewhere.',
  takenAt: 'Taken at',
  takenAtHelp: 'The time you took it. The app never fills it in for you.',
  atScheduled: (time: string) => `At scheduled time, ${time}`,
  saveTime: 'Save the time',
  correctedTo: (time: string) => `Recorded as taken at ${time}`,
  timeRequired: 'Enter the time you took it.',
  tooEarly: 'This is more than a day before the scheduled time.',
  noteTooLong: 'Use at most 500 characters',
  noWater: 'No water logged on this day.',
  noMood: 'No check-in on this day.',
  noSleep: 'No night logged for this day.',
  noFood: 'No meal logged on this day.',
  // A quantity starts with a digit ("250 ml", "12 fl oz"). A named drink already starts with its name.
  waterText: (text: string) => (/^\d/.test(text) ? `Water, ${text}` : text),
  moodText: (label: string) => `Mood, ${label}`,
};

type EditCopy = typeof en;

const uk: EditCopy = {
  open: (text: string) => `Змінити: ${text}`,
  water: 'Запис води',
  mood: 'Позначка настрою',
  sleep: 'Ніч або денний сон',
  meal: 'Прийом їжі',
  amount: 'Кількість, мл',
  time: 'Час',
  valence: 'Як почувалися',
  note: 'Нотатка',
  noteHelp: 'Бачите лише ви. Не більше 500 символів.',
  save: 'Зберегти',
  delete: 'Видалити',
  close: 'Закрити',
  imported: 'Імпортовані записи можна видалити, але не змінити.',
  changed: 'Запис змінено',
  deleted: 'Запис видалено',
  restored: 'Запис повернуто',
  undone: 'Зміну скасовано',
  gone: 'Цей запис змінено або видалено в іншому місці.',
  takenAt: 'Прийнято о',
  takenAtHelp: 'Час, коли ви прийняли. Застосунок ніколи не вписує його за вас.',
  atScheduled: (time: string) => `У запланований час, ${time}`,
  saveTime: 'Зберегти час',
  correctedTo: (time: string) => `Записано як прийняте о ${time}`,
  timeRequired: 'Вкажіть час, коли ви прийняли.',
  tooEarly: 'Це більше ніж за добу до запланованого часу.',
  noteTooLong: 'Не більше 500 символів',
  noWater: 'Цього дня воду не записано.',
  noMood: 'Цього дня позначок настрою немає.',
  noSleep: 'Для цього дня ніч не записано.',
  noFood: 'Цього дня прийомів їжі не записано.',
  waterText: (text: string) => (/^\d/.test(text) ? `Вода, ${text}` : text),
  moodText: (label: string) => `Настрій, ${label}`,
};

const catalogues: Readonly<Record<'en' | 'uk', EditCopy>> = { en, uk };

/** The edit sheets' words in the current language; read on every access, so a language switch shows at once. */
export const editCopy: EditCopy = new Proxy({} as EditCopy, {
  get: (_target, key) => Reflect.get(catalogues[locale()], key),
});

/** Both catalogues, for the test that keeps them in step. */
export const editCatalogues = catalogues;
