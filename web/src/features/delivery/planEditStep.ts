export type PlanWorkspaceStep = 1 | 2 | 3 | 4;
type WorkspaceMode = 'view' | 'edit' | 'transfer';
export type PlanEditStepScope = { tenantId: string; userId: string; planId: string };
type StepStorage = Pick<Storage, 'getItem' | 'setItem'>;

export function parsePlanWorkspaceStep(value: unknown): PlanWorkspaceStep | undefined {
  if (value === '1' || value === '2' || value === '3' || value === '4') return Number(value) as PlanWorkspaceStep;
}

function key(scope: PlanEditStepScope) {
  const ids = [scope.tenantId, scope.userId, scope.planId];
  if (ids.every(id => typeof id === 'string' && !!id.trim() && id.length <= 128)) {
    return 'lynx.plan-edit.step.v1:' + encodeURIComponent(JSON.stringify(ids));
  }
}

/** Navigation preference only: no settings, draft contents or credentials are persisted. */
export function readPlanEditStep(scope: PlanEditStepScope, storage?: StepStorage): PlanWorkspaceStep | undefined {
  const id = key(scope);
  if (!id) return;
  try { return parsePlanWorkspaceStep((storage ?? window.localStorage).getItem(id)); }
  catch { /* Storage is optional; the editor can still open the result. */ }
}

export function rememberPlanEditStep(scope: PlanEditStepScope, step: PlanWorkspaceStep, storage?: StepStorage): void {
  const id = key(scope);
  if (!id) return;
  try { (storage ?? window.localStorage).setItem(id, String(step)); }
  catch { /* Do not affect editing or navigation when local storage is unavailable. */ }
}

export function resolvePlanWorkspaceStep(options: { requested: unknown; mode: WorkspaceMode; published: boolean;
  archived: boolean; lastEdited?: PlanWorkspaceStep; unfinishedEdit?: 1 | 3; viewDefault: PlanWorkspaceStep }): PlanWorkspaceStep {
  const explicit = parsePlanWorkspaceStep(options.requested);
  if (explicit) return explicit;
  if (options.mode === 'transfer' || (options.mode === 'edit' && options.archived)) return 2;
  if (options.mode === 'edit' && options.published) return options.unfinishedEdit ?? options.lastEdited ?? 4;
  return options.viewDefault;
}
