import { apiGet, apiPost } from '@/api/http';
import { requestFailure } from '@/api/apiErrors';

export interface ClosureScope {
  maskedPhone: string;
  detachedBindings: number;
  scopeRevision: string;
  services: Array<{
    tenantId: string; name: string; kind: 'PERSONAL' | 'TEAM_OWNER' | 'JOINED_TEAM';
    role: string; tenantStatus?: string; ownBindings: number; activeColleagues?: number | null; requiresOwnerDisposition: boolean;
    personalBilling?: { planCode: string | null; planName?: string | null; periodEnd: string | null; availablePoints: number | null } | null;
  }>;
}
export interface ClosureProgress {
  id: string; status: 'STARTED' | 'PENDING_APPROVAL' | 'COMPLETED' | 'REJECTED' | 'STALE' | 'CANCELLED' | 'EXPIRED';
  approved: number; required: number; updatedAt: string;
}
export interface ClosureReceipt { progress: ClosureProgress; receipt: string; codeExpiresAt: string | null }

const account = '/api/v1/tenant/account';
const root = account + '/closure';
const path = (id: string) => root + '/' + encodeURIComponent(id);
const quiet = { headers: { 'X-Quiet-Request': 'true' } };
const own = (aftercare?: string) => aftercare ? { ...quiet, headers: {...quiet.headers, Authorization: `Bearer ${aftercare}` } } : quiet;
export const closureScope = (aftercare?: string) => apiGet<ClosureScope>(account + '/closure-preview', own(aftercare));
export const currentClosure = (aftercare?: string) => apiGet<ClosureReceipt | null>(root + '/current', { ...own(aftercare), readRetry: false });
export const startClosure = (scopeRevision: string,aftercare?: string) => apiPost<ClosureReceipt>(root + '/start', { scopeRevision }, own(aftercare));
export const sendClosureCode = (scopeRevision: string,aftercare?: string) => apiPost<ClosureReceipt>(root + '/send', { scopeRevision }, own(aftercare));
export const submitClosure = (id: string, code: string, confirmed: boolean,aftercare?: string) =>
  apiPost<ClosureProgress>(path(id) + '/submit', { code, confirmed }, own(aftercare));
export async function cancelClosure(id: string, aftercare?: string) {
  await apiPost<void>(path(id) + '/cancel', {}, own(aftercare));
  forgetClosure(id);
}

export interface ClosureProgressKey { id: string; receipt: string; userId: string }
const tabKey = 'lynx.account-closure.receipt';
let inMemory: ClosureProgressKey | null = null;
export function rememberClosure(key: ClosureProgressKey) {
  inMemory = key;
  try { sessionStorage.setItem(tabKey, JSON.stringify(key)); } catch { /* current route can still read the receipt */ }
}
function storedClosure(): ClosureProgressKey | null {
  try {
    const value = JSON.parse(sessionStorage.getItem(tabKey) || 'null') as ClosureProgressKey | null;
    return value && /^[0-9a-f-]{36}$/.test(value.id) && /^[0-9a-f]{64}$/.test(value.receipt) && value.userId ? value : null;
  } catch { return null; }
}
export function savedClosure(): ClosureProgressKey | null {
  return inMemory ?? storedClosure();
}
export function forgetClosure(id: string) {
  // A late response must not discard a newer application in this tab.
  if (inMemory?.id === id) inMemory = null;
  if (storedClosure()?.id !== id) return;
  try { sessionStorage.removeItem(tabKey); } catch { /* storage unavailable */ }
}
export function closureRequiresRestart(status: ClosureProgress['status']) {
  // Submit returns STALE for both a scope change and a draft that expired during verification.
  return status === 'CANCELLED' || status === 'EXPIRED' || status === 'STALE';
}
export async function getClosureProgress(key: Pick<ClosureProgressKey,'id'|'receipt'>) {
  try {
    const progress = await apiGet<ClosureProgress>(path(key.id) + '/progress', {
      headers: { ...quiet.headers, 'X-Closure-Receipt': key.receipt }, readRetry: false,
    });
    if (closureRequiresRestart(progress.status)) forgetClosure(key.id);
    return progress;
  } catch (err) {
    // Only this endpoint's business code 403 means an invalid or expired receipt.
    if (requestFailure(err).code === 403) forgetClosure(key.id);
    throw err;
  }
}

export function closureStatus(p: ClosureProgress) {
  switch (p.status) {
    case 'STARTED': return '申请已发起，尚未验码并提交。';
    case 'PENDING_APPROVAL': return '历史申请尚未完成，请重新核对注销范围并验证本人。';
    case 'COMPLETED': return '账号已注销，登录和操作权限已撤销。已有广告的投放状态未改动。';
    case 'REJECTED': return '注销申请未通过，账号未注销。';
    case 'STALE': return '账号关联服务已变更。请重新核对注销范围后再申请。';
    case 'CANCELLED': return '你已取消注销申请，账号权限未变更。';
    case 'EXPIRED': return '申请已过期，账号未注销。';
  }
}
