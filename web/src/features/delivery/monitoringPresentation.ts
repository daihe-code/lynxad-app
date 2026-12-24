import type { OptimizationRules, MonitoringCoverage, MonitoringReport, MonitoringRecommendation, OptimizationDetails, OptimizationEvent } from './optimizationApi';
import type { PlanStatusDisplay } from './planStatus';
import { planStatusDisplay } from './planStatus.ts';

const names: Record<string, string> = {
  DELIVERY: '投放条件', OBJECTS: '素材与调控任务', DATA: '数据更新',
  SPEND: '消耗保护', ROI: '目标ROI保护', GROWTH: '增长机会观察',
};
const labels = { ISSUE: '发现异常', STOPPED: '已停止', WAITING: '待核实', CHECKED: '已检查', PARTIAL: '部分可用' };

export function checkTime(value?: string | null) {
  if (!value || !Number.isFinite(Date.parse(value))) return '—';
  return new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false,
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' });
}
const amount = (value: string) => '¥' + Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 });
function spendText(report?: MonitoringReport) {
  if (!report?.complete || !report.fetched_at || report.daily_spend == null || !String(report.daily_spend).trim() || !(Number(report.daily_spend) >= 0)) return '';
  const start = report.first_daily_spend;
  const range = start != null && Number(start) >= 0 && Number(start) !== Number(report.daily_spend);
  return '当日消耗 ' + (range ? amount(start) + ' → ' : '') + amount(report.daily_spend);
}

// A report fetch is not evidence of the platform's conversion or refund update time.
function dataText(check: MonitoringCoverage, report?: MonitoringReport) {
  const stamp = [check.dataAsOf && '数据截至 ' + checkTime(check.dataAsOf),
    check.fetchedAt && '报表读取于 ' + checkTime(check.fetchedAt)].filter(Boolean).join('；');
  const sales = report?.complete ? (report.daily_net_revenue == null ? '报表未返回净成交金额' : '净成交 ' + amount(report.daily_net_revenue)) : '';
  return [spendText(report), sales, stamp].filter(Boolean).join('；') || check.result;
}

export function checkRows(checks: MonitoringCoverage[], report?: MonitoringReport, waiting = false, taskError = '') {
  return checks.map(check => {
    const name = names[check.code] || check.scope;
    const row = { name, label: labels[check.status], result: check.result, tone: check.status };
    if (check.status === 'ISSUE' || check.status === 'STOPPED') return row;
    switch (check.code) {
      case 'DELIVERY':
        if (check.status === 'PARTIAL') return { ...row, label: '已查计划' };
        break;
      case 'OBJECTS':
        if (taskError) return { ...row, label: '检查受限', tone: 'LIMITED', result: taskError };
        if (waiting && check.status === 'WAITING') return { ...row, label: '等待投放' };
        break;
      case 'DATA':
        if (check.status !== 'WAITING') return { ...row, label: report?.complete ? '已读报表' : row.label, result: dataText(check, report) };
        break;
      case 'SPEND':
        if (waiting) return { ...row, tone: 'WAITING', label: '等待投放' };
        if (check.status === 'PARTIAL') return { ...row, label: '仅查金额' };
        break;
      case 'ROI':
      case 'GROWTH':
        if (waiting) return { ...row, tone: 'WAITING', label: '等待投放' };
        if (check.code === 'ROI' && check.status === 'CHECKED' && report?.actual_net_roi != null)
          return { ...row, result: '成熟窗口净成交ROI ' + report.actual_net_roi };
    }
    return row;
  });
}

export function monitoringPlanLabel(plan: PlanStatusDisplay, report?: MonitoringReport | null) {
  if (plan.group !== 'PAUSED' || plan.detail !== 'DISABLE') return plan.label;
  if (report?.delivery_pause_source === 'MANUAL') return '手动暂停';
  if (report?.delivery_pause_source === 'PROTECTION') return '消耗保护已暂停投放';
  return '已暂停';
}

