import { apiGet, apiPatch, apiPost } from "@/api/http";

export interface PlanItem {
  code: "BASIC" | "PROFESSIONAL" | "FLAGSHIP";
  name: string;
  listPriceFen: number;
  listPriceYuan: number;
  adAccountLimit: number;
  periodPoints: number;
  suitableFor: string;
  benefits: string[];
  current: boolean;
  action: "CURRENT" | "UPGRADE" | "DOWNGRADE" | "SUBSCRIBE";
}

export interface SubscriptionView {
  hasPaidSubscription: boolean;
  trialMapped: boolean;
  planCode: string;
  planName: string;
  listPriceYuan: number;
  discountLabel?: string | null;
  periodStart?: string | null;
  periodEnd?: string | null;
  remainingDays: number;
  autoRenew?: boolean | null;
  payMethod?: string | null;
  status?: string | null;
}

export interface OrderView {
  orderId: string;
  type: string;
  planCode: string;
  fromPlanCode?: string | null;
  payableFen: number;
  payableYuan: number;
  discountLabel?: string | null;
  status: string;
  paymentExpiresAt?: string | null;
  paymentExpired?: boolean;
  cancellationNotice?: string | null;
  cancellationRequested?: boolean;
}

export interface PaymentView {
  paymentId: string;
  channel: string;
  codeUrl?: string | null;
  mockReady: boolean;
  mockNonce?: string | null;
  status: string;
}

export interface BillItem {
  id: string;
  billDate: string;
  title: string;
  amountFen: number;
  amountYuan: number;
  amountNote?: string | null;
  payMethod: string;
  status: "PAID" | "PENDING_DEBIT" | "REFUNDED" | "REFUND_PENDING";
  canDownloadInvoice: boolean;
}

export interface PaymentCase {
  paymentId: string;
  kind: string;
  status: string;
  channel: string;
  amountFen: number;
  paidAt: string;
  refundId?: string | null;
  canRequestRefund: boolean;
}
export interface PaymentAfterSales { orderId: string; fulfillment: string; cases: PaymentCase[] }
const afterSalesPath = (id: string) => `/api/v1/billing/orders/${encodeURIComponent(id)}/after-sales`;
export const paymentAfterSales = (id: string, signal?: AbortSignal) =>
  apiGet<PaymentAfterSales>(afterSalesPath(id), { signal, headers: { 'X-Quiet-Request': 'true' } });
export const reconcileOriginalPayment = (id: string) =>
  apiPost<PaymentAfterSales>(`${afterSalesPath(id)}/reconcile`, {}, { headers: { 'X-Quiet-Request': 'true' } });
export const requestOriginalRefund = (id: string, paymentId: string) =>
  apiPost<PaymentAfterSales>(`${afterSalesPath(id)}/${encodeURIComponent(paymentId)}/refund`, {}, { headers: { 'X-Quiet-Request': 'true' } });

export function listPlans() {
  return apiGet<{ items: PlanItem[] }>("/api/v1/billing/plans");
}

export function getSubscription() {
  return apiGet<SubscriptionView>("/api/v1/billing/subscription");
}

export function patchAutoRenew(autoRenew: boolean) {
  return apiPatch<SubscriptionView>("/api/v1/billing/subscription", { autoRenew });
}

export function createOrder(planCode: string) {
  return apiPost<OrderView>("/api/v1/billing/orders", { planCode });
}

export function getPendingOrder() {
  return apiGet<OrderView | null>("/api/v1/billing/orders/pending");
}

// A timed-out POST may have committed. The cashier reconciles it by ID, never by resubmitting.
const cancellationRequest = { timeout: 3000, headers: { 'X-Quiet-Request': 'true' } };
export function closeOrder(orderId: string) {
  return apiPost<OrderView>(`/api/v1/billing/orders/${encodeURIComponent(orderId)}/close`, {},
    cancellationRequest);
}

export function createPayment(orderId: string) {
  return apiPost<PaymentView>("/api/v1/billing/payments", { orderId, deferAlipayCheckout: true });
}

export function openAlipayCheckout(orderId: string, signal: AbortSignal) {
  return apiPost<PaymentView>('/api/v1/billing/payments/alipay/checkout', { orderId },
    { signal, headers: { 'X-Quiet-Request': 'true' } });
}

export function checkOrderPayment(orderId: string, signal?: AbortSignal) {
  return apiPost<OrderView>(`/api/v1/billing/orders/${encodeURIComponent(orderId)}/check-payment`, {},
    signal ? { signal, headers: { 'X-Quiet-Request': 'true' } } : undefined);
}

export const isBillingOrderId = (id: unknown): id is string =>
  typeof id === 'string' && /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(id);

