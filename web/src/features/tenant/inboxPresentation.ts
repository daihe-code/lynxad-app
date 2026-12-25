import type { InboxMessage } from './inboxApi';
import { WATCHER_TYPES } from '@/features/agentops/agentopsApi';
import { generationNotice } from './inboxGeneration';

export type InboxFilterCategory = 'system' | 'warning' | 'approval' | 'optimization' | 'points' | 'material';
const isRemake = (type?: string) => type === 'VIDEO_REMAKE_COMPLETED' || type === 'VIDEO_REMAKE_FAILED';
const isAccountAuthorizationIssue = (type?: string) => type === 'TOKEN_EXPIRED' || type === 'OPTIMIZATION_ACCOUNT_HOLD';
type PointsAccess = 'owner' | null;
const pointNotices = new Set(['POINTS_INSUFFICIENT', 'POINTS_LOW_BALANCE', 'POINTS_CONSUMED', 'POINTS_RECHARGED', 'POINTS_BATCH_EXPIRING']);
export const isPointBatchId = (id: unknown): id is string =>
  typeof id === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(id);

export function filterCategory(item: InboxMessage): InboxFilterCategory {
  const type = item.bizType || '';
  if (pointNotices.has(type)) return 'points';
  if (isRemake(type) || type === 'CREATION_GENERATED' || type === 'CREATION_EDIT_GENERATED') return 'material';
  if (WATCHER_TYPES.includes(type as (typeof WATCHER_TYPES)[number]) || type === 'OPTIMIZATION_ERROR') return 'warning';
  if (type === 'AUDIT_PASS' || type === 'AUDIT_REJECT') return 'approval';
  if (type.startsWith('OPTIMIZATION_') || type.startsWith('CREATIVE_')) return 'optimization';
  return 'system';
}

export function filterInbox(items: InboxMessage[], tab: 'all' | 'unread', category: InboxFilterCategory | 'all') {
  return items.filter(item => (tab === 'all' || item.unread) && (category === 'all' || filterCategory(item) === category
    || (category === 'material' && (item.bizType === 'AUDIT_REJECT' || item.bizType?.startsWith('CREATIVE_')))));
}

export function inboxPresentation(item: InboxMessage, pointsAccess: PointsAccess = null) {
  const type = item.bizType || '';
  if (type === 'QIANCHUAN_TRIAL_EXPIRING') return { category: '授权', tone: 'warning', action: pointsAccess === 'owner' ? '购买套餐' : '',
    destination: pointsAccess === 'owner' ? 'subscriptionRenewal' as const : null };
  if (type === 'BILLING_PLAN_EXPIRING') return { category: '订阅', tone: 'warning', action: pointsAccess === 'owner' ? '去手动续订' : '',
    destination: pointsAccess === 'owner' ? 'subscriptionRenewal' as const : null };
  if (type === 'POINTS_BATCH_EXPIRING') return { category: '积分', tone: 'warning', action: pointsAccess === 'owner' ? '查看积分批次' : '',
    destination: pointsAccess === 'owner' ? 'pointBatch' as const : null };
  if (pointNotices.has(type)) {
    const insufficient = type === 'POINTS_INSUFFICIENT' || type === 'POINTS_LOW_BALANCE';
    const recharge = pointsAccess === 'owner' && (insufficient || type === 'POINTS_RECHARGED');
    return {
      category: '积分',
      tone: insufficient ? 'point-shortfall' : '',
      action: recharge ? (insufficient ? '去充值' : '查看充值记录') : pointsAccess === 'owner' ? '查看积分' : '',
      destination: recharge ? 'pointRecharge' as const : pointsAccess === 'owner' ? 'pointWorkspace' as const : null,
    };
  }
  if (isRemake(type)) return { category: '爆款复刻', tone: 'material',
    action: item.bizId ? (type === 'VIDEO_REMAKE_COMPLETED' ? '查看复刻效果' : '查看失败原因') : '',
    destination: 'remake' as const };
  if (type === 'AUDIT_REJECT') return { category: '广告审核', tone: 'warning', action: '查看审核原因', destination: 'plan' as const };
  const generation = generationNotice(item);
  if(generation)return {category:'素材',tone:'material',action:generation.action,destination:type === 'CREATION_EDIT_GENERATED' ? 'contentEdit' as const : 'draft' as const};
  if (type === 'OPTIMIZATION_SERVICE_HOLD') return { category: '盯盘优化', tone: 'warning', action: '查看订阅', destination: 'optimization' as const };
  if (type.startsWith('OPTIMIZATION_')) return { category: '盯盘优化', tone: 'warning', action: item.bizId ? '查看盯盘' : '查看投放计划', destination: 'optimization' as const };
  if (type.startsWith('CREATIVE_')) return { category: '素材', tone: 'material', action: '查看素材', destination: 'creative' as const };
  if (type === 'TOKEN_EXPIRED') return { category: '授权', tone: 'authorization', action: '重新授权', destination: 'authorization' as const };
  if (type === 'DAILY_REPORT' || type === 'INSIGHT_REPORT' || type === 'PLAN_DAILY_REPORT') return { category: '日报', tone: '', action: '查看日报', destination: 'report' as const };
  if (WATCHER_TYPES.includes(type as (typeof WATCHER_TYPES)[number])) return { category: '盯盘提醒', tone: 'warning', action: '查看计划', destination: 'plan' as const };
  if (['AUDIT_PASS', 'PLAN_PUBLISHED'].includes(type)) return { category: '投放计划', tone: '', action: '查看计划', destination: 'plan' as const };
  return { category: '系统消息', tone: '', action: '', destination: null };
}

