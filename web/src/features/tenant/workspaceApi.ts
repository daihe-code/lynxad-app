import { apiGet, apiPost, apiPut, apiDelete } from '@/api/http';
import type { PointLedgerPage, PointLedgerQuery } from '@/features/billing/pointLedger';
import type { SendSmsResult } from './authApi';

export interface Workspace { tenantId: string; name: string; membershipId: string; role: string }
export interface WorkspaceSwitchOption extends Workspace { isTeam?: boolean; displayPlanName?: string; memberLimit?: number; accountLimit?: number }
export interface ClientSpace { id: string; name: string; is_default: boolean }
export interface Wallet { available: number; frozen: number; consumed: number }
export interface WorkspaceOverview extends Workspace { isTeam?: boolean; accountLimit: number; accountsUsed: number; clientSpaces: ClientSpace[]; wallet?: Wallet; availablePoints?: number }
export interface AccountBinding {
  binding_version: number; account_role?: string; authorized_at?: string; grant_expired?: number; holder_deleted?: number;
  id: string; bound_user_id: string; client_space_id: string; status: string; advertiser_id: string; account_name: string; authorization_status: string; authorization_paths: number; handoff_membership_id?: string; reusable_at?: string; cross_team_pending?: number; platform?: string }
const base = '/api/v1/tenant/workspaces';
const teamPath = `${base}/current/team`;
export const listWorkspaces = () => apiGet<Workspace[]>(base);
export const listWorkspaceSwitchOptions = () => apiGet<WorkspaceSwitchOption[]>(base, { params: { switchDetails: true }, headers: { 'X-Quiet-Request': 'true' } });
export const switchWorkspace = (id: string) => apiPost<{ token: string }>(`${base}/${encodeURIComponent(id)}/switch`, {});
export const workspaceOverview = (signal?: AbortSignal) => apiGet<WorkspaceOverview>(`${base}/current`,
  signal ? { signal, headers: { 'X-Quiet-Request': 'true' } } : undefined);
export const workspaceAccounts = () => apiGet<AccountBinding[]>(`${base}/current/accounts`);
export interface AccountPlan {
  planId: string; qcPlanId?: string; name: string; status: string; qcStatus?: string; createdAt: string; budget?: number | null; todayCost?: number | null;
}
export const accountPlans = (id: string, page: number, signal: AbortSignal) =>
  apiGet<{ records: AccountPlan[]; total: number; fetchedAt?: string | null }>(`${base}/current/accounts/${encodeURIComponent(id)}/plans`,
    { params: { page }, signal, headers: { 'X-Quiet-Request': 'true' } });
export const closureAccounts = (closure:string) => apiGet<AccountBinding[]>(`${base}/current/accounts`, {params:{closure}});
export interface AccountSpend { cost: number | null; bindingStartedAt: string | null; fetchedAt: string | null; warning: string | null }
export const workspaceAccountSpend = (id: string, from: string, to: string, signal?: AbortSignal) =>
  apiGet<AccountSpend>(`${base}/current/accounts/${encodeURIComponent(id)}/spend`, { params: { from, to }, signal, headers: { 'X-Quiet-Request': 'true' } });
export const workspacePointHistory = (params: PointLedgerQuery) =>
  apiGet<PointLedgerPage>(`${base}/current/points/history`, { params, headers: { 'X-Quiet-Request': 'true' } });
export const saveClientSpace = (name: string, id?: string) => id ? apiPut(`${base}/current/clients/${encodeURIComponent(id)}`, { name }) : apiPost(`${base}/current/clients`, { name });
export const deleteClientSpace = (id: string) => apiDelete(`${base}/current/clients/${encodeURIComponent(id)}`);
export const assignClientSpace = (id: string, clientSpaceId: string) => apiPut(`${base}/current/accounts/${encodeURIComponent(id)}/client`, { clientSpaceId });
export const workspaceRoles: Record<string, string> = { OWNER: '主账户', ADMIN: '团队管理员', FINANCE: '财务', OPERATOR: '运营', MEMBER: '协作成员', VIEWER: '查看者' };
export function workspaceAccountLabel(role?: string): string {
  if (!role || !Object.hasOwn(workspaceRoles, role)) return '';
  return role === 'OWNER' ? workspaceRoles.OWNER : `子账户 · ${workspaceRoles[role]}`;
}
export const childRoleDescriptions = {
  OPERATOR: '绑定千川账户，管理本人负责的投放',
  FINANCE: '查看订阅、账单及积分',
  VIEWER: '查看投放计划与数据',
};
export type ChildRole = keyof typeof childRoleDescriptions;
export type FixedTeamRole = 'ADMIN' | 'MEMBER';
export interface WorkspaceChild { id: string; phone: string; role: string; roles?: string[]; status: string; expiresAt?: string; userId?: string | null; netConsumed?: string | null }
export interface WorkspaceTeam { used: number; limit: number; members: WorkspaceChild[]; invites: WorkspaceChild[] }
export interface WorkspaceDirectoryMember extends WorkspaceChild { userId: string; nickname?: string | null; avatarUrl?: string | null }
export interface WorkspaceDirectory { used: number; limit: number; members: WorkspaceDirectoryMember[] }
const quietTeamRequest = { headers: { 'X-Quiet-Request': 'true' } };
export const workspaceTeam = () => apiGet<WorkspaceTeam>(teamPath, quietTeamRequest);
export const workspaceDirectory = () => apiGet<WorkspaceDirectory>(`${teamPath}/directory`, quietTeamRequest);
export const changeChild = (id: string, change: { roles: ChildRole[] } | { role: FixedTeamRole } | { active: boolean }) =>
  apiPut(`${teamPath}/members/${encodeURIComponent(id)}`, change, quietTeamRequest);
