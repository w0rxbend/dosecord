<script lang="ts">
  import type { Choice } from '../../api/types';

  // One single-choice setting as a titled section with a select (MA-SET-1). `placeholder` is shown, and cannot be
  // chosen, while the setting has no value: the region of an account created before onboarding asked it (G2.8).
  interface Props {
    readonly id: string;
    readonly title: string;
    readonly value: string | undefined;
    readonly choices: readonly Choice[];
    readonly placeholder?: string;
    readonly onchange: (value: string) => void;
  }

  const { id, title, value, choices, placeholder, onchange }: Props = $props();
</script>

<section class="section" aria-labelledby={id}>
  <h2 class="section-title" {id}>{title}</h2>
  <div class="section-body pad">
    <label class="visually-hidden" for={`${id}-choice`}>{title}</label>
    <select id={`${id}-choice`} class="input" value={value ?? ''} onchange={(event) => onchange(event.currentTarget.value)}>
      {#if value === undefined && placeholder}<option value="" disabled>{placeholder}</option>{/if}
      {#each choices as choice (choice.value)}<option value={choice.value}>{choice.label}</option>{/each}
    </select>
  </div>
</section>