export type ReminderKind = 'risk' | 'success' | 'decision' | 'attention' | 'notice' | 'digest';

export interface InboxReminder {
  kind: ReminderKind; label?: string; duration: number | null; title?: string; body?: string; shield?: boolean;
}

export function inboxReminder(item: InboxMessage, outcome = generationNotice(item)?.outcome): InboxReminder {
  const type = item.bizType;
  if (isAccountAuthorizationIssue(type)) return {
    kind: 'attention', label: '账户授权', duration: 3000,
    title: '店铺广告账户授权已失效', body: '部分盯盘检查受限，请重新授权。',
  };
  if (type === 'VIDEO_REMAKE_COMPLETED') return { kind: 'notice', label: '爆款复刻', duration: 5000 };
  if (type === 'VIDEO_REMAKE_FAILED') return { kind: 'attention', label: '爆款复刻', duration: 3000 };
  // The automation journal also uses execution receipts for spend protection and generation.
  const execution = type === 'OPTIMIZATION_EXECUTION';
  if (execution && item.title === '消耗保护：已暂停投放') {
    // Only use the verified threshold, never the plan name or the amount already spent.
    const threshold = /当天消耗 ¥[\d,.]+，保护金额 ¥(\d+(?:,\d{3})*(?:\.\d+)?)。(?:这次暂停的是广告投放，不是盯盘规则。)?$/
      .exec(item.body)?.[1].replace(/(\.\d*?[1-9])0+$|\.0+$/, '$1');
    return { kind: 'success', shield: true, label: '消耗保护', duration: 5000,
      title: '小灵已按规则暂停 1 个计划', body: '当天消耗已达到保护金额' + (threshold ? ' ¥' + threshold : '') + '。' };
  }
  if (execution && item.title === '跑飞拦截已暂停投放') {
    return { kind: 'success', shield: true, label: '跑飞拦截', duration: 5000 };
  }
  if (type === 'OPTIMIZATION_ADVICE' && item.title === '跑飞拦截待确认' && item.decision?.pending !== false) {
    return { kind: 'risk', label: '跑飞拦截', duration: null };
  }
  if (execution && ['消耗保护暂停未成功', '跑飞拦截暂停未成功'].includes(item.title)) {
    return { kind: 'risk', shield: true, label: '重要风险', duration: null,
      title: item.title, body: '计划可能仍在消耗，请立即核对。' };
  }
  if (type === 'ROI_DROP' || (type === 'OPTIMIZATION_ADVICE' && ['净成交 ROI 低于预期', '净成交 ROI 走弱'].includes(item.title))) {
    return { kind: 'attention', label: '投放风险', duration: 3000,
      title: type === 'ROI_DROP' ? 'ROI 环比下降' : item.title, body: '小灵发现 1 个计划需要关注。' };
  }
  if (filterCategory(item) === 'warning') {
    return { kind: 'risk', label: '投放风险', duration: null };
  }
  if (type === 'OPTIMIZATION_ADVICE' && !['自动调控建议已进入执行检查', '盯盘观察提醒'].includes(item.title)) {
    if (item.decision?.pending === false) return { kind: 'notice', label: '盯盘建议', duration: 3000 };
    return { kind: 'decision', label: '待确认', duration: 3000 };
  }
  if (outcome === 'FAILED' || outcome === 'PARTIAL' || type === 'CREATIVE_FAIL') {
    const count = item.result?.failed;
    const material = item.result?.materialType;
    const unit = material === 'VIDEO' ? '条视频' : material === 'IMAGE' ? '张商品卡图片'
      : material === 'CAROUSEL' ? '套图文' : material === 'TITLE' ? '条标题' : '条素材';
    const title = count && count > 0 ? `有 ${count} ${unit}生成失败` : undefined;
    return { kind: 'attention', label: '素材生成', duration: 3000, title,
      body: '请查看失败原因，再决定是否重试。' };
  }
  if (outcome === 'GENERATED' || outcome === 'NEW_VERSION' || type === 'CREATIVE_DONE'
      || type === 'CREATIVE_READY' || (execution && item.title === '自动生成素材已完成')) {
    return { kind: 'success', label: '素材生成', duration: 5000 };
  }
  if (type === 'AUDIT_REJECT') return { kind: 'attention', label: '广告审核', duration: 3000,
    title: '有 1 条广告未通过审核', body: '请查看平台反馈，调整相关素材。' };
  return { kind: 'notice', duration: 3000 };
}

