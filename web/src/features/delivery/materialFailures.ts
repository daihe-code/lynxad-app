import type { CreationMaterial, CreationState, PublishedVideoAudit } from './creationApi';

export const videoDoesNotMeetRules = (material:CreationMaterial, audit?:PublishedVideoAudit) =>
  material.type==='VIDEO' && audit==='REJECT';

export function titleAwaitingReview(material:CreationMaterial):boolean {
  return !!material.processing?.components?.some(c=>c.component==='TEXT' && c.reviewStatus==='MANUAL_REVIEW');
}

/** Presentation only: a shared title awaiting review must not colour a ready visual red. */
export function onlyTitleAwaitingReview(material:CreationMaterial):boolean {
  const p=material.processing;
  if(material.status!=='READY'||material.error||p?.stage!=='REVIEW'||p.storageStatus!=='SUCCEEDED'
      ||p.syncStatus!=='SUCCEEDED'||!titleAwaitingReview(material))return false;
  const visual=p.components.filter(c=>c.component!=='TEXT');
  return visual.length>0 && visual.every(c=>['SUCCEEDED','NOT_REQUIRED'].includes(c.reviewStatus));
}

export function systemSyncIssue(material: CreationMaterial): boolean {
  const p=material.processing;
  if (p && ['REJECTED','FAILED'].includes(p.reviewStatus)) return false;
  return !!p && (p.stage==='SYNC' || ['FAILED','UNCERTAIN','WAITING_AUTH','PAUSED','REJECTED'].includes(p.syncStatus)
    || p.components?.some(c=>['FAILED','UNCERTAIN','WAITING_AUTH','PAUSED','REJECTED'].includes(c.syncStatus)))
    || !!material.error && /千川|1511/.test(material.error);
}
export function materialFailed(material: CreationMaterial, audit?:PublishedVideoAudit): boolean {
  if(videoDoesNotMeetRules(material,audit))return true;
  if(onlyTitleAwaitingReview(material))return false;
  if (systemSyncIssue(material)) return false;
  if (material.status === 'READY' && (!material.processing || material.processing.stage === 'READY')) return false;
  const p = material.processing;
  return material.status === 'FAILED' || !!p && [p.generationStatus, p.storageStatus, p.reviewStatus, p.syncStatus].some(s => ['FAILED', 'REJECTED'].includes(s));
}

export function materialFailureReason(material: CreationMaterial, state: CreationState): string {
  if (systemSyncIssue(material)) return '';
  const issue = state.generationIssues?.find(i => i.materialId === material.id);
  return material.error || issue?.message || material.processing?.message || (materialFailed(material) ? '素材处理未完成，暂未返回具体原因，可核查处理记录。' : '');
}

export function productHasFailure(state: CreationState, productId: string, type?: string, audits:Record<string,PublishedVideoAudit>={}): boolean {
  return activeGenerationIssues(state).some(i => !i.previewOnly && i.productId === productId && (!type || i.type === type))
    || state.materials.some(m => m.productId === productId && (!type || m.type === type) && materialFailed(m,audits[m.id]));
}

export function generationFailureRows(state: CreationState, productId: string, type: string) {
  return activeGenerationIssues(state).filter(i => i.productId === productId && i.type === type
    && !state.materials.some(m => m.id === i.materialId));
}

export function activeGenerationIssues(state: CreationState) {
  return (state.generationIssues || []).filter(i => !i.materialId || !state.materials.some(m => m.id === i.materialId
    && (systemSyncIssue(m) || onlyTitleAwaitingReview(m) || m.status === 'READY' && (!m.processing || m.processing.stage === 'READY'))));
}
