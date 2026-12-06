import { apiGet, apiPost } from '@/api/http';
import type { OrderView } from './billingApi';
export type ContractTerm = 'MONTH' | 'YEAR';
export type ContractSeries = 'PERSONAL' | 'TEAM';
export interface ContractSku {
  code: string; name: string; series: ContractSeries; rank: number; monthFen: number; yearFen: number;
  monthlyPoints: number; accounts: number; members: number; spaces: number; monitoring: boolean;
  version: string; termsVersion: string;
}
export interface ContractQuote {
  id: string; sku: ContractSku; term: ContractTerm; action: 'START'|'UPGRADE'|'NEXT';
  amountFen: number; bonusPoints: number; startsAt?: string; endsAt?: string; expiresAt: string;
  newTeamName?: string | null; fulfilledTeamId?: string | null;
  status: 'QUOTE'|'AWAITING_PAYMENT'|'PAYMENT_RECORDED'|'SCHEDULED'|'FULFILLED'|'REVIEW_REQUIRED'|'BLOCKED_CAPACITY';
}
export interface SubscriptionContract {
  sku: ContractSku; term: ContractTerm; startsAt: string; endsAt: string; nextGrantAt?: string;
  monthsGranted: number; status: 'ACTIVE'|'SCHEDULED'|'BLOCKED_CAPACITY';
}
export interface ContractState { current?: SubscriptionContract; next?: SubscriptionContract; outstanding?: ContractQuote;
  workspaceSeries?: ContractSeries; ownedTeamId?: string | null }
const root = '/api/v1/billing/contracts';
const quiet = { headers: { 'X-Quiet-Request': 'true' } };
export const listContractSkus = () => apiGet<ContractSku[]>(root + '/catalog');
export const getContracts = () => apiGet<ContractState>(root);
export const quoteContract = (planCode: string,term: ContractTerm,signal?: AbortSignal,newTeamName?: string) =>
  apiPost<ContractQuote>(root + '/quotes',{planCode,term,newTeamName},{...quiet,signal});
export const checkoutContract = (quote: ContractQuote) =>
  apiPost<OrderView>(root + '/quotes/'+encodeURIComponent(quote.id)+'/checkout',{termsVersion:quote.sku.termsVersion},quiet);
export const getContractOrder = (id: string,signal?: AbortSignal) =>
  apiGet<ContractQuote | null>(root+'/orders/'+encodeURIComponent(id),{...quiet,signal});
export const refreshContracts = () => apiPost<ContractState>(root+'/refresh',{},quiet);
