import { apiGet, apiPost } from '@/api/http';

export interface TerminationWork { generation: number; remake: number; platformReceipts: number; optimization: number; held: number; planned: number }
export interface TerminationEquity { available: number; frozen: number; debt: number; planCode?: string; periodEnd?: string; pendingOrders: number; latePayments: number; paidPeriodRemaining: boolean }
export interface TerminationPreview {
  tenantId: string; teamName: string; affectedMembers: number; inFlight: TerminationWork;
  equity: TerminationEquity; smsLoginUntil?: string;
}
export interface TerminationProgress extends Omit<TerminationPreview,'smsLoginUntil'> {
  id: string; serviceStatus: 'TERMINATING'|'TERMINATED'; taskStatus: 'DRAINING'|'RECONCILED'|'REVIEW_REQUIRED';
  equityStatus: 'AWAITING_TASKS'|'REVIEW_REQUIRED'|'NONE'|'REVIEWED'; requestedReviewBy: string; stoppedAt?: string;
}
const quiet = { headers: { 'X-Quiet-Request': 'true' }, readRetry: false };
export const teamTerminationProgress = (key: Pick<TerminationKey,'id'|'receipt'>) =>
  apiGet<TerminationProgress>('/api/v1/tenant/team-termination/'+encodeURIComponent(key.id)+'/progress',{
    ...quiet, headers: {...quiet.headers,'X-Termination-Receipt': key.receipt},
  });
export const verifyTerminationOwner = (key: Pick<TerminationKey,'id'|'receipt'>,phone: string,code: string) =>
  apiPost<{token: string}>('/api/v1/tenant/auth/sms/aftercare',{caseId:key.id,receipt:key.receipt,phone,code},quiet);
export interface TerminationKey { id: string; tenantId: string; receipt: string; userId: string }
const storage = 'lynx.team-termination';
export function savedTermination(): TerminationKey | null {
  try {
    const value = JSON.parse(sessionStorage.getItem(storage)||'null') as TerminationKey | null;
    return value && /^[0-9a-f-]{36}$/.test(value.id) && /^[0-9a-f]{64}$/.test(value.receipt) && value.userId ? value : null;
  } catch {return null;}
}
export const workTotal = (work: TerminationWork) => work.generation+work.remake+work.platformReceipts+work.optimization;
