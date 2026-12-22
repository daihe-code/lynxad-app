import type { ContractSeries, ContractSku, ContractState, ContractTerm } from './contractApi';

const counts = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 4 });
const prices = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

export function formatCount(value?: number) {
  return typeof value === 'number' && Number.isFinite(value) ? counts.format(value) : '—';
}

export const formatPlanPrice = (fen: number) => `¥${prices.format(fen / 100)}`;
export const termLabel = (term: ContractTerm) => term === 'TRIAL' ? '7天体验' : term === 'YEAR' ? '包年' : '包月';
export const seriesLabel = (series: ContractSeries) => series === 'TEAM' ? '团队协作' : '个人工作';
export const shortPlanName = (sku: ContractSku) => sku.name.replace(/^(个人|团队)(?=.+)/, '');
export const parseTerm = (value: unknown): ContractTerm | undefined => value === 'MONTH' || value === 'YEAR' ? value : undefined;

export function seriesPlans(catalog: readonly ContractSku[], series: ContractSeries) {
  return catalog.filter(sku => sku.series === series).sort((a, b) => a.rank - b.rank);
}

export function planPrice(sku: ContractSku, term: ContractTerm) {
  if (sku.code === 'P0' && !sku.yearFen) return { headline: formatPlanPrice(sku.monthFen), unit: '/7天', payment: '一次购买，体验7天' };
  return term === 'YEAR'
    ? { headline: formatPlanPrice(sku.yearFen / 12), unit: '/月（折合）', payment: `一次支付 ${formatPlanPrice(sku.yearFen)} / 年` }
    : { headline: formatPlanPrice(sku.monthFen), unit: '/月', payment: '按月支付' };
}

const headlinePrices = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 });
export function catalogCardPrice(sku: ContractSku, term: ContractTerm) {
  const annual = term === 'YEAR';
  const monthlyEquivalent = annual ? sku.yearFen / 12 : sku.monthFen;
  if (sku.version === 'subscription-v4.1') {
    const price = (fen: number) => '¥' + (annual && sku.code !== 'P0'
      ? (fen / 100).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
      : headlinePrices.format(fen / 100));
    if (sku.code === 'P0') return { headline: price(sku.monthFen), comparison: '', contract: '一次购买，体验7天', renewal: '', payment: '体验积分到期不结转' };
    const standard = sku.standardMonthFen ?? sku.monthFen;
    const promo = !annual && standard > sku.monthFen;
    return {
      headline: price(monthlyEquivalent), comparison: standard > monthlyEquivalent ? '¥' + headlinePrices.format(standard / 100) : '',
      contract: annual ? '首年 ' + price(sku.yearFen) : (promo ? '首月 ' : '每月 ') + price(sku.monthFen),
      renewal: annual ? '次年按当前价 ' + price(sku.yearFen) : '续月 ' + price(standard),
      payment: annual ? '按年支付 · 上方为折合月价' : promo ? '首购优惠，次月恢复标准月价' : '按月支付 · 续订以报价为准',
    };
  }
  const comparison = annual ? sku.monthFen : sku.standardMonthFen;
  return {
    headline: annual ? formatPlanPrice(monthlyEquivalent) : `¥${headlinePrices.format(monthlyEquivalent / 100)}`,
    comparison: comparison != null && comparison > monthlyEquivalent ? formatPlanPrice(comparison) : '',
    contract: annual ? `首年 ${formatPlanPrice(sku.yearFen)}` : `首月 ${formatPlanPrice(sku.monthFen)}`,
    renewal: annual ? '次年按续订报价' : '次月按续订报价',
    payment: annual ? '按年一次支付 · 以上为折合月价' : '按月支付 · 以上为每月实付',
  };
}

export function annualSavings(plans: readonly ContractSku[]) {
  if (!plans.length) return undefined;
  const rates = plans.filter(sku => sku.yearFen > 0).map(sku => {
    const base = sku.standardMonthFen ?? sku.monthFen;
    return base > 0 ? 100 * (1 - sku.yearFen / (12 * base)) : 0;
  });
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
    { label: '可接入广告账户', values: plans.map(sku => `${formatCount(sku.accounts)} 个`) },
    { label: '成员名额（含所有者）', values: plans.map(sku => `${formatCount(sku.members)} 人`) },
  ];
  if (plans.some(sku => sku.version === 'subscription-v4.1')) {
    const units = (cost: number, suffix: string) => plans.map(sku => '约' + Math.floor(sku.monthlyPoints / cost) + suffix);
    return [
      { label: '每服务月积分', values: plans.map(sku => formatCount(sku.monthlyPoints) + (sku.code === 'P0' ? ' / 7天' : '')) },
      { label: '可接入广告账户', values: plans.map(sku => formatCount(sku.accounts) + '个') },
      { label: '使用人数（含所有者）', values: plans.map(sku => formatCount(sku.members) + '人') },
      { label: '基础20秒720p视频', values: units(2400, '条') },
      { label: '独立图片', values: units(50, '张') },
      { label: '五图图文图片部分', values: units(250, '套') },
      { label: '推荐、盯盘等模型任务', values: plans.map(() => '按任务报价使用积分') },
      { label: '积分增购', values: plans.map(sku => sku.code === 'P0' ? '暂不开放' : '有效订阅内支持') },
    ];
  }
  if (series === 'TEAM') rows.push({ label: '客户空间', values: plans.map(sku => `${formatCount(sku.spaces)} 个`) });
  else rows.push({ label: '成员权限与账户隔离', values: plans.map(() => '单人独立使用') });
  rows.push(
    { label: '智能生成与爆款复刻', values: plans.map(sku => sku.monthlyPoints > 0 ? '按积分使用' : '—') },
    { label: '广告计划创建与发布', values: plans.map(sku => sku.accounts > 0 ? '可用' : '—') },
    { label: '持续盯盘与自动优化', values: plans.map(sku => sku.monitoring ? '包含' : '不包含') },
  );
  return rows;
}
