<script lang="ts">
  import { useApp } from '../../app/context';
  import { useMainButton } from '../../app/main-button.svelte';
  import { t as en } from '../../i18n/index.svelte';
  import Field from '../../ui/Field.svelte';

  interface Props {
    busy: boolean;
    onAdd: (amountMl: number) => void;
    min: number;
    max: number;
  }

  let { busy, onAdd, min, max }: Props = $props();
  let typed = $state('');
  let error = $state<string | undefined>(undefined);

  function add(): void {
    const amount = Number(typed.trim());
    if (!Number.isInteger(amount) || amount < min || amount > max) {
      error = en.water.amountInvalid(min, max);
      return;
    }
    error = undefined;
    typed = '';
    onAdd(amount);
  }

  // While the amount is open it is the page's form, so MainButton adds it (MINI_APP 6.1; supervisor decision,
  // 2026-11-28); the preset amounts stay one tap each in the page.
  useMainButton(useApp().tg, { text: en.water.addOther, enabled: () => typed.trim() !== '', busy: () => busy, onPress: add });
</script>

<form
  id="water-other"
  class="form"
  onsubmit={(event) => {
    event.preventDefault();
    add();
  }}
  novalidate
>
  <Field id="water-amount" label={en.water.amount} help={en.water.amountHelp(min, max)} {error}>
    {#snippet children(attributes)}
      <input {...attributes} class="input numeric" inputmode="numeric" autocomplete="off" bind:value={typed} />
    {/snippet}
  </Field>
</form>

<style>
  .form {
    display: grid;
    gap: var(--dg-space-3);
    justify-items: start;
    inline-size: 100%;
  }
</style>
