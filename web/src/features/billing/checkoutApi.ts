import { apiPost,apiGet } from '@/api/http';
import type { OrderView, PaymentView } from './billingApi';

import type { ContractQuote } from './contractApi';

export interface CheckoutPurchase {
  quote?: ContractQuote;
  rechargePoints?: number;
  key: string;
  title: string;
  payableFen: number;
  details: string[];
  createOrder: () => Promise<OrderView>;
}
export interface CheckoutView {
  order: OrderView;
  payment: PaymentView | null;
  confirming: boolean;
  pagePayReady?: boolean;
  alipayQrUrl?: string | null;
}
export interface Rules { channel?:'WECHAT'|'ALIPAY'|'MOCK'|null; version:string;digest?:string;service?:string;refund?:string;points?:string }
export const checkoutRules = (orderId:string|undefined,signal:AbortSignal) =>
  apiGet<Rules>('/api/v1/billing/checkout/rules',{params:{orderId},signal});
export const prepareCheckout = (id: string, signal: AbortSignal, version:string, deferPagePay:boolean) =>
  apiPost<CheckoutView>(`/api/v1/billing/checkout/orders/${encodeURIComponent(id)}/prepare`, { version, deferPagePay },
    { signal, headers: { 'X-Quiet-Request': 'true' } });
