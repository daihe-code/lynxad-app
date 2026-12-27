import type { BillProject, BillStatus, PaymentBill } from './paymentBillsApi';

export const billProjects: Record<BillProject, string> = {
  PURCHASE: '套餐购买', RENEWAL: '套餐续订', UPGRADE: '升级补差', POINT_RECHARGE: '积分增购', SUBSCRIPTION: '套餐订阅（全部）',
};
export const billStatuses: Record<BillStatus, string> = { PAID: '已支付', PENDING_PAY: '待支付', CANCEL_PENDING: '取消处理中', CLOSED: '已关闭',
  REFUND_PENDING: '退款处理中', PARTIAL_REFUND: '已部分退款', REFUNDED: '已退款', PAID_UNVERIFIED: '收款待核对' };
const methods: Record<string, string> = { CREDIT: '套餐折抵', ALIPAY: '支付宝', WECHAT: '微信支付', WX: '微信支付', MOCK: '演示支付', ADMIN: '后台调整' };
export const paymentMethodLabel = (method?: string | null) => method ? methods[method] || method : '—';
const beijingDate = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' });
const beijingTime = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' });
export function defaultBillDates(now = new Date()) {
  const today = beijingDate.format(now);
  return { from: `${today.slice(0,7)}-01`, to: today };
}
export function billTime(value: string) {
  const at = Date.parse(value);
  return Number.isFinite(at) ? beijingTime.format(at) : '';
}
export const billYuan = (fen?: number | null) => fen == null ? '' : (fen/100).toFixed(2);
export function paymentBillCsv(rows: PaymentBill[]) {
  return [['订单号','项目类型','项目','时间口径','时间（北京时间）','应付（元）','实付（元）','已退款（元）','退款中（元）','支付方式','状态'],
    ...rows.map(row => [row.id,billProjects[row.project],row.title,row.paymentTime ? '支付时间' : '创建时间',billTime(row.at),
      billYuan(row.dueFen),billYuan(row.paidFen),billYuan(row.refundedFen),billYuan(row.refundPendingFen),paymentMethodLabel(row.method),billStatuses[row.status]])];
}
