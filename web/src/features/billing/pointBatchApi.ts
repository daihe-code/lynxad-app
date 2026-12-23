import { apiGet } from '@/api/http';

export type PointBatchSource='SUBSCRIPTION' | 'RECHARGE' | 'LEGACY';
export interface PointBatch {
  id: string; source: PointBatchSource; issued: string; available: string; held: string; expiresAt?: string | null; expired: boolean;
}
export interface WalletBatches {
  available: string; held: string; debt: string; heldWithoutBatch: string; batches: PointBatch[];
}
export interface PointBatchSplit {
  batchId: string; source: PointBatchSource; expiresAt?: string | null; held: string; charged: string; expiredReturn: string; repayment: boolean;
}
export interface PointTaskBatches {
  requested?: Record<string,number>;
  quoted?: string; reserved?: string; released?: string; rateVersion?: string | null;
  items?: Array<{unit:string;quantity:number;unitPoints:string;points:string}>;
  taskId: string; taskKey: string; state: 'HELD' | 'SETTLED' | 'RELEASED' | 'REFUNDED'; held: string;
  charged?: string | null; debt: string; heldWithoutBatch: string; chargedWithoutBatch?: string | null; legacy: boolean; batches: PointBatchSplit[];
}
const base='/api/v1/tenant/workspaces/current/points';
const headers={ 'X-Quiet-Request': 'true' };
export const walletPointBatches=(signal?: AbortSignal)=>apiGet<WalletBatches>(`${base}/batches`,{signal,headers});
export const taskPointBatches=(id: string,signal?: AbortSignal)=>
  apiGet<PointTaskBatches>(`${base}/tasks/${encodeURIComponent(id)}/batches`,{signal,headers});
