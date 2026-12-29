import axios from 'axios';
import { reactive } from 'vue';
import type { PointLedgerPage, PointLedgerQuery } from '@/features/billing/pointLedger';
import type { SupportAction,SupportCompensation,SupportRedoChoice,SupportStatus,SupportTicket } from '@/features/billing/orderSupportApi';
export class AdminApiError extends Error {
  constructor(message: string, readonly code?: number) { super(message); }
}
export interface AdminMe { id: string; phone: string; displayName: string; canManageAdmins: boolean; lastLoginAt?: string }
export const adminSession = reactive<{ me?: AdminMe }>({});
const tokenKey = 'lynx.admin.token';
export function hasAdminToken() { return !!sessionStorage.getItem(tokenKey); }
export function clearAdminSession() { sessionStorage.removeItem(tokenKey); adminSession.me = undefined; }
const http = axios.create({ baseURL: import.meta.env.VITE_API_BASE || '/lynx-ad', timeout: 20000 });
http.interceptors.request.use(config => {
  const token = sessionStorage.getItem(tokenKey);
  if (token && !/\/auth\/(login|sms)$/.test(config.url || '')) config.headers.Authorization = `Bearer ${token}`;
  return config;
});
http.interceptors.response.use(response => {
  if (response.data?.code && response.data.code !== 0) {
    if ([401, 403].includes(response.data.code)) expired();
    return Promise.reject(new AdminApiError(response.data.message || '管理请求失败', response.data.code));
  }
  return response;
}, error => {
  if ([401, 403].includes(error.response?.status)) expired();
  return Promise.reject(new AdminApiError(error.response?.data?.message || '无法连接管理服务，请稍后重试',
    error.response?.data?.code ?? error.response?.status));
});
function expired() {
  clearAdminSession();
  if (location.pathname.startsWith('/admin') && location.pathname !== '/admin/login') location.assign('/admin/login');
}
const get = async <T>(path: string, params?: Record<string, unknown>) => (await http.get<{ data: T }>(`/api/v1/admin${path}`, { params })).data.data;
const post = async <T>(path: string, data: unknown) => (await http.post<{ data: T }>(`/api/v1/admin${path}`, data)).data.data;
export const sendAdminSms = (phone: string) => post<{ ttlSec: number; cooldownSec: number }>('/auth/sms', { phone });
export async function adminLogin(phone: string, code: string) {
  const result = await post<{ token: string; expiresIn: number; admin: AdminMe }>('/auth/login', { phone, code });
  sessionStorage.setItem(tokenKey, result.token); adminSession.me = result.admin;
}
export async function loadAdminMe() { const me = await get<AdminMe>('/auth/me'); adminSession.me = me; return me; }
export async function adminLogout() { try { await post('/auth/logout', {}); } finally { clearAdminSession(); } }
export const getAdminPhones = () => get<AdminMe[]>('/admin-phones');
export const grantAdminPhone = (phone: string) => post<AdminMe>('/admin-phones', { phone });
export interface AdminPage<T> { records: T[]; total: number; pageNum: number; pageSize: number }
export interface AdminUser { id: string; phone: string; nickname?: string; email?: string; status: string; registeredAt: string; hasPassword: boolean; companyName?: string; industry?: string; tenantId?: string; tenantName?: string; memberRole?: string; packageType: string; packageStatus: string; planCode?: string; expiresAt?: string; lastLoginAt?: string; loginCount: number; closureStartedAt?: string; closedAt?: string }
export interface AdminPackage { planCode: string; status: string; startedAt: string; expiresAt: string; autoRenew?: boolean; payMethod?: string; nextPlanCode?: string; updatedAt?: string; paidThisPeriod?: boolean }
export interface AdminUserDetail { user: AdminUser; profile?: { avatarUrl?: string; companyScale?: string; position?: string; monthlyBudget?: string; adExperience?: string; coreDemand?: string; completedAt?: string }; subscription?: AdminPackage; trial?: Pick<AdminPackage, 'status' | 'startedAt' | 'expiresAt'>; memberCount: number; adAccounts: number; adPlans: number; formerAccounts?: { id: string; name: string; role: string }[] }
export interface AdminLoginLog { id: string; userId?: string; phone?: string; nickname?: string; method: string; result: string; failureReason?: string; ip?: string; userAgent?: string; createdAt: string }
export interface PackageAdjustment { requestId: string; actorName: string; userId: string; tenantId: string; type: string; planCode?: string; days: number; beforeEnd?: string; afterEnd: string; reason: string; createdAt: string }
export interface AdminAudit { id: string; actorName: string; action: string; result: string; userId?: string; tenantId?: string; description: string; ip?: string; userAgent?: string; createdAt: string }
export interface AdminOverview { users: number; selfClosedUsers: number; accounts: number; activePackages: number; unopenedPackages: number; todayLogins: number }
export interface ExtendPackage { requestId: string; type: 'TRIAL' | 'SUBSCRIPTION'; planCode?: string; days: number; expectedEnd: string | null; reason: string }
export const getAdminOverview = () => get<AdminOverview>('/overview');
export const getAdminUsers = (params: Record<string, unknown>) => get<AdminPage<AdminUser>>('/users', params);
export const getAdminUser = (id: string, tenantId?: string) => get<AdminUserDetail>(`/users/${encodeURIComponent(id)}`, { tenantId });
export const getAdminLogins = (params: Record<string, unknown>) => get<AdminPage<AdminLoginLog>>('/login-logs', params);
export const getPackageAdjustments = (params: Record<string, unknown>) => get<AdminPage<PackageAdjustment>>('/package-adjustments', params);
export const getAdminAudit = (params: Record<string, unknown>) => get<AdminPage<AdminAudit>>('/audit-logs', params);
export type AccountAppealStatus='RECEIVED'|'REVIEW_PENDING'|'VERIFIED'|'CLOSED';
export interface AccountAppeal {
  id:string;subjectId?:string;maskedPhone:string;purpose:'ACCESS'|'CLOSURE';status:AccountAppealStatus;
  version:number;proposer?:string;evidenceRef?:string;updatedAt:string;
}
export const listAccountAppeals=(status:AccountAppealStatus)=>get<AccountAppeal[]>('/account-appeals',{status});
export const decideAccountAppeal=(item:AccountAppeal,action:'PROPOSE'|'CONFIRM'|'DECLINE',evidenceRef?:string)=>
  post<AccountAppeal>(`/account-appeals/${encodeURIComponent(item.id)}/decision`,{version:item.version,action,evidenceRef});
