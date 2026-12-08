import type { ContractSeries, ContractSku, ContractState, ContractTerm } from './contractApi';

const counts = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 4 });
const prices = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

export function formatCount(value?: number) {
  return typeof value === 'number' && Number.isFinite(value) ? counts.format(value) : '—';
}

export const formatPlanPrice = (fen: number) => `¥${prices.format(fen / 100)}`;
export const termLabel = (term: ContractTerm) => term === 'YEAR' ? '包年' : '包月';
export const seriesLabel = (series: ContractSeries) => series === 'TEAM' ? '团队协作' : '个人工作';
export const shortPlanName = (sku: ContractSku) => sku.name.replace(/^(个人|团队)(?=.+)/, '');
export const parseTerm = (value: unknown): ContractTerm | undefined => value === 'MONTH' || value === 'YEAR' ? value : undefined;

export function seriesPlans(catalog: readonly ContractSku[], series: ContractSeries) {
  return catalog.filter(sku => sku.series === series).sort((a, b) => a.rank - b.rank);
}

export function planPrice(sku: ContractSku, term: ContractTerm) {
  return term === 'YEAR'
    ? { headline: formatPlanPrice(sku.yearFen / 12), unit: '/月（折合）', payment: `一次支付 ${formatPlanPrice(sku.yearFen)} / 年` }
    : { headline: formatPlanPrice(sku.monthFen), unit: '/月', payment: '按月支付' };
}

export function annualSavings(plans: readonly ContractSku[]) {
  if (!plans.length) return undefined;
  const rates = plans.map(sku => sku.monthFen > 0 ? 100 * (1 - sku.yearFen / (12 * sku.monthFen)) : 0);
  const rate = Math.round((rates[0] ?? 0) * 100) / 100;
  return rate > 0 && rates.every(other => Math.abs(other - rate) < 0.005) ? rate : undefined;
}

export function currentTier(state: ContractState, sku: ContractSku) {
  return state.current?.sku.series === sku.series && state.current.sku.code === sku.code;
}

export function planAction(state: ContractState, sku: ContractSku, term: ContractTerm, hasPaidSubscription: boolean) {
  if (sku.series === 'TEAM' && state.workspaceSeries === 'PERSONAL') {
    return state.ownedTeamId ? '进入已有团队' : '开通独立团队';
  }
  const current = state.current;
  if (current && currentTier(state, sku)) return current.term === term ? '预约续订' : `下期改为${termLabel(term)}`;
  if (current?.sku.series === sku.series && current.term === term
    && current.sku.rank < sku.rank && current.sku.monthFen < sku.monthFen
    && current.sku.monthlyPoints <= sku.monthlyPoints && current.sku.accounts <= sku.accounts
    && current.sku.members <= sku.members && current.sku.spaces <= sku.spaces) return '查看升级补差';
  return hasPaidSubscription ? '查看下期报价' : '查看订阅报价';
}

export function benefitRows(series: ContractSeries, plans: readonly ContractSku[]) {
  const rows = [
    { label: '每服务月积分', values: plans.map(sku => formatCount(sku.monthlyPoints)) },
    { label: '广告账户名额', values: plans.map(sku => `${formatCount(sku.accounts)} 个`) },
    { label: '成员名额（含所有者）', values: plans.map(sku => `${formatCount(sku.members)} 人`) },
  ];
  if (series === 'TEAM') rows.push({ label: '客户空间', values: plans.map(sku => `${formatCount(sku.spaces)} 个`) });
  rows.push({ label: '盯盘和优化', values: plans.map(sku => sku.monitoring ? '包含' : '不包含') });
  return rows;
}
