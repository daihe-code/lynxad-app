export const pointKinds = {
  RECHARGE: '积分充值',
  SETTLE: '积分消耗',
  GRANT: '套餐赠送',
  SWITCH_TAIL: '套餐变更余款换分',
  ADMIN_CREDIT: '后台增加',
  ADMIN_DEBIT: '后台扣减',
  CASH_HOLD: '退款锁定',
  CASH_REFUND: '原路退款积分核销',
  REFUND: '积分退回',
  RESERVE: '预占',
  RELEASE: '释放预占',
  EXPIRE: '积分到期',
  CREDIT: '其他入账',
  OTHER: '其他记录',
};

export type PointKind = keyof typeof pointKinds;
export interface PointLedgerAccount { userId: string; name?: string | null; phoneSuffix?: string | null; role?: string | null }
export interface PointLedgerItem { unit: string; quantity: number; unitPoints: string; points: string }
export interface PointLedgerEntry {
  id: string;
  kind: PointKind;
  amount: string;
  availableChange: string | null;
  account: PointLedgerAccount | null;
  reference: string | null;
  createdAt: string;
  advertiserId?: string | null;
  items?: PointLedgerItem[];
}
export interface PointLedgerPage { records: PointLedgerEntry[]; accounts: PointLedgerAccount[]; page: number; hasMore: boolean; netConsumed?: string | null }
export interface PointLedgerQuery { page: number; account?: string; kind?: PointKind; from?: string; to?: string }

const taskNames: Record<string, string> = {
  analysis: '商品深度分析',
  remake: '爆款复刻',
  initial: '批量生成素材',
  addition: '新增素材',
  regenerate: '重新生成素材',
  retry: '重试生成素材',
  optimization: '自动生成素材',
  title: '生成标题',
};
export const ledgerTaskName = (reference: string | null) => reference ? taskNames[reference.split(':', 1)[0]] : undefined;

export function formatLedgerPoints(value: string | null, signed = false): string {
  if (value === null) return '—';
  const [whole, fraction] = value.replace(/^-/, '').split('.');
  const digits = fraction?.replace(/0+$/, '') || '';
  const prefix = value.startsWith('-') ? '−' : signed && (whole !== '0' || digits) ? '+' : '';
  return prefix + BigInt(whole).toLocaleString('zh-CN') + (digits ? `.${digits}` : '');
}
