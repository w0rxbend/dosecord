<script lang="ts">
  import { t as en } from '../../i18n/index.svelte';
  import OtherAmountForm from './OtherAmountForm.svelte';

  interface Props {
    busy: boolean;
    onAdd: (amountMl: number) => void;
    min?: number;
    max?: number;
  }

  let { busy, onAdd, min = 1, max = 5000 }: Props = $props();
  let open = $state(false);
</script>

<!-- "Other amount": a typed whole number of millilitres, checked here and again by the server. -->
<div class="other">
  <button type="button" class="btn btn-tinted" aria-expanded={open} aria-controls="water-other" onclick={() => (open = !open)}>
    {en.water.other}
  </button>
  {#if open}
    <OtherAmountForm
      {busy}
      {min}
      {max}
      onAdd={(amount) => {
        open = false;
        onAdd(amount);
      }}
    />
  {/if}
</div>

<style>
  .other {
    grid-column: 1 / -1;
    display: grid;
    gap: var(--dg-space-3);
    justify-items: start;
  }
</style>
