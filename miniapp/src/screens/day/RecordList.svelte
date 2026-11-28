<script lang="ts" module>
  /** One entry of a day as its list shows it: the server's words, and what the row needs beside them. */
  export interface RecordItem {
    readonly id: string;
    readonly time?: string;
    readonly text: string;
    readonly detail?: string;
    readonly imported?: boolean;
    readonly blobState?: string;
    /** Opens the entry's edit sheet. */
    readonly open: () => void;
  }
</script>

<script lang="ts">
  import { useApp } from '../../app/context';
  import MoodBlob from '../../charts/MoodBlob.svelte';
  import type { MoodAssets } from '../../state/mood-assets';
  import ImportedMark from '../../ui/ImportedMark.svelte';

  interface Props {
    id: string;
    title: string;
    empty: string;
    items: readonly RecordItem[];
    link: { readonly label: string; readonly path: string };
    assets?: MoodAssets;
  }

  let { id, title, empty, items, link, assets }: Props = $props();
  const { router } = useApp();
</script>

<!-- One domain of the day detail: every entry in time order, each a row that opens its edit sheet (MA-DAY-1, MA-DAY-2). -->
<section class="section" aria-labelledby={id}>
  <h2 class="section-title" {id}>{title}</h2>
  <div class="section-body card">
    {#if items.length === 0}
      <p class="muted pad">{empty}</p>
    {:else}
      <ul>
        {#each items as item (item.id)}
          <li>
            <button type="button" class="row" onclick={item.open}>
              {#if assets && item.blobState}<MoodBlob asset={assets.asset} stateId={item.blobState} size={32} />{/if}
              {#if item.time}<span class="time numeric">{item.time}</span>{/if}
              <span class="text">
                <span>{item.text}</span>
                {#if item.detail}<span class="muted detail">{item.detail}</span>{/if}
              </span>
              {#if item.imported}<ImportedMark />{/if}
              <svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="M9 5l7 7-7 7" /></svg>
            </button>
          </li>
        {/each}
      </ul>
    {/if}
    <a
      class="link pad"
      href={router.hrefFor(link.path)}
      onclick={(event) => {
        event.preventDefault();
        void router.navigate(link.path);
      }}>{link.label}</a
    >
  </div>
</section>

<style>
  .card {
    display: grid;
    gap: var(--dg-space-2);
    padding-block: var(--dg-space-2);
  }

  .row {
    display: flex;
    align-items: center;
    gap: var(--dg-space-3);
    inline-size: 100%;
    min-block-size: var(--dg-target);
    padding-inline: var(--dg-space-4) var(--dg-space-2);
    border: 0;
    background: none;
    color: inherit;
    font: inherit;
    text-align: start;
    cursor: pointer;
  }

  .time {
    color: var(--dg-text-muted);
  }

  .text {
    display: grid;
    flex: 1;
  }

  .detail {
    overflow-wrap: anywhere;
  }

  svg {
    flex: none;
    fill: none;
    stroke: currentColor;
    stroke-width: 2;
    color: var(--dg-text-muted);
  }
</style>
