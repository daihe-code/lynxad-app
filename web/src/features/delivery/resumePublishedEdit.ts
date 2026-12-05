import type { CreationState } from './creationApi';
import type { PlanWorkspaceStep } from './planEditStep';

type Original = Pick<CreationState, 'contentEditDraftId' | 'accountId' | 'awemeId'>;
type SavedDraft = Pick<CreationState, 'planId' | 'contentEdit' | 'accountId' | 'awemeId'>;

/** Related live plans can share a source snapshot, but a working edit targets one plan. */
export function resumePublishedEdit(physicalPlanId: string, original: Original, draft: SavedDraft,
  previousStep?: PlanWorkspaceStep): { draftId: string; step: 1 | 3 } | undefined {
  const edit = draft.contentEdit;
  if (!original.contentEditDraftId || draft.planId !== original.contentEditDraftId || !edit ||
      edit.targetPlanId !== physicalPlanId || draft.accountId !== original.accountId || draft.awemeId !== original.awemeId) return;
  if (!['DRAFT', 'SAVING', 'UNCERTAIN'].includes(edit.status)) return;
  return { draftId: draft.planId, step: edit.status === 'DRAFT' && previousStep === 1 ? 1 : 3 };
}
