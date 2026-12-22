import type { CreationState } from './creationApi';
import type { MaterialFeedback } from '../creative/creativeApi';
import { materialRevisionProgress } from './generationSelection.ts';
import { materialDisplayIsReady, materialIsReady } from './materialProcessing.ts';

export interface RevisionSubmission {
  sourceId: string;
  feedback: MaterialFeedback;
  sending: boolean;
  requestId?: string;
}

export function revisionFor(state: CreationState, sourceId: string, submission?: RevisionSubmission) {
  const local = submission?.sourceId === sourceId ? submission : undefined;
  // While posting, the last receipt can still describe an older failure of this same source.
  if (local?.sending) return { phase: 'running', label: '生成中', feedback: local.feedback } as const;
  const receipt = state.materialRevision?.sourceId === sourceId ? state.materialRevision : undefined;
  const version = state.materialVersions?.find(v => v.sourceId === sourceId && v.material.id !== sourceId
    && (!receipt?.materialId || receipt.materialId === v.material.id));
  const feedback = receipt && local?.requestId === receipt.requestId ? local.feedback : undefined;
  if (version && materialDisplayIsReady(version.material) && !materialIsReady(version.material)) {
    return { phase: 'ready', label: '查看新版本', version, previewOnly: true } as const;
  }
  if (receipt?.status === 'FAILED' || version?.material.status === 'FAILED') {
    return { phase: 'failed', label: '生成失败', version, feedback, chargedPoints: receipt?.chargedPoints, error: receipt?.error } as const;
  }
  if (version && materialIsReady(version.material)) {
    return { phase: 'ready', label: version.decision?.startsWith('APPLYING_') ? '正在保存' : '新版本待处理', version } as const;
  }
  const progress = receipt && materialRevisionProgress(state);
  if (progress || version) {
    const checking = receipt?.status === 'UNCERTAIN';
    const preparing = !!version || receipt?.status === 'SUCCEEDED';
    return { phase: 'running', label: checking ? '进度待确认' : '生成中', feedback, checking, preparing } as const;
  }
}

export type RevisionProgress = NonNullable<ReturnType<typeof revisionFor>>;

// Only move the preview after the server has committed the exact candidate.
// A pending platform update or KEEP_BOTH still has the source in the plan.
export function confirmedReplacement(before: CreationState, after: CreationState, sourceId: string) {
  if (!sourceId || before.planId !== after.planId || after.materials.some(m => m.id === sourceId)) return;
  const candidate = before.materialVersions?.find(v => v.sourceId === sourceId)?.material;
  if (!candidate || before.materials.some(m => m.id === candidate.id)) return;
  return after.materials.find(m => m.id === candidate.id && m.productId === candidate.productId && m.type === candidate.type);
}
