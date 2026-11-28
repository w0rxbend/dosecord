<script lang="ts">
  import { untrack } from 'svelte';
  import type { FieldError } from '../../api/client';
  import type { Meal } from '../../api/types';
  import { useApp } from '../../app/context';
  import { localInstant } from '../../forms/instant';
  import MealForm from '../food/MealForm.svelte';
  import { editDraft, type MealDraft } from '../food/meal';
  import { editCopy } from './copy';
  import { correct } from './edits';

  interface Props {
    meal: Meal;
    onChanged: () => void;
    onClose: () => void;
  }

  let { meal, onChanged, onClose }: Props = $props();
  const app = useApp();
  // The meal sheet of the food diary, the same fields and checks (MINI_APP 7.8, MA-DAY-2).
  const initial = untrack(() => meal);
  let busy = $state(false);
  let errors = $state<readonly FieldError[]>([]);

  async function save(draft: MealDraft): Promise<void> {
    busy = true;
    const description = draft.description.trim();
    const input = { mealType: draft.mealType, occurredAt: localInstant(draft.date, draft.time), description };
    const before = { mealType: initial.mealType, occurredAt: initial.occurredAt, description: initial.description };
    errors = await correct(
      app,
      {
        run: (key) => app.api.changeMeal(initial.id, input, key),
        undo: (changed, key) => app.api.changeMeal(changed.meal.id, before, key),
        done: editCopy.changed,
        undone: editCopy.undone,
      },
      onChanged,
    );
    busy = false;
  }
</script>

<MealForm draft={editDraft(initial)} {busy} {errors} onSave={(draft) => void save(draft)} onCancel={onClose} />
