<script lang="ts">
  import type { DrinkKind } from '../../api/types';
  import { t as en } from '../../i18n/index.svelte';

  interface Props {
    readonly drink: DrinkKind;
    readonly onPick: (drink: DrinkKind) => void;
  }

  let { drink, onPick }: Props = $props();

  const kinds = ['water', 'tea', 'coffee', 'juice', 'milk', 'soft_drink', 'other'] as const;
</script>

<fieldset class="drinks">
  <legend class="visually-hidden">{en.water.drink}</legend>
  {#each kinds as kind (kind)}
    <label class="btn" class:btn-filled={drink === kind}>
      <input type="radio" name="water-drink" value={kind} checked={drink === kind} onchange={() => onPick(kind)} />
      <span>{en.water.drinks[kind]}</span>
    </label>
  {/each}
</fieldset>

<style>
  .drinks {
    grid-column: 1 / -1;
    display: flex;
    flex-wrap: wrap;
    gap: var(--dg-space-2);
    margin: 0;
    padding: 0;
    border: 0;
  }

  .drinks label {
    position: relative;
  }

  .drinks input {
    position: absolute;
    inset: 0;
    margin: 0;
    opacity: 0;
    cursor: pointer;
  }

  .drinks input:focus-visible + span {
    outline: 2px solid var(--dg-focus);
    outline-offset: 2px;
  }
</style>
