interface GenerationDraft {
  products: { qcProductId: string }[];
  generationSelection?: string[] | null;
  generationPendingProductIds?: string[];
  generationStatus: string;
  generationProductIds: string[];
  materials: { productId?: string; status?: string }[];
  generationAdditions?: { productId: string; status: string }[];
}

interface SelectionState {
  batchPreviewReady?: boolean;
  productSelectionLocked?: boolean;
  supportRedoActive?: boolean;
  generationStatus: string;
  materials: { status: string }[];
  generationAdditions?: { status: string }[];
  materialRevision?: { requestId: string; sourceId: string; status: string } | null;
  materialEdit?: { status: string } | null;
  generationCounts?: unknown[];
}
const activeGeneration = new Set(['QUEUED','SUBMITTING','SENDING','RUNNING','IMPORTING','REVISING','UNCERTAIN']);
const activeAdditionStatuses = new Set([...activeGeneration, 'UNKNOWN', 'RESERVED', 'ACCEPTED', 'PROCESSING']);
export function activeGenerationAddition<T extends { status: string }>(state: { generationAdditions?: T[] }): T | undefined {
  return state.generationAdditions?.slice().reverse().find(addition => activeAdditionStatuses.has(addition.status));
}
export function materialRevisionProgress(state: Pick<SelectionState, 'generationStatus' | 'generationAdditions' | 'materialRevision'>) {
  const revision = state.materialRevision;
  if (!revision?.requestId || !revision.sourceId || activeGenerationAddition(state)) return;
  const { sourceId, status } = revision;
  const phase = state.generationStatus;
  // The engine's revision can finish before the app imports the new version.
  // During import the counters can describe the original batch, not this revision.
  if (status === 'SUCCEEDED' && (phase === 'RUNNING' || phase === 'IMPORTING')) return { sourceId, label: '正在准备新版本' };
  if (status === 'UNCERTAIN' && (phase === 'REVISING' || phase === 'UNCERTAIN')) return { sourceId, label: '本次生成结果待确认' };
  if (phase === 'REVISING' && ['RESERVED', 'SENDING', 'CONFIRMED'].includes(status)) return { sourceId, label: '正在重新生成' };
}
export function batchGenerationRunning(state: SelectionState, localAddition = false): boolean {
  // A single add may still be posting or showing its result while the aggregate reflects a previous batch.
  if (state.batchPreviewReady || localAddition || state.supportRedoActive || activeGenerationAddition(state)) return false;
  return !materialRevisionProgress(state) && activeGeneration.has(state.generationStatus) && state.generationStatus !== 'REVISING'
    && !(state.generationCounts?.length === 1 && state.materials.length > 0);
}
export function productSelectionLocked(state?: SelectionState): boolean {
  return !!state && (state.productSelectionLocked === true || activeGeneration.has(state.generationStatus)
    || state.materials.some(material => material.status === 'PROCESSING')
    || !!activeGenerationAddition(state)
    || !!state.materialEdit && !['SUCCEEDED','FAILED'].includes(state.materialEdit.status));
}

export function hasGenerationDecision(state: GenerationDraft): boolean {
  if (state.generationPendingProductIds?.length) return false;
  return Array.isArray(state.generationSelection) || state.generationStatus !== 'NONE'
    || state.generationProductIds.length > 0 || state.materials.length > 0;
}

/** A previous visit or an empty generation choice is not evidence of material preparation. */
export function generationPromptProductIds(state: GenerationDraft): string[] {
  const prepared = new Set([
    ...state.materials.flatMap(m => m.productId ? [m.productId] : []),
    ...(state.generationSelection || []), ...state.generationProductIds,
    ...(state.generationAdditions || []).map(a => a.productId),
  ]);
  return state.products.filter(p => !prepared.has(p.qcProductId)).map(p => p.qcProductId);
}

export function shouldPromptGeneration(state: GenerationDraft): boolean {
  if(activeGeneration.has(state.generationStatus) || activeGenerationAddition(state)
    || state.materials.some(m => m.status === 'PROCESSING'))return false;
  return generationPromptProductIds(state).length > 0;
}

export function selectedGenerationProducts(state: GenerationDraft): string[] {
  return generationPromptProductIds(state);
}