export const removeChild = (id: string) => apiDelete(`${teamPath}/members/${encodeURIComponent(id)}`, quietTeamRequest);
export const sendTeamJoinCode = (phone: string, role: FixedTeamRole) =>
  apiPost<SendSmsResult & { id: string }>(`${teamPath}/join-codes`, { phone, role }, quietTeamRequest);
export const joinTeam = (id: string, phone: string, role: FixedTeamRole, code: string) =>
  apiPost<{ membershipId: string }>(`${teamPath}/join-codes/${encodeURIComponent(id)}/join`, { phone, role, code }, quietTeamRequest);
export const cancelTeamJoinCode = (id: string) => apiDelete(`${teamPath}/join-codes/${encodeURIComponent(id)}`, quietTeamRequest);
export const leaveTeam = () => apiPost(`${teamPath}/leave`, {}, quietTeamRequest);
export interface PendingOwnership { id: string; canAccept: boolean; expiresAt: string }
const ownershipPath = `${teamPath}/ownership`;
export const pendingOwnership = () => apiGet<PendingOwnership | null>(ownershipPath, quietTeamRequest);
export const sendOwnershipCode = (membershipId: string) => apiPost<{id: string}>(ownershipPath, { membershipId }, quietTeamRequest);
export const confirmOwnership = (id: string, code: string) => apiPost(`${ownershipPath}/${encodeURIComponent(id)}/confirm`, { code }, quietTeamRequest);
export const acceptOwnership = (id: string) => apiPost(`${ownershipPath}/${encodeURIComponent(id)}/accept`, {}, quietTeamRequest);
export const cancelOwnership = (id: string) => apiDelete(`${ownershipPath}/${encodeURIComponent(id)}`, quietTeamRequest);
export interface HandoffRecipient { membership_id: string; user_id: string; phone: string; nickname: string }
export const handoffRecipients = () => apiGet<HandoffRecipient[]>(`${base}/current/accounts/handoff-recipients`, quietTeamRequest);
export const stopAccountService = (binding: AccountBinding) =>
  apiPost(`${base}/current/accounts/${encodeURIComponent(binding.id)}/stop`, { bindingVersion: binding.binding_version }, quietTeamRequest);
export const requestHandoff = (id: string, membershipId: string) =>
  apiPost(`${base}/current/accounts/${encodeURIComponent(id)}/handoff`, { membershipId }, quietTeamRequest);
export type CrossHandoffStatus = 'SOURCE_REVIEW'|'WAITING_ACCEPTANCE'|'PROTECTED'|'COMPLETED'|'CANCELLED'|'EXPIRED';
export interface CrossHandoff {
  id: string; sourceBindingId: string; sourceTenantId: string; targetTenantId: string; sourceName: string; targetName: string;
  accountName?: string; advertiserId: string; status: CrossHandoffStatus; recipientId?: string; createdAt: string; reusableAt?: string;
  canConfirmSource: boolean; canAccept: boolean; canAuthorize: boolean; canCancel: boolean;
}
const crossBase = `${base}/current/cross-team-handoffs`;
export const listCrossHandoffs = () => apiGet<CrossHandoff[]>(crossBase,quietTeamRequest);
export const requestCrossHandoff = (binding: string,receivingTeamId: string) =>
  apiPost<{id: string}>(`${base}/current/accounts/${encodeURIComponent(binding)}/cross-team-handoff`,{receivingTeamId},quietTeamRequest);
export const confirmCrossHandoff = (id: string) => apiPost(`${crossBase}/${encodeURIComponent(id)}/source-confirm`,{},quietTeamRequest);
export const acceptCrossHandoff = (id: string,membershipId: string) =>
  apiPost(`${crossBase}/${encodeURIComponent(id)}/accept`,{ membershipId },quietTeamRequest);
export const cancelCrossHandoff = (id: string) => apiDelete(`${crossBase}/${encodeURIComponent(id)}`,quietTeamRequest);
