import type { CreationMaterial, CreationState } from './creationApi';

export function systemSyncIssue(material: CreationMaterial): boolean {
  const p=material.processing;
  if (p && ['REJECTED','FAILED','MANUAL_REVIEW'].includes(p.reviewStatus)) return false;
  return !!p && (p.stage==='SYNC' || ['FAILED','UNCERTAIN','WAITING_AUTH','PAUSED','REJECTED'].includes(p.syncStatus)
    || p.components?.some(c=>['FAILED','UNCERTAIN','WAITING_AUTH','PAUSED','REJECTED'].includes(c.syncStatus)))
    || !!material.error && /千川|1511/.test(material.error);
}
export function materialFailed(material: CreationMaterial): boolean {
  if (systemSyncIssue(material)) return false;
  if (material.status === 'READY' && (!material.processing || material.processing.stage === 'READY')) return false;
  const p = material.processing;
  return material.status === 'FAILED' || !!p && [p.generationStatus, p.storageStatus, p.reviewStatus, p.syncStatus].some(s => ['FAILED', 'REJECTED', 'MANUAL_REVIEW'].includes(s));
}

export function materialFailureReason(material: CreationMaterial, state: CreationState): string {
  if (systemSyncIssue(material)) return '';
  const processing = material.processing;
  if (processing?.stage === 'REVIEW' && ['REJECTED','FAILED','MANUAL_REVIEW'].includes(processing.reviewStatus)) {
    const textFailed = processing.components?.some(c => c.component === 'TEXT' && ['REJECTED','FAILED','MANUAL_REVIEW'].includes(c.reviewStatus));
    return textFailed ? '标题质检失败' : '素材质检失败';
  }
  if (processing?.stage === 'GENERATION' || processing?.generationStatus === 'FAILED'
    || state.generationIssues?.some(i => i.materialId === material.id && !i.previewOnly)) return '生成失败';
  return material.error || processing?.message || (materialFailed(material) ? '素材处理未完成，暂未返回具体原因，可核查处理记录。' : '');
}

export function productHasFailure(state: CreationState, productId: string, type?: string): boolean {
  return activeGenerationIssues(state).some(i => !i.previewOnly && i.productId === productId && (!type || i.type === type))
    || state.materials.some(m => m.productId === productId && (!type || m.type === type) && materialFailed(m));
}

export function generationFailureRows(state: CreationState, productId: string, type: string) {
  const revision = state.materialRevision;
  const attached = revision?.status === 'FAILED' && state.materials.some(m => m.id === revision.sourceId);
  return activeGenerationIssues(state).filter(i => i.productId === productId && i.type === type
    && !(attached && i.slotId === 'revision:' + revision.requestId)
    && !state.materials.some(m => m.id === i.materialId));
}

export function activeGenerationIssues(state: CreationState) {
  return (state.generationIssues || []).filter(i => !i.materialId || !state.materials.some(m => m.id === i.materialId
    && (systemSyncIssue(m) || m.status === 'READY' && (!m.processing || m.processing.stage === 'READY'))));
}
