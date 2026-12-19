import type { CreationState, GenerationAddition } from './creationApi';
import { materialIsReady } from './materialProcessing.ts';

export const additionKinds = {
  VIDEO: { name: '视频', quantity: '1 条视频' },
  IMAGE: { name: '商品卡图片', quantity: '1 张商品卡图片' },
  CAROUSEL: { name: '图文', quantity: '1 套图文' },
} as const;

export function additionCharge(type: GenerationAddition['type']) {
  return type === 'VIDEO'
    ? '每秒 65 积分，生成完成后按实际成片时长扣除。'
    : '按实际生成张数结算，常规图 15 积分/张，高清图 30 积分/张。';
}

// Always resolve by request ID. Old batch counts and other products' ready materials are unrelated.
export function additionProgress(state: Pick<CreationState, 'generationAdditions' | 'materials' | 'products'>, id?: string) {
  if (!id) return;
  const job = state.generationAdditions?.find(item => item.id === id);
  if (!job || !additionKinds[job.type]) return;
  const product = state.products.find(item => item.qcProductId === job.productId);
  if (!product) return;
  const { name, quantity } = additionKinds[job.type];
  const result = state.materials.find(m => m.productId === job.productId && m.type === job.type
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
  return { ...info, phase: 'running', label: `${name}生成中`, detail: `正在结合商品信息制作${name}，请稍候。` } as const;
}

export type AdditionProgress = NonNullable<ReturnType<typeof additionProgress>>;
