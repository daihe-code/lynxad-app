import { apiGet, apiPost, apiPut, apiDelete } from '@/api/http';
import type { PointLedgerPage, PointLedgerQuery } from '@/features/billing/pointLedger';

export interface Workspace { tenantId: string; name: string; membershipId: string; role: string }
export interface ClientSpace { id: string; name: string; is_default: boolean }
export interface Wallet { available: number; frozen: number; consumed: number }
export interface WorkspaceOverview extends Workspace { accountLimit: number; accountsUsed: number; clientSpaces: ClientSpace[]; wallet?: Wallet; availablePoints?: number }
export interface AccountBinding {
  has_plans?: 0 | 1;
  binding_version: number; account_role?: string; authorized_at?: string; grant_expired?: number; holder_deleted?: number;
  id: string; bound_user_id: string; client_space_id: string; status: string; advertiser_id: string; account_name: string; authorization_status: string; authorization_paths: number; reusable_at?: string; platform?: string }
const base = '/api/v1/tenant/workspaces';
export const workspaceOverview = (signal?: AbortSignal) => apiGet<WorkspaceOverview>(`${base}/current`,
  signal ? { signal, headers: { 'X-Quiet-Request': 'true' } } : undefined);
export const workspaceAccounts = () => apiGet<AccountBinding[]>(`${base}/current/accounts`);
export interface AccountPlan {
  planId: string; qcPlanId?: string; name: string; status: string; qcStatus?: string; createdAt: string; budget?: number | null; todayCost?: number | null;
}
export const accountPlans = (id: string, page: number, signal: AbortSignal) =>
  apiGet<{ records: AccountPlan[]; total: number; fetchedAt?: string | null }>(`${base}/current/accounts/${encodeURIComponent(id)}/plans`,
    { params: { page }, signal, headers: { 'X-Quiet-Request': 'true' } });
export interface AccountSpend { cost: number | null; bindingStartedAt: string | null; fetchedAt: string | null; warning: string | null }
export const workspaceAccountSpend = (id: string, from: string, to: string, signal?: AbortSignal) =>
  apiGet<AccountSpend>(`${base}/current/accounts/${encodeURIComponent(id)}/spend`, { params: { from, to }, signal, headers: { 'X-Quiet-Request': 'true' } });
export const workspacePointHistory = (params: PointLedgerQuery) =>
  apiGet<PointLedgerPage>(`${base}/current/points/history`, { params, headers: { 'X-Quiet-Request': 'true' } });
export const saveClientSpace = (name: string, id?: string) => id ? apiPut(`${base}/current/clients/${encodeURIComponent(id)}`, { name }) : apiPost(`${base}/current/clients`, { name });
export const deleteClientSpace = (id: string) => apiDelete(`${base}/current/clients/${encodeURIComponent(id)}`);
export const assignClientSpace = (id: string, clientSpaceId: string) => apiPut(`${base}/current/accounts/${encodeURIComponent(id)}/client`, { clientSpaceId });

export function workspaceAccountLabel(role?: string) {
  return role === 'OWNER' ? '账户所有者' : role ? '历史关联' : '';
}