export interface SupportDeskRow { ticket:SupportTicket; tenantId:string }
export interface SupportDeskEvent {
  version:number; actorId:string; side:'CUSTOMER'|'SUPPORT'; action:string; publicNote:string; internalNote?:string|null;
  compensationSnapshot?:string|null; at:string;
}
export interface SupportDeskView { item:SupportDeskRow; events:SupportDeskEvent[]; actions:SupportAction[]; compensation?:SupportCompensation|null; redoChoices?:SupportRedoChoice[] }
const supportPath='/order-support';
export const listAdminSupport = (params:{status?:SupportStatus;order?:string;page:number}) =>
  get<{items:SupportDeskRow[];total:number}>(supportPath,params);
export const getAdminSupport = (id:string) => get<SupportDeskView>(`${supportPath}/${encodeURIComponent(id)}`);
export const checkAdminSupportRedoReceipt = (id:string) =>
  post<SupportDeskView>(`${supportPath}/${encodeURIComponent(id)}/redo-receipt/check`,{});
export const updateAdminSupport = (id:string,body:{version:number;action:SupportAction;publicNote?:string;internalBasis?:string;
  incidentFrom?:string;incidentTo?:string;redoChoice?:string}) =>
  post<SupportDeskView>(`${supportPath}/${encodeURIComponent(id)}/steps`,body);
export const extendPackage = (id: string, body: ExtendPackage) => post<PackageAdjustment>(`/users/${encodeURIComponent(id)}/package/extend`, body);
export interface ChangePackage {
  requestId: string;
  tenantId: string;
  mode: 'TRIAL' | 'SUBSCRIPTION';
  planCode: string | null;
  days: number | null;
  expectedUpdatedAt: string | null;
  expectedTrialEnd: string | null;
  reason: string;
}
export const changePackage = (id: string, body: ChangePackage) => post<PackageAdjustment>(`/users/${encodeURIComponent(id)}/package/change`, body);
export interface AdminPointWallet { available: number; frozen: number; version: number }
export interface AdjustPoints {
  requestId: string;
  tenantId: string;
  direction: 'ADD' | 'DEDUCT';
  amount: string;
  expectedVersion: number;
  reason: string;
}
export const getAdminPointWallet = (id: string, tenantId: string) =>
  get<AdminPointWallet>(`/users/${encodeURIComponent(id)}/points`, { tenantId });
