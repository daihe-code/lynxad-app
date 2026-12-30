import { apiGet, apiPost, apiPut } from '@/api/http';
import type { OrderView } from './billingApi';
export type ContractTerm = 'MONTH' | 'YEAR' | 'TRIAL';
export type ContractSeries = 'PERSONAL' | 'TEAM';
export interface ContractSku {
  code: string; name: string; series: ContractSeries; rank: number; monthFen: number; yearFen: number;
  standardMonthFen?: number;
  monthlyPoints: number; accounts: number; spaces: number; monitoring: boolean;
  version: string; termsVersion: string;
}
export interface ContractQuote {
  id: string; sku: ContractSku; term: ContractTerm; action: 'START'|'UPGRADE'|'NEXT'|'SWITCH';
  conversion?: {
    unusedMonths:number; creditFen:number; priceFen:number; extraMonths:number; remainderFen:number; monthlyFen:number;
    points?: {
      firstMonthEndMs: number; remainderPoints: number;
      balances: { expiresAtMs: number; points: number }[];
    } | null;
    renewal?: { orderId: string; version: number; months: number; creditFen: number } | null;
  };
  amountFen: number; bonusPoints: number; startsAt?: string; endsAt?: string; expiresAt: string;
  status: 'QUOTE'|'AWAITING_PAYMENT'|'PAYMENT_RECORDED'|'SCHEDULED'|'CREDITED'|'FULFILLED'|'REVIEW_REQUIRED'|'BLOCKED_CAPACITY'|'CANCEL_REQUESTED'|'REFUND_LOCKED'|'REFUNDED';
}
export interface SubscriptionContract {
  sku: ContractSku; term: ContractTerm; startsAt: string; endsAt: string; nextGrantAt?: string;
  monthsGranted: number; status: 'ACTIVE'|'SCHEDULED'|'BLOCKED_CAPACITY'; id: string; scheduledChange: boolean;
}
export interface RetentionChoice { accounts: string[]; spaces: string[] }
export interface RetentionItem { id: string; name: string; required: boolean; advertiserId?: string; spaceId?: string }
export interface RetentionOptions { target: ContractSku; accounts: RetentionItem[]; spaces: RetentionItem[]; saved?: RetentionChoice }
export interface ScheduledCancellation {
  orderId: string; requestedAt: string;
  status: 'PENDING'|'APPROVED'|'REJECTED'|'STALE'|'REFUND_PROCESSING'|'REFUND_REVIEW'|'REFUNDED';
}
export interface ContractState { trialEligible?: boolean; current?: SubscriptionContract; next?: SubscriptionContract; outstanding?: ContractQuote; renewalCreditable?: boolean }
const root = '/api/v1/billing/contracts';
const quiet = { headers: { 'X-Quiet-Request': 'true' } };
export const listContractSkus = () => apiGet<ContractSku[]>(root + '/catalog');
export const getContracts = () => apiGet<ContractState>(root);
export const quoteContract = (planCode: string,term: ContractTerm,signal?: AbortSignal,retention?: RetentionChoice) =>
  apiPost<ContractQuote>(root + '/quotes',{planCode,term,retention},{...quiet,signal});
export const checkoutContract = (quote: ContractQuote) =>
  apiPost<OrderView>(root + '/quotes/'+encodeURIComponent(quote.id)+'/checkout',{
    termsVersion:quote.sku.termsVersion, confirmedPointsExpiryMs:quote.conversion?.points?.firstMonthEndMs,
  },quiet);
export const getContractOrder = (id: string,signal?: AbortSignal) =>
  apiGet<ContractQuote | null>(root+'/orders/'+encodeURIComponent(id),{...quiet,signal});
export const refreshContracts = () => apiPost<ContractState>(root+'/refresh',{},quiet);
const orderPath = (id: string) => root+'/orders/'+encodeURIComponent(id);
export const getRetentionOptions = (planCode: string,signal?: AbortSignal) =>
  apiGet<RetentionOptions>(root+'/retention-options',{...quiet,signal,params:{planCode}});
export const getScheduledRetention = (id: string) => apiGet<RetentionOptions>(orderPath(id)+'/retention',quiet);
export const saveScheduledRetention = (id: string,choice: RetentionChoice) =>
  apiPut<ContractState>(orderPath(id)+'/retention',choice,quiet);
export const getScheduledCancellation = (id: string,signal?: AbortSignal) =>
  apiGet<ScheduledCancellation|null>(orderPath(id)+'/cancellation',{...quiet,signal});
export const cancelScheduledContract = (id: string) =>
  apiPost<ScheduledCancellation>(orderPath(id)+'/cancellation',{},quiet);
