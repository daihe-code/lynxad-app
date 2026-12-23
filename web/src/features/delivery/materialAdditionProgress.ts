import type { CreationAdditionBody, CreationMaterial, CreationState, GenerationAddition } from './creationApi';
import { materialIsReady } from './materialProcessing.ts';

export const additionKinds = {
  VIDEO: { name: '视频', quantity: '1 条视频' },
  IMAGE: { name: '图片', quantity: '1 张商品卡图片' },
  CAROUSEL: { name: '图文', quantity: '1 套图文' },
} as const;

export function additionCharge(type: GenerationAddition['type']) {
  return type === 'VIDEO'
    ? 'HappyWan 720p 输出：标准版 120 积分/秒，优速版 180 积分/秒。独立旁白按实际语音合成用量计费。'
    : type === 'CAROUSEL' ? '基础图片 50 积分/张，独立旁白按实际语音合成用量计费，按实际交付结算。'
      : '基础图片 50 积分/张，按实际交付张数结算。';
}

// Always resolve by request ID. Old batch counts and other products' ready materials are unrelated.
export function additionProgress(state: Pick<CreationState, 'generationAdditions' | 'materials' | 'products'>,
  id?: string, submitting?: CreationAdditionBody) {
  if (!id) return;
  // A local submit is not a receipt. Only bridge the gap for the exact request being posted.
  const job: GenerationAddition | undefined = state.generationAdditions?.find(item => item.id === id)
    ?? (submitting?.requestId === id ? { ...submitting, id, status: 'SUBMITTING', createdAt: '' } : undefined);
  if (!job || !additionKinds[job.type]) return;
  const product = state.products.find(item => item.qcProductId === job.productId);
  if (!product) return;
  const { name, quantity } = additionKinds[job.type];
  const result = state.materials.find(m => m.productId === job.productId && m.type === job.type
    && (!m.generationRequestId || m.generationRequestId === job.id)
    && (job.materialId ? m.id === job.materialId : m.generationRequestId === job.id));
  const info = { job, product, name, quantity };
  if (job.status === 'FAILED' || job.status === 'CANCELLED' || job.status === 'SUCCEEDED' && result?.status === 'FAILED') {
    return { ...info, phase: 'failed', label: job.status === 'CANCELLED' ? '生成已取消' : '生成失败', detail: '已有素材不受影响。' } as const;
  }
  if (job.status === 'SUCCEEDED' && result && materialIsReady(result)) {
    return { ...info, phase: 'done', label: '生成完成', detail: `已将${quantity}添加至当前商品的素材列表。`, result } as const;
  }
  if (job.status === 'IMPORTING' || job.status === 'SUCCEEDED') {
    return { ...info, phase: 'importing', label: '正在准备生成结果', detail: `正在将${name}添加至当前商品的素材列表。` } as const;
  }
  if (job.status === 'UNCERTAIN' || job.status === 'UNKNOWN') {
    return { ...info, phase: 'checking', label: '正在确认生成进度', detail: '正在查询原任务，请勿重复提交。' } as const;
  }
  if (['QUEUED', 'SUBMITTING', 'SENDING'].includes(job.status)) {
    return { ...info, phase: 'queued', label: job.status === 'QUEUED' ? '等待生成' : '正在提交生成任务', detail: `正在为当前商品准备${name}素材。` } as const;
  }
  const detail = job.type === 'CAROUSEL' ? '正在制作配图、图文描述与音频，请稍候。' : `正在结合商品信息制作${name}，请稍候。`;
  return { ...info, phase: 'running', label: `${name}生成中`, detail } as const;
}

export type AdditionProgress = NonNullable<ReturnType<typeof additionProgress>>;

export function additionBilling(job: GenerationAddition) {
  const points = job.chargedPoints;
  if (points == null || !Number.isFinite(points) || points < 0) return { label: '积分结算待确认，请以积分明细为准。' };
  if (points === 0) return { label: '本次未扣除积分' };
  const seconds = job.billedSeconds, rate = Number(job.pointsPerSecond);
  const detail = job.type === 'VIDEO' && seconds && seconds > 0 && rate > 0 && Math.abs(seconds * rate - points) < 0.00001
    ? `${seconds}秒 × ${rate}积分/秒` : '';
  return { label: `本次扣除：${points.toLocaleString('zh-CN', { maximumFractionDigits: 8 })} 积分`, detail };
}

export function additionFailure(job: Pick<GenerationAddition, 'type' | 'status' | 'error'>) {
  if (job.status === 'CANCELLED') return ['本次生成已取消', '可重新发起生成。'];
  switch (job.error) {
    case '可用积分不足': return [job.error, '请补充积分后重新生成。'];
    case '广告账户授权已失效': return [job.error, '请更新授权后重新生成。'];
    case '素材未通过检查': return [job.error, '请检查商品信息后重新生成。'];
    case '生成服务暂时不可用': return [additionKinds[job.type].name + job.error, '请稍后重新生成。'];
    default: return [`本次未能生成${additionKinds[job.type].name}`, '请稍后重新生成。'];
  }
}

export function additionMetadata(m: CreationMaterial, imageSize?: { width: number; height: number }) {
  if (m.type === 'CAROUSEL') {
    const count = m.imageUrls?.length;
    return ['图文', count && `${count}张图片`, m.previewUrl && '含音频'].filter(Boolean).join(' · ');
  }
  const image = m.type === 'IMAGE';
  const { width: w, height: h } = image && !(m.width && m.height) && imageSize ? imageSize : m;
  const fields = [image ? '图片' : '视频'];
  if (!image && m.durationSec && m.durationSec > 0) fields.push(`${Math.round(m.durationSec * 10) / 10}秒`);
  if (w && h && w > 0 && h > 0 && Number.isInteger(w) && Number.isInteger(h)) {
    const gcd = (a: number, b: number): number => b ? gcd(b, a % b) : a;
    const unit = gcd(w, h);
    const ratio = `${w / unit}:${h / unit}`;
    fields.push(image ? `${w} × ${h} · ${ratio}` : `${h > w ? '竖屏' : w > h ? '横屏' : '方屏'} ${ratio}`);
  }
  return fields.join(' · ');
}

// Retry and the original form share a pending ID until the server acknowledges it.
export function prepareAddition(state: Pick<CreationState, 'planId' | 'generationAdditions'>,
  body: Omit<CreationAdditionBody, 'requestId'>, storage = sessionStorage) {
  const key = `creation-addition:${state.planId}:${JSON.stringify(body)}`;
  const pending = storage.getItem(key);
  const requestId = pending && !state.generationAdditions?.some(r => r.id === pending) ? pending : crypto.randomUUID();
  storage.setItem(key, requestId);
  return { key, requestId };
}