const isGrowthAdvice = (item: InboxMessage) => (!item.decision || item.decision.kind === 'BUDGET')
  && (/放量|预算限制健康交付，可确认小额调整/.test(item.title)
    || item.body?.endsWith('：预算限制健康交付，可确认小额调整'));

export function inboxDecisionDetail(item: InboxMessage) {
  const growth = isGrowthAdvice(item);
  const pending = item.decision?.pending;
  const plan = item.decision?.planName;
  const body = plan && item.body?.startsWith(plan + '：') ? item.body.slice(plan.length + 1) : item.body;
  return {
    title: growth ? '小灵发现新的放量机会' : item.title,
    plan,
    label: pending === false ? '盯盘建议' : '待确认',
    body: growth && pending ? '建议复核近期成交与消耗后再决定是否追加预算。未确认前不会增加投入。' : body,
    note: pending === false ? '此建议已不再待确认' : pending === undefined ? '处理状态以盯盘记录为准'
      : growth ? '仍待确认 · 阅读消息不会追加预算' : '仍待确认 · 阅读消息不会执行操作',
    pending,
  };
}

// A view link alone does not make a receipt a pending task.
export function inboxTodo(item: InboxMessage, reminder = inboxReminder(item)): string | null {
  if (!item.unread && !item.decision?.pending) return null;
  if (reminder.kind === 'decision') {
    return isGrowthAdvice(item) ? '放量确认' : '优化建议确认';
  }
  if (item.bizType === 'AUDIT_REJECT') return '广告审核反馈';
  if (isAccountAuthorizationIssue(item.bizType)) return '账户重新授权';
  if (item.bizType === 'OPTIMIZATION_EXECUTION' && item.title.endsWith('结果待核对')) return '盯盘操作核对';
  if (generationNotice(item)?.outcome === 'NEW_VERSION') return '素材版本确认';
  if (reminder.kind === 'attention') {
    if (reminder.label === '投放风险') return 'ROI 异常核对';
    return reminder.label === '爆款复刻' ? '复刻失败反馈' : '素材生成反馈';
  }
  return null;
}

