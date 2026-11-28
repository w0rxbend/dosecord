<script lang="ts">
  import type { Snippet } from 'svelte';
  import ImportedMark from '../../ui/ImportedMark.svelte';
  import { editCopy } from './copy';

  interface Props {
    title: string;
    /** The entry in the server's words, as the list shows it. */
    summary: string;
    /** An imported entry is deleted, never changed (PRODUCT_SPEC R-IMX-10). */
    imported: boolean;
    busy: boolean;
    onDelete: () => void;
    onClose: () => void;
    children: Snippet;
  }

  let { title, summary, imported, busy, onDelete, onClose, children }: Props = $props();
  let heading = $state<HTMLHeadingElement | undefined>(undefined);

  // The sheet takes the focus when it opens, so a keyboard or screen reader lands on what was tapped (MA-A11Y-2).
  $effect(() => heading?.focus());
</script>

<!-- The edit sheet of one entry of the day detail (MINI_APP S-13, MA-DAY-2): the same fields as its domain screen. -->
<div class="section" role="dialog" aria-labelledby="entry-sheet-title">
  <div class="section-body pad sheet">
    <h2 id="entry-sheet-title" tabindex="-1" bind:this={heading}>{title}</h2>
    <p class="summary">{summary}{#if imported}<ImportedMark />{/if}</p>
    {#if imported}
      <p class="muted">{editCopy.imported}</p>
    {:else}
      {@render children()}
    {/if}
    <div class="btn-row">
      <button type="button" class="btn btn-tinted" disabled={busy} onclick={onDelete}>{editCopy.delete}</button>
      <button type="button" class="btn" onclick={onClose}>{editCopy.close}</button>
    </div>
  </div>
</div>

<style>
  .sheet {
    display: grid;
    gap: var(--dg-space-3);
  }

  h2 {
    font-size: var(--dg-text-title);
  }

  .summary {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: var(--dg-space-2);
  }
</style>
