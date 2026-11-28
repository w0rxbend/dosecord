// The day detail's edit sheets as one lazily loaded chunk: the entry lists and the dose correction share it, so the
// first screen names one chunk for both (MINI_APP 10.2, MA-PERF-1).
export { default as DayRecords } from './DayRecords.svelte';
export { default as DoseCorrection } from './DoseCorrection.svelte';