export function inboxDigest(count: number, todos: string[], login: boolean): InboxReminder {
  const categories = [...new Set(todos)];
  const examples = categories.slice(0, 2).join('和') + (categories.length > 2 ? '等' : '');
  return {
    kind: 'digest', duration: 3000,
    label: login ? '待办汇总' : '消息汇总',
    title: login ? `你有 ${count} 项待处理事项` : `你有 ${count} 条新消息`,
    body: login ? `包括${examples}。` : todos.length ? `其中 ${todos.length} 条需要你处理。` : '可在消息通知中查看。',
  };
}

export function billingReminderRoute(item: InboxMessage, access: PointsAccess) {
  if ((item.bizType === 'BILLING_PLAN_EXPIRING' || item.bizType === 'QIANCHUAN_TRIAL_EXPIRING') && access === 'owner') return { path: '/subscription' };
  if (item.bizType === 'POINTS_BATCH_EXPIRING' && access === 'owner') return { path: '/accounts',
    query: { tab: 'workspace', ...(isPointBatchId(item.bizId) ? { pointBatch: item.bizId } : {}) } };
  return null;
}

export function optimizationInboxRoute(item: InboxMessage) {
  if (!item.bizType?.startsWith('OPTIMIZATION_')) return null;
  if (item.bizType === 'OPTIMIZATION_SERVICE_HOLD') return { path: '/subscription' };
  const plan = item.bizId?.trim();
  if (!plan) return { path: '/campaigns' };
  // Inbox bizId identifies a plan, not an action. Reload its current permissions and facts.
  if (['OPTIMIZATION_ADVICE', 'OPTIMIZATION_ERROR', 'OPTIMIZATION_ACCOUNT_HOLD', 'OPTIMIZATION_TAKEOVER'].includes(item.bizType))
    return { path: '/campaigns', query: { plan, tab: 'optimization-current' } };
  if (item.bizType === 'OPTIMIZATION_RECOVERED' && item.title === '盯盘采集已恢复')
    return { path: '/campaigns', query: { plan, tab: 'optimization-current' } };
  if (['OPTIMIZATION_EXECUTION', 'OPTIMIZATION_RECOVERED'].includes(item.bizType)) {
    const age = (Date.now() - Date.parse(item.sentAt)) / 86400000;
    const historyDays = age >= 29 ? '180' : age >= 6 ? '30' : undefined;
    const tab = item.bizType === 'OPTIMIZATION_EXECUTION' ? 'optimization-events' : 'optimization-history';
    return { path: '/campaigns', query: { plan, tab, historyDays } };
  }
  return { path: '/campaigns', query: { plan, tab: 'optimization' } };
}

export function inboxTime(value: string) {
  const date = new Date(value);
  if (!Number.isFinite(date.getTime())) return '时间未知';
  const now = new Date(), yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1);
  const minutes = Math.floor((now.getTime() - date.getTime()) / 60000);
  if (minutes >= 0 && minutes < 60) return minutes === 0 ? '刚刚' : `${minutes} 分钟前`;
  const sameDay = (a: Date, b: Date) => a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
  const pad = (n: number) => String(n).padStart(2, '0');
  const day = sameDay(date, now) ? '今天' : sameDay(date, yesterday) ? '昨天' : `${date.getFullYear() === now.getFullYear() ? '' : `${date.getFullYear()}-`}${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
  return `${day} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function inboxBody(value: string) {
  return value.split(/([¥￥]\s*[\d,]+(?:\.\d+)?|\d+(?:\.\d+)?%|\d+\s*(?:笔|单))/g).filter(Boolean).map(text => ({ text, emphasis: /^[¥￥]|^\d+(?:\.\d+)?(?:%|\s*(?:笔|单))$/.test(text) }));
}