export function monitoringFocus(data: OptimizationDetails, plan: PlanStatusDisplay, state: { label: string; reason: string }, verified: boolean) {
  const { view, coverage = [] } = data;
  const active = verified && view.policy.enabled && !view.holdReason && (!view.pendingRules || !!view.policy.rules) && !view.stale && !view.error
    && !['服务已停止', '授权失效', '已结束'].includes(state.label);
  const waiting = active && (plan.group === 'PAUSED' || state.label === '等待投放');
  const paused = waiting && plan.group === 'PAUSED';
  const manual = paused && plan.detail === 'DISABLE' && view.result?.delivery_pause_source === 'MANUAL';
  const protectedPause = paused && plan.detail === 'DISABLE' && view.result?.delivery_pause_source === 'PROTECTION';
  const spend = coverage.find(c => c.code === 'SPEND');
  const minutesMissing = active && !waiting && spend?.status === 'PARTIAL';
  const salesMissing = active && !waiting && coverage.some(c => c.code === 'DATA' && c.status === 'PARTIAL')
    && view.result?.daily_net_revenue == null;
  const basic = coverage.find(c => c.code === 'DELIVERY');
  const conditions: { title: string; description: string }[] = [];
  const roi = coverage.find(c => c.code === 'ROI');
  if (waiting) conditions.push({ title: paused ? '广告恢复投放' : '广告开始投放',
    description: spend?.result || '投放后重新记录每分钟消耗，等千川返回净成交金额后再判断跑飞。' });
  if (active && !waiting && spend?.status === 'WAITING') conditions.push({ title: '消耗保护', description: spend.result });
  if (minutesMissing) conditions.push({ title: '跑飞拦截', description: spend.result });
  if (salesMissing) conditions.push({ title: '成交数据', description: '千川报表未返回净成交金额，不能把它当作零成交。' });
  else if (active && !waiting && roi?.status === 'WAITING')
    conditions.push({ title: '目标ROI保护', description: roi.result });
  const hasIssue = basic?.status === 'ISSUE';
  // A running patrol can still be collecting ROI samples. Effective duration has stricter criteria.
  const monitoring = active && !view.pendingRules && plan.group === 'DELIVERING' && !hasIssue
    && (view.result?.state === 'WAITING_DATA' || view.result?.state === 'READY');
  const headline = manual ? '广告已手动暂停，盯盘规则保持开启'
    : protectedPause ? '广告已因消耗保护暂停，盯盘规则保持开启'
    : waiting ? '广告' + (plan.group === 'PAUSED' ? '已暂停' : '等待投放') + '，盯盘规则保持开启'
    : monitoring && state.label === '等待数据' ? '经营数据积累中'
    : monitoring && state.label === '盯盘中' ? '盯盘提示' : state.label;
  const description = waiting ? (hasIssue ? basic.result : paused
    ? '暂停期间仍会查看计划状态和当日报表。小灵不会自动恢复广告，如需继续投放，请在计划列表手动恢复。'
    : '计划开始投放后，小灵会按你设置的规则检查消耗和成交。')
    : state.reason || (state.label === '持续无曝光' ? '请核对商品、素材、预算及投放设置。' : '');
  const follow = !active ? (basic?.status === 'STOPPED' ? basic.result : state.reason)
    : basic?.result;
  return {
    active, monitoring, waiting, paused, manual, headline, description, conditions, follow,
    warning: minutesMissing ? spend.result : '',
    frozenDuration: waiting || !active || (view.result?.monitoring_active ?? view.result?.effective_monitoring) === false,
    ruleNote: active ? [waiting ? '投放后按以下规则检查' : '', minutesMissing ? '本轮只检查当日消耗，不判断跑飞' : '',
      '新增投入和恢复广告均需确认'].filter(Boolean).join('；') + '。' : '',
  };
}

