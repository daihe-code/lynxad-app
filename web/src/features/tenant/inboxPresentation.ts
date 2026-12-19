import type { InboxMessage } from './inboxApi';
import { WATCHER_TYPES } from '@/features/agentops/agentopsApi';
import { generationNotice } from './inboxGeneration';

export type InboxFilterCategory = 'system' | 'warning' | 'approval' | 'optimization' | 'points';
type PointsAccess = 'owner' | 'finance' | null;
const pointNotices = new Set(['POINTS_INSUFFICIENT', 'POINTS_CONSUMED', 'POINTS_RECHARGED', 'POINTS_BATCH_EXPIRING']);
export const isPointBatchId = (id: unknown): id is string =>
  typeof id === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(id);

export function filterCategory(item: InboxMessage): InboxFilterCategory {
  const type = item.bizType || '';
  if (pointNotices.has(type)) return 'points';
  if (WATCHER_TYPES.includes(type as (typeof WATCHER_TYPES)[number]) || type === 'OPTIMIZATION_ERROR') return 'warning';
  if (type === 'AUDIT_PASS' || type === 'AUDIT_REJECT') return 'approval';
  if (type.startsWith('OPTIMIZATION_') || type.startsWith('CREATIVE_')) return 'optimization';
  return 'system';
}

export function filterInbox(items: InboxMessage[], tab: 'all' | 'unread', category: InboxFilterCategory | 'all') {
  return items.filter(item => (tab === 'all' || item.unread) && (category === 'all' || filterCategory(item) === category));
}

export function inboxPresentation(item: InboxMessage, pointsAccess: PointsAccess = null) {
  const type = item.bizType || '';
  if (type === 'BILLING_PLAN_EXPIRING') return { category: '订阅', tone: 'warning', action: pointsAccess === 'owner' ? '去手动续订' : '',
    destination: pointsAccess === 'owner' ? 'subscriptionRenewal' as const : null };
  if (type === 'POINTS_BATCH_EXPIRING') return { category: '积分', tone: 'warning', action: pointsAccess ? '查看积分批次' : '',
    destination: pointsAccess ? 'pointBatch' as const : null };
  if (pointNotices.has(type)) {
    const insufficient = type === 'POINTS_INSUFFICIENT';
    const recharge = pointsAccess === 'owner' && (insufficient || type === 'POINTS_RECHARGED');
    return {
      category: '积分',
      tone: insufficient ? 'point-shortfall' : '',
      action: recharge ? (insufficient ? '去充值' : '查看充值记录') : pointsAccess ? '查看积分' : '',
      destination: recharge ? 'pointRecharge' as const : pointsAccess ? 'pointWorkspace' as const : null,
    };
  }
  const generation = generationNotice(item);
  if(generation)return {category:'素材',tone:'material',action:generation.action,destination:type === 'CREATION_EDIT_GENERATED' ? 'contentEdit' as const : 'draft' as const};
  if (type === 'OPTIMIZATION_SERVICE_HOLD') return { category: '盯盘优化', tone: 'warning', action: '查看订阅', destination: 'optimization' as const };
  if (type.startsWith('OPTIMIZATION_')) return { category: '盯盘优化', tone: 'warning', action: item.bizId ? '查看盯盘' : '查看投放计划', destination: 'optimization' as const };
  if (type.startsWith('CREATIVE_')) return { category: '素材', tone: 'material', action: '查看素材', destination: 'creative' as const };
  if (type === 'TOKEN_EXPIRED') return { category: '授权', tone: 'authorization', action: '重新授权', destination: 'authorization' as const };
  if (type === 'ACCOUNT_CLOSURE') return { category: '团队管理', tone: '', action: '查看绑定广告账户', destination: 'closureAccounts' as const };
  if (type === 'DAILY_REPORT' || type === 'INSIGHT_REPORT' || type === 'PLAN_DAILY_REPORT') return { category: '日报', tone: '', action: '查看日报', destination: 'report' as const };
  if (WATCHER_TYPES.includes(type as (typeof WATCHER_TYPES)[number])) return { category: '盯盘提醒', tone: 'warning', action: '查看计划', destination: 'plan' as const };
  if (['AUDIT_PASS', 'AUDIT_REJECT', 'PLAN_PUBLISHED'].includes(type)) return { category: '投放计划', tone: '', action: '查看计划', destination: 'plan' as const };
  return { category: '系统消息', tone: '', action: '', destination: null };
}

export function billingReminderRoute(item: InboxMessage, access: PointsAccess) {
  if (item.bizType === 'BILLING_PLAN_EXPIRING' && access === 'owner') return { path: '/subscription' };
  if (item.bizType === 'POINTS_BATCH_EXPIRING' && access) return { path: '/accounts',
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
  const sameDay = (a: Date, b: Date) => a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
  const pad = (n: number) => String(n).padStart(2, '0');
  const day = sameDay(date, now) ? '今天' : sameDay(date, yesterday) ? '昨天' : `${date.getFullYear() === now.getFullYear() ? '' : `${date.getFullYear()}-`}${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
  return `${day} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function inboxBody(value: string) {
  return value.split(/([¥￥]\s*[\d,]+(?:\.\d+)?|\d+(?:\.\d+)?%|\d+\s*(?:笔|单))/g).filter(Boolean).map(text => ({ text, emphasis: /^[¥￥]|^\d+(?:\.\d+)?(?:%|\s*(?:笔|单))$/.test(text) }));
}
