import type { InboxMessage } from '../tenant/inboxApi';
import type { CreationState } from './creationApi';

export function generationNoticeTarget(state: CreationState, message: InboxMessage) {
  const result = message.result;
  if (result ? result.creationPlanId !== state.planId : ![state.planId, state.contentEdit?.targetPlanId].includes(message.bizId)) return null;
  if (result?.operationId?.startsWith('addition:')) {
    const job = state.generationAdditions?.find(item => 'addition:' + item.id === result.operationId);
    if (!job) return null;
    const material = state.materials.find(m => m.id === result.materialId && m.productId === job.productId && m.type === job.type);
    return { materialId: material?.id, productId: job.productId, type: job.type,
      reasons: result.outcome === 'FAILED' ? ['生成失败'] : [], note: '素材当前状态请在下方查看。' };
  }
  if (result?.operationId?.startsWith('revision:')) {
    const receipt = state.materialRevision;
    const source = state.materials.find(m => m.id === result.materialId);
    if (!source || receipt?.sourceId !== source.id || 'revision:' + receipt.requestId !== result.operationId) return null;
    return { materialId: source.id, failedRevision: true, productId: source.productId, type: source.type,
      reasons: ['生成失败'], note: '原素材已保留。' };
  }
  const operation = state.materialRevision?.requestId || state.generationRetry?.requestId || 'batch';
  const current = !!result?.jobId && result.jobId === state.engineJobId && (!result.operationId || result.operationId === operation);
  const allMaterials = [...state.materials, ...(state.materialVersions || []).map(v => v.material)];
  const material = result?.materialId ? allMaterials.find(m => m.id === result.materialId) : current ? allMaterials.find(m => m.engineJobId === result.jobId) : undefined;
  const issue = current ? state.generationIssues?.[0] : undefined;
  const failed = current && (state.generationIssues?.some(i => !i.previewOnly)
    || state.materials.some(m => m.status === 'FAILED' && m.engineJobId === result?.jobId));
  const reasons = failed ? ['生成失败'] : [];
  const exactMaterial = !!result?.materialId && !!material;
  return { materialId: material?.id, productId: exactMaterial ? material.productId : issue?.productId || material?.productId,
    type: exactMaterial ? material.type : issue?.type || material?.type || result?.materialType,
    reasons, note: !result?.jobId ? '这条历史消息未记录具体任务，以下展示本计划当前素材结果。'
      : !current && !material ? '此消息对应较早的生成任务，当前计划已有更新；以下展示当前素材，原任务结果以本条消息为准。'
      : result.outcome === 'FAILED' && !reasons.length ? '生成失败'
      : '素材当前状态请在下方查看。' };
}