export const getAdminPointHistory = (id: string, tenantId: string, query: PointLedgerQuery) =>
  get<PointLedgerPage>(`/users/${encodeURIComponent(id)}/points/history`, { tenantId, ...query });
export const adjustAdminPoints = (id: string, body: AdjustPoints) =>
  post<AdminPointWallet>(`/users/${encodeURIComponent(id)}/points/adjust`, body);
export interface PhoneBlacklistEntry { phone: string; reason: string; updatedAt: string }
export const getPhoneBlacklist = (q: string, pageNum: number) => get<AdminPage<PhoneBlacklistEntry>>('/phone-blacklist', { q, pageNum });
export const blockPhone = (phone: string, reason: string, userId?: string) => post<void>('/phone-blacklist', { phone, reason, userId });
export const unblockPhone = (phone: string) => post<void>(`/phone-blacklist/${encodeURIComponent(phone)}/unblock`, {});
export const deleteAdminUser = (id: string, reason: string) => post<void>(`/users/${encodeURIComponent(id)}/delete`, { reason });
export interface Qualification { tenantId: string; companyName: string; creditCode: string; verificationStatus: string; revision: number; submittedAt: string; reviewedAt?: string; reviewReason?: string }
export const getQualifications = (status: string, pageNum: number) => get<AdminPage<Qualification>>('/qualifications', { status, pageNum });
export const reviewQualification = (item: Qualification, status: 'APPROVED' | 'REJECTED', reason: string) => post<Qualification>(`/qualifications/${encodeURIComponent(item.tenantId)}/review`, { revision: item.revision, status, reason });
export type FinanceChannel = 'WECHAT' | 'ALIPAY' | 'MOCK';
export type FinanceCaseStatus = 'OPEN' | 'REVIEWED';
export type FinanceResolution = 'NOT_A_DIFFERENCE' | 'CONFIRMED_RECORDED' | 'AFTER_SALES_REQUIRED';
export interface FinanceCase {
  id: string; channel: FinanceChannel; kind: 'CAPTURE' | 'REFUND'; reference: string; issue: string;
  tenantId?: string; orderId?: string; paymentId?: string; statementDay: string; source: string;
  evidence: string; status: FinanceCaseStatus; version: number; firstSeen: string; lastSeen: string;
  reviewedBy?: string; reviewedAt?: string; reviewNote?: string;
  assigneeId?: string | null; assignedAt?: string | null; resolution?: FinanceResolution | null;
}
export interface FinanceRun { captures: number; refunds: number; limitedLegacyChecks: number; issues: number; newCases: number }
export type FinanceRunStatus = 'WAITING' | 'NOT_STARTED' | 'DISABLED' | 'REQUESTED' | 'RUNNING' | 'RETRY_PENDING' | 'UNAVAILABLE' | 'CHECKED';
export type FinanceRunFailure = 'BILL_NOT_READY' | 'CHANNEL_ACCESS' | 'CHANNEL_UNAVAILABLE' | 'DOWNLOAD_FAILED' | 'INVALID_STATEMENT' | 'CHECK_FAILED';
export interface FinanceChannelRun {
  channel: Exclude<FinanceChannel, 'MOCK'>; day: string; status: FinanceRunStatus; attempts: number;
  updatedAt?: string | null; nextAttemptAt?: string | null; failureReason?: FinanceRunFailure | null;
  captures?: number | null; refunds?: number | null; issues?: number | null; newCases?: number | null;
}
export interface FinanceRunOverview { enabled: boolean; rows: FinanceChannelRun[]; historical?: FinanceChannelRun[] }
export interface FinanceHandler { id: string; name: string }
const financePath = '/financial-reconciliation';
const financeCasePath = (id: string) => `${financePath}/cases/${encodeURIComponent(id)}`;
export const getFinanceRuns = () => get<FinanceRunOverview>(`${financePath}/runs`);
export const pullFinanceStatement = (channel:FinanceChannelRun['channel'],day:string) =>
  post<Pick<FinanceChannelRun,'channel'|'day'|'status'>>(`${financePath}/runs/pull`,{channel,day});
