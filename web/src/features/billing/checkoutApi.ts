import { apiPost } from '@/api/http';
import type { OrderView, PaymentView } from './billingApi';

export interface CheckoutPurchase {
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
}
export const prepareCheckout = (id: string, signal: AbortSignal) =>
  apiPost<CheckoutView>(`/api/v1/billing/checkout/orders/${encodeURIComponent(id)}/prepare`, { version: 'cashier-v1' },
    { signal, headers: { 'X-Quiet-Request': 'true' } });
