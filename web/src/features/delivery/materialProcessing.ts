import type { CreationMaterial, CreationState } from './creationApi';
import { systemSyncIssue } from './materialFailures.ts';
export function processingLabel(status?: string): string {
  return ({SUCCEEDED:'完成',NOT_REQUIRED:'无需处理',PENDING:'等待中',RUNNING:'处理中',FAILED:'失败',
    REJECTED:'未通过',UNCERTAIN:'结果待确认',WAITING_AUTH:'等待授权',PAUSED:'已暂停',UNKNOWN:'待核验'} as Record<string,string>)[status || 'UNKNOWN'] || '待核验';
}
export function materialIsReady(material: CreationMaterial): boolean {
  return material.status === 'READY' && (!material.processing || material.processing.stage === 'READY');
}
export function compositionMediaIsReady(state:CreationState):boolean {
  // Don't silently submit a smaller selection than the one being previewed.
  if (pendingMedia(state).length) return false;
  const retained=state.contentEdit?.retainedMaterialIds;
  const ready=(m:CreationMaterial)=>{
    if(!retained)return materialIsReady(m);
    if(retained.includes(m.id)||materialIsReady(m))return true;
    const p=m.processing;
    if(m.status!=='READY'||m.error||p?.stage!=='REVIEW'||p.storageStatus!=='SUCCEEDED'||p.syncStatus!=='SUCCEEDED'
      ||!p.components.some(c=>c.component==='TEXT'))return false;
    if(['REJECTED','FAILED','MANUAL_REVIEW'].includes(p.reviewStatus))return false;
    const visual=p.components.filter(c=>c.component!=='TEXT');
    return visual.length>0&&visual.every(c=>['SUCCEEDED','NOT_REQUIRED'].includes(c.reviewStatus));
  };
  return state.materials.length>0 && state.materials.every(ready)
    &&state.products.every(p=>state.materials.some(m=>m.productId===p.qcProductId&&ready(m)));
}
/** Row presentation only; platform delivery decisions do not describe preview availability. */
export function materialDisplayIsReady(material:CreationMaterial):boolean {
  return materialIsReady(material) || generatedPreview(material);
}
function generatedPreview(m:CreationMaterial):boolean {
  const p=m.processing;
  return !!m.engineMaterialId && p?.stage==='SYNC' && p.generationStatus==='SUCCEEDED'
    && p.storageStatus==='SUCCEEDED' && p.reviewStatus==='SUCCEEDED';
}
export function materialHasPreview(material: CreationMaterial): boolean {
  return !!(material.posterUrl || material.imageUrls?.length || (material.type === 'VIDEO' && material.previewUrl));
}
export function canPreviewWhileSyncing(material: CreationMaterial): boolean {
  return material.enginePreviewAvailable === true && !!material.id && material.id === material.engineMaterialId
    && (material.type === 'VIDEO' || material.type === 'CAROUSEL');
}
function pendingMedia(state: Pick<CreationState,'materials'|'heldMaterials'>) {
  const ids = new Set(state.materials.map(m => m.id));
  return (state.heldMaterials || []).filter(m => !ids.has(m.id) && ids.add(m.id));
}
export function displayMedia(state: Pick<CreationState,'materials'|'heldMaterials'>) {
  return [...state.materials,...pendingMedia(state)];
}
/** Enqueue a new plan only. This is not permission to send it, or to edit a live plan. */
export function canRequestPublish(state: CreationState): boolean {
  if (state.contentEdit) return compositionMediaIsReady(state);
  const items=displayMedia(state);
  return items.length>0 && items.length<=100 && state.products.length>0
    && state.products.every(p=>items.some(m=>m.productId===p.qcProductId))
    && items.every(m=>{
      if (materialIsReady(m)) return true;
      const p=m.processing;
      return p?.stage==='SYNC' && p.storageStatus==='SUCCEEDED' && p.reviewStatus==='SUCCEEDED'
        && ['SUCCEEDED','NOT_REQUIRED'].includes(p.generationStatus)
        && p.syncStatus!=='REJECTED' && !p.components?.some(c=>c.syncStatus==='REJECTED');
    });
}
export function productMedia(state: Pick<CreationState,'materials'|'heldMaterials'>, productId: string) {
  const active = state.materials.filter(m => m.productId === productId);
  const held = pendingMedia(state).filter(m => m.productId === productId);
  return { active, held, rows: [...active, ...held] };
}
export function materialProcessingLabel(material: CreationMaterial): string {
  const p=material.processing;
  if (generatedPreview(material)) return '生成完成';
  if (systemSyncIssue(material)) return '素材处理中';
  if (!p) return material.status === 'READY' ? '已就绪' : '素材处理中';
  const origin=p.generationStatus === 'SUCCEEDED' ? '已生成' : p.storageStatus === 'SUCCEEDED' ? '已上传' : '素材';
  if (p.stage === 'READY') return '已就绪';
  if (p.stage === 'REGISTRATION') return `${origin} · ${p.storageStatus === 'FAILED' ? '登记失败' : p.storageStatus === 'UNKNOWN' ? '登记状态待核验' : '正在登记素材'}`;
  if (p.stage === 'REVIEW') return `${origin} · ${['REJECTED','FAILED','MANUAL_REVIEW'].includes(p.reviewStatus) ? '质检失败' : '等待质检'}`;
  if (p.stage === 'SYNC' || p.stage === 'VALIDATION') return '素材处理中';
  return '处理状态待核验';
}
export function generationResultLabel(state: Pick<CreationState,'generationResultStatus'|'generationStatus'>): string {
  const status=state.generationResultStatus || (state.generationStatus === 'SUCCEEDED' ? 'SUCCEEDED' : 'UNKNOWN');
  return ({NONE:'尚未发起智能生成',QUEUED:'等待生成',SUBMITTING:'正在提交生成任务',RUNNING:'正在生成',REVISING:'正在生成修改版',
    SUCCEEDED:'生成完成',PARTIAL_FAILED:'部分生成未完成',FAILED:'生成失败',CANCELLED:'生成已取消',UNCERTAIN:'生成任务提交待确认',UNKNOWN:'生成结果待核验'} as Record<string,string>)[status] || '生成结果待核验';
}
export function processingSummary(materials: CreationMaterial[]): string {
  const ready=materials.filter(materialIsReady).length;
  const count=(stage:string)=>materials.filter(m=>m.processing?.stage === stage).length;
  const parts=[`可投放 ${ready}/${materials.length} 条`];
  for(const [stage,label] of [['REGISTRATION','登记待处理'],['REVIEW','质检待处理'],['SYNC','千川同步待处理'],['VALIDATION','投放校验待处理'],['UNKNOWN','状态待核验']]) {
    const total=count(stage!);if(total)parts.push(`${label} ${total} 条`);
  }
  return parts.join(' · ');
}
export const componentLabel=(key:string)=>key.startsWith('IMAGE_') ? `图片 ${Number(key.slice(6))+1}`
  : ({VIDEO:'视频',COVER:'视频封面',AUDIO:'音频',TEXT:'文案',CAROUSEL:'图文组合'} as Record<string,string>)[key] || '素材组件';
