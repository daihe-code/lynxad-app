import { apiGet } from '@/api/http';
import type { OrderView } from './billingApi';

export type BillProject = 'SUBSCRIPTION' | 'PURCHASE' | 'RENEWAL' | 'UPGRADE' | 'POINT_RECHARGE';
export type BillStatus = 'PAID' | 'PENDING_PAY' | 'CANCEL_PENDING' | 'CLOSED' | 'REFUND_PENDING' | 'PARTIAL_REFUND' | 'REFUNDED' | 'PAID_UNVERIFIED';
export interface BillFilters { project?: BillProject; status?: BillStatus; from?: string; to?: string; search?: string }
export interface PaymentBill {
  id: string; title: string; project: BillProject; status: BillStatus; method?: string | null; at: string;
  paymentTime: boolean; dueFen: number; paidFen?: number | null; refundedFen: number; refundPendingFen: number;
}
export interface BillTotals { count: number; paidFen: number; refundedFen: number; refundPendingFen: number; netFen: number }
export interface InvoiceBalance { status: string; availableFen: number; issuedFen: number; pendingFen: number }
export interface BillPage { invoices?: Record<string, InvoiceBalance>; items: PaymentBill[]; totals: BillTotals; page: number; pageSize: number }
const path = '/api/v1/billing/bills';
const quiet = { 'X-Quiet-Request': 'true' };
export const listPaymentBills = (filters: BillFilters,page: number,signal?: AbortSignal) =>
  apiGet<BillPage>(`${path}/history`, { params: { ...filters, page, pageSize: 10 }, signal, headers: quiet });
export const exportPaymentBills = (filters: BillFilters,signal?: AbortSignal) =>
  apiGet<PaymentBill[]>(`${path}/export`, { params: filters, signal, headers: quiet });
export const getBillOrder = (id: string,signal?: AbortSignal) =>
  apiGet<OrderView>(`${path}/orders/${encodeURIComponent(id)}`, { signal, headers: quiet });
export interface ReconciliationTicket {
  id: string;
  category: 'PAYMENT' | 'REFUND' | 'FULFILLMENT' | 'POINTS';
  status: 'OPEN' | 'REVIEWED';
  openedAt: string;
  reviewedAt?: string | null;
}
export const getOrderReconciliation = (id: string,signal?: AbortSignal) =>
  apiGet<ReconciliationTicket[]>(`${path}/orders/${encodeURIComponent(id)}/reconciliation`, { signal, headers: quiet });