export const getFinanceHandlers = () => get<FinanceHandler[]>(`${financePath}/handlers`);
export const getFinanceCase = (id: string) => get<FinanceCase>(financeCasePath(id));
export const scanFinanceStatement = (body: { channel: FinanceChannel; day: string; source: string; completeCaptures: boolean; lines: unknown[] }) =>
  post<FinanceRun>(`${financePath}/scans`, body);
export const getFinanceCases = (params: { status?: FinanceCaseStatus; channel?: FinanceChannel; reference?: string; pageNum: number }) =>
  get<AdminPage<FinanceCase>>(`${financePath}/cases`, params);
export const assignFinanceCase = (item: FinanceCase, assigneeId: string) =>
  post<FinanceCase>(`${financeCasePath(item.id)}/assign`, { version: item.version, assigneeId });
export const reviewFinanceCase = (item: FinanceCase, resolution: FinanceResolution, note: string) =>
  post<FinanceCase>(`${financeCasePath(item.id)}/review`, { version: item.version, resolution, note });
export type RefundReviewStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'STALE';
export interface RefundQuote {
  fingerprint: string;
  basis: {
    orderId: string; tenantId: string; kind: 'ANNUAL_TERMINATION' | 'POINT_RECHARGE' | 'FUTURE_CANCELLATION' | 'OTHER';
    paymentId?: string; channel?: FinanceChannel; originalPaidFen?: number; locallyRefundedFen?: number;
    recordedChannelRemainingFen?: number; estimatedRefundFen: number;
    eligibility: 'AVAILABLE' | 'NO_REFUND' | 'MANUAL_REVIEW'; reason?: string;
    contract?: { planCode: string; skuVersion: string; termsVersion: string; startsAt: string; endsAt: string;
      startedMonths: number; lockedMonthFen: number; startedServiceFen: number; currentServiceMonthEndsAt: string };
    batch?: { batchId: string; issuedPoints: string; eligiblePoints: string; heldPoints: string; expiresAt?: string };
  };
}
export interface RefundReview {
  id: string; quote: RefundQuote; status: RefundReviewStatus; requestedBy: string; requestNote: string; requestedAt: string;
  decidedBy?: string; decisionNote?: string; decidedAt?: string;
}
export const getRefundQuote = (orderId: string) => get<RefundQuote>(`/refund-reviews/quote/${encodeURIComponent(orderId)}`);
export interface AnnualBreakdown {
  contractId?:string;cutoffAt?:string;estimatedUnperformedFen?:number;reason?:string;
  lines:{orderId:string;paymentId:string;channel:FinanceChannel;sku:string;paidAt:string;startsAt:string;paidFen:number;serviceFen:number;estimatedUnperformedFen:number}[];
}
export const getAnnualBreakdown=(orderId:string) => get<AnnualBreakdown>(`/refund-reviews/quote/${encodeURIComponent(orderId)}/annual-breakdown`);
export const getRefundReviews = (params: { status?: RefundReviewStatus; orderId?: string; pageNum: number }) =>
  get<AdminPage<RefundReview>>('/refund-reviews', params);
export const submitRefundReview = (body: { requestId: string; orderId: string; fingerprint: string; note: string }) =>
  post<RefundReview>('/refund-reviews', body);
export const decideRefundReview = (id: string, decision: 'APPROVE' | 'REJECT', note: string) =>
  post<RefundReview>(`/refund-reviews/${encodeURIComponent(id)}/decision`, { decision, note });
export interface RefundExecution {
  reviewId: string; refundId: string; orderId: string; amountFen: number; refundPoints?: string; cutoffAt?: string;
  status: 'QUEUED' | 'PROCESSING' | 'REVIEW' | 'SUCCEEDED'; detail?: string; refundedAt?: string; providerReference?: string;
}
export const getRefundExecution = (id: string) => get<RefundExecution | null>(`/refund-reviews/${encodeURIComponent(id)}/execution`);
export const getRefundExecutionChannels = () => get<FinanceChannel[]>('/refund-reviews/execution/channels');
export const executeRefund = (id: string) =>
  post<{ execution: RefundExecution | null; quoteStale: boolean }>(`/refund-reviews/${encodeURIComponent(id)}/execution`, {});
export const recheckRefundExecution = (id: string) =>
  post<RefundExecution>(`/refund-reviews/${encodeURIComponent(id)}/execution/recheck`, {});