export function alipayCheckoutUrl(payment?: PaymentView) {
  if (payment?.channel !== 'ALIPAY' || !payment.codeUrl) return undefined;
  if (payment.codeUrl.startsWith('/subscription/alipay-checkout?')) {
    const url = new URL(payment.codeUrl, window.location.origin);
    const kind = url.searchParams.get('kind');
    if (url.origin === window.location.origin && url.pathname === '/subscription/alipay-checkout' && !url.hash
        && isBillingOrderId(url.searchParams.get('order')) && (kind === 'package' || kind === 'recharge')) return url.href;
    return undefined;
  }
  return alipayGatewayUrl(payment);
}

export function alipayGatewayUrl(payment?: PaymentView) {
  if (payment?.channel !== 'ALIPAY' || !payment.codeUrl) return undefined;
  try {
    const url = new URL(payment.codeUrl);
    const gateways = ['openapi.alipay.com', 'openapi.alipaydev.com', 'openapi-sandbox.dl.alipaydev.com'];
    if (url.protocol === 'https:' && !url.username && !url.password
        && !url.port && !url.hash && gateways.includes(url.hostname) && url.pathname === '/gateway.do'
        && url.searchParams.getAll('method').length === 1
        && url.searchParams.get('method') === 'alipay.trade.page.pay') return url.href;
  } catch {
    return undefined;
  }
}

// Only embed an official, separately signed QR for the same Page Pay attempt.
// Never derive the frame URL by editing the signature or encoding the desktop link.
export function alipayFrameUrl(payment: PaymentView | undefined, raw: string | null | undefined, fen: number) {
  if (!payment?.paymentId || !raw || !Number.isSafeInteger(fen) || fen <= 0) return;
  const page = alipayGatewayUrl(payment);
  const frame = alipayGatewayUrl({ ...payment, codeUrl: raw });
  if (!page || !frame) return;
  try {
    const full = new URL(page), qr = new URL(frame);
    if (full.origin !== qr.origin || qr.searchParams.has('return_url')) return;
    const details = (url: URL) => {
      const params = url.searchParams;
      if (['sign', 'app_id', 'biz_content'].some(k => params.getAll(k).length !== 1 || !params.get(k))) return;
      const biz = JSON.parse(params.get('biz_content')!);
      if (biz.out_trade_no === payment.paymentId && biz.total_amount === (fen / 100).toFixed(2)
          && biz.product_code === 'FAST_INSTANT_TRADE_PAY' && biz.time_expire) return biz;
    };
    const a = details(full), b = details(qr);
    if (a?.qr_pay_mode === '2' && b?.qr_pay_mode === '4' && Number(b.qrcode_width) === 200
        && a.time_expire === b.time_expire && full.searchParams.get('app_id') === qr.searchParams.get('app_id')) return frame;
  } catch { /* Keep the independent full-page fallback, never mount an invalid frame. */ }
}

export function mockComplete(paymentId: string, success: boolean, nonce: string) {
  return apiPost<PaymentView>(`/api/v1/billing/payments/${paymentId}/mock-complete`, { success, nonce });
}

export function listBills() {
  return apiGet<{ items: BillItem[] }>("/api/v1/billing/bills");
}

export interface GenerationAccess {
  enabled: boolean;
  balanceStatus: 'SUFFICIENT' | 'LOW' | 'EMPTY' | null;
  availablePoints?: number | null;
}
export function pointsBalanceWarning(access?: GenerationAccess) {
  if (!access?.enabled) return '';
  if (access.availablePoints != null && access.availablePoints < 0) {
    const debt = Math.abs(access.availablePoints).toLocaleString('zh-CN', { maximumFractionDigits: 4 });
    return `积分不足，当前欠 ${debt} 积分。充值将先抵扣所欠积分，余额大于 0 后可发起新任务。`;
  }
  if (access.balanceStatus === 'LOW') return '积分余额较低，超出余额的部分将在充值时抵扣。';
  return access.balanceStatus === 'EMPTY' ? '积分不足，请充值后再发起生成任务。' : '';
}
export const getGenerationAccess = (signal?: AbortSignal) =>
  apiGet<GenerationAccess>('/api/v1/billing/points/generation-access', { signal, headers: { 'X-Quiet-Request': 'true' } });

export interface RechargeOption { code: string; priceFen: number; points: number; validityMonths: number }
export interface RechargeCatalog {
  availability: 'AVAILABLE' | 'PAID_SUBSCRIPTION_REQUIRED' | 'DISABLED';
  options: RechargeOption[];
  pending: OrderView | null;
}
export const getRechargeCatalog = () => apiGet<RechargeCatalog>('/api/v1/billing/points/recharge-catalog', { headers: { 'X-Quiet-Request': 'true' } });
export const createRecharge = (code: string, key: string) =>
  apiPost<OrderView>('/api/v1/billing/points/orders', { code }, { headers: { 'Idempotency-Key': key } });
export const rechargeStatus = (id: string) => apiGet<OrderView>(`/api/v1/billing/points/orders/${encodeURIComponent(id)}`);
export const closeRecharge = (id: string) => apiPost<OrderView>(`/api/v1/billing/points/orders/${encodeURIComponent(id)}/close`, {}, cancellationRequest);