export function monitoringTodos(data: OptimizationDetails, rules: boolean, authorization: boolean,
  recommendations: MonitoringRecommendation[], eventFor: (item: MonitoringRecommendation) => OptimizationEvent | undefined) {
  if (data.operations?.manage === false) return [];
  const items = new Map<string, string>();
  if (rules || data.view.pendingRules) items.set('rules', '核对变更后的盯盘规则');
  if (authorization) items.set('authorization', '核对广告账户授权');
  for (const event of data.pending) if (event.status === 'UNKNOWN') items.set(event.id, '人工核查：' + event.title);
  for (const item of recommendations) {
    if (!item.requires_confirmation || item.type === 'DELIVERY_OBSERVING') continue;
    const event = eventFor(item);
    if (event?.status === 'RECOMMENDED') items.set(event.id, item.title);
  }
  return Array.from(items, ([id, label]) => ({ id, label }));
}

export function patrolSummary(event: OptimizationEvent) {
  const report = event.report;
  const checks = report?.patrol || [];
  const detail = planStatusDisplay(report?.plan_status, report?.platform_status);
  const status = detail.group === 'UNKNOWN' ? planStatusDisplay(report?.plan_status) : detail;
  const issue = checks.find(c => c.status === 'ISSUE');
  const spend = checks.find(c => c.code === 'SPEND');
  const data = checks.find(c => c.code === 'DATA');
  const title = [report?.basic_only ? '基础巡检' : '巡检', report?.plan_status && monitoringPlanLabel(status, report)].filter(Boolean).join(' · ');
  const tag = issue ? '发现异常' : report?.basic_only ? '仅基础检查' : status.group === 'PAUSED' ? '等待投放'
    : checks.some(c => c.status !== 'CHECKED') ? '部分受限' : checks.length ? '已检查' : '历史摘要';
  const description = [
    issue?.result, spendText(report) || (data?.status === 'PARTIAL' ? '已读取当日消耗，未留存金额' : data?.result),
    report?.actual_net_roi != null ? '成熟窗口净成交ROI ' + report.actual_net_roi : '',
    report?.basic_only ? '盯盘规则未运行' : status.group === 'PAUSED' ? '广告暂停期间不判断跑飞'
      : spend?.status === 'PARTIAL' ? spend.result : '',
  ].filter(Boolean).join('；') || checks[0]?.result || event.evidence || '未留存分项数据';
  const subtitle = [report?.check_count ? '检查 ' + report.check_count + ' 次' : '',
    data?.fetchedAt ? '报表读取 ' + checkTime(data.fetchedAt) : '',
    event.finishedAt ? '最近检查 ' + checkTime(event.finishedAt) : '',
    ].filter(Boolean).join(' · ');
  return { event, title, tag, description, subtitle };
}

const labelsByField: Record<keyof OptimizationRules, string> = {
  roiFloor: '目标净成交ROI', spendReminder: '当天消耗提醒', spendProtection: '消耗保护',
  protectionAction: '达到保护金额', runawayMinutes: '跑飞观察时间', runawaySpend: '跑飞消耗',
  runawayAction: '跑飞拦截处理方式',
  maxAddition: '单次追加上限', dailyAddition: '当日累计追加上限',
};
export function ruleDifferences(before?: OptimizationRules | null, after?: OptimizationRules | null) {
  if (!before || !after) return [];
  return (Object.keys(labelsByField) as (keyof OptimizationRules)[]).flatMap(key => {
    const describe = (rules: OptimizationRules) => {
      const value = rules[key];
      if (key === 'runawayAction' || key === 'protectionAction') return value === 'AUTO_PAUSE' ? '允许自动暂停本计划' : '暂停须确认';
      if (value == null) return '未记录';
      if (key === 'runawayMinutes') return value + '分钟';
      return key === 'roiFloor' ? Number(value).toFixed(2) : amount(String(value));
    };
    const a = describe(before), b = describe(after);
    return a === b ? [] : [labelsByField[key] + '：' + a + ' → ' + b];
  });
}
