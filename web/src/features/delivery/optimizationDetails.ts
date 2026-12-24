import type { OptimizationDetails, OptimizationResumePreview } from './optimizationApi';
import type { InsightLog } from './planInsightsApi';
import { pauseTimestamp } from './planPausedResult.ts';
export function isOptimizationPlanEnded(group?: string) {
  return ['FINISHED', 'COMPLETED', 'TERMINATED', 'DELETED'].includes(group || '');
}

export function optimizationDetailState(data: OptimizationDetails, planStatus?: string, accountStatus?: string, runningTasks = 0) {
  if (isOptimizationPlanEnded(planStatus) || data.view.holdReason === 'PLAN_ENDED') return { label: '已结束', tone: 'muted', reason: '计划已结束，历史工作记录仍可查看。' };
  if (data.view.holdReason === 'TRANSFER_INACTIVE') return { label: '原方案', tone: 'muted', reason: '此方案的旧自动执行授权已冻结，可查看原规则和工作记录。' };
  if (data.view.holdReason === 'SERVICE_EXPIRED' || data.view.error === '盯盘服务已停止，当前不做新的巡检。') return { label: '服务已停止', tone: 'warning', reason: '广告仍可能消耗，恢复服务资格后须重新核对盯盘规则。' };
  if (accountStatus && accountStatus !== 'ACTIVE' || data.view.error === '广告账户授权已失效，请重新授权。') return { label: '授权失效', tone: 'warning', reason: '广告账户授权不可用，无法确认最新投放与消耗状态。' };
  if (!data.view.policy.enabled && data.view.policy.rules) return { label: '已暂停', tone: 'warning', reason: '盯盘优化已暂停，消耗保护当前不生效。' };
  if (data.view.holdReason === 'TRANSFER_REVIEW') return { label: '规则待核对', tone: 'warning', reason: '投放方式已变更，旧自动执行授权已冻结。' };
  if (!data.view.policy.enabled) return { label: '尚未开启', tone: 'muted', reason: '尚未开启经营规则。' };
  if (data.view.holdReason === 'AUTHORIZATION_REQUIRED') return { label: '待核对授权', tone: 'warning', reason: '请确认广告账户授权，再核对并恢复本计划的规则。' };
  if (data.view.holdReason === 'WRITE_REVIEW_REQUIRED') return { label: '自动执行已暂停', tone: 'warning', reason: '平台拒绝写入，可读数据继续检查并提醒。恢复写权限后，请重新核对自动保护。' };
  if (data.view.holdReason === 'REVISION_REQUIRED' && !data.view.pendingRules) return { label: '需重新核对', tone: 'warning', reason: '没有待生效修改，自动执行仍受限。请重新核对规则和授权。' };
  if (data.view.holdReason === 'REVISION_REQUIRED' || data.view.pendingRules) return { label: '规则待生效', tone: 'warning', reason: '已保存新规则，核对当天消耗后生效。' };
  if (planStatus === 'PAUSED') return runningTasks ? { label: '部分生效', tone: 'warning', reason: '主计划已暂停，独立调控任务仍需核对。' } : { label: '等待投放', tone: 'muted', reason: '规则已开启，广告恢复投放后继续经营判断。' };
  if (['AUDIT','REAUDIT','PENDING_AUDIT','WAIT_START'].includes(planStatus || '')) return { label: '等待投放', tone: 'muted', reason: '规则已开启，计划尚未开始投放。' };
  if (data.view.holdReason) return { label: '需核对规则', tone: 'warning', reason: data.view.holdReason };
  if (data.view.error) return { label: '等待数据', tone: 'muted', reason: data.view.error };
  if (!data.view.result && !data.view.lastSuccess) return { label: '等待数据', tone: 'muted', reason: '规则已开启，正在积累可用于判断的数据。' };
  if (data.view.stale) return { label: '等待数据', tone: 'muted', reason: '等待最新投放数据，历史结果不作为实时判断。' };
  const deliveryCheck = data.coverage?.find(check => check.code === 'DELIVERY' && check.status === 'ISSUE');
  if (deliveryCheck) return { label: '投放受阻', tone: 'warning', reason: deliveryCheck.result };
  const result = data.view.result;
  if (result?.state === 'NO_DELIVERY') return { label: '持续无曝光', tone: 'warning', reason: '' };
  if (result?.state === 'READY' && result.complete === false) return { label: '等待数据', tone: 'muted', reason: '没查到当日消耗，暂时无法按金额或跑飞规则暂停计划。' };
  if (result?.daily_spend != null && result.daily_net_revenue == null) return { label: '部分受限', tone: 'warning', reason: '千川报表只返回了消耗，未返回净成交金额。' };
  const waiting = data.coverage?.find(c => c.code === 'ROI' && c.status === 'WAITING');
  if (result?.state !== 'READY') return { label: '等待数据', tone: 'muted', reason: waiting?.result || '等千川返回连续整小时的消耗和净成交数据后，再判断 ROI。' };
  if (result.business_ready === false) return { label: '部分受限', tone: 'warning', reason: waiting?.result || data.coverage?.find(c => c.code === 'GROWTH' && c.status === 'WAITING')?.result || '暂不建议追加预算，请查看下方的增长机会检查结果。' };
  return { label: '盯盘中', tone: 'success', reason: result.strategy_approved === false ? '消耗保护继续运行，经营判断策略仍在校准。' : '' };
}
export function monitoringDuration(seconds: number | null) {
  if (seconds == null || !Number.isFinite(seconds)) return '—';
  if (seconds > 0 && seconds < 60) return '不足1分钟';
  const minutes = Math.floor(seconds / 60), hours = Math.floor(minutes / 60), days = Math.floor(hours / 24);
  return days ? `${days}天${hours % 24}小时` : hours ? `${hours}小时${minutes % 60}分` : `${minutes}分钟`;
}

export function isPausedPlanResume(preview?: OptimizationResumePreview) {
  return preview?.planStatus === 'PAUSED' && preview.outcome === 'PLAN_NOT_DELIVERING';
}

const pauseOperations = ['暂停投放', '暂停计划', '暂停广告计划', '手动暂停', '手动暂停投放'];
const resumeOperations = ['恢复投放', '恢复计划', '启用计划', '启用广告计划', '手动恢复投放'];

export function manualPlanPauseLog(records: InsightLog[], checkedAt: string) {
  const cutoff = pauseTimestamp(checkedAt);
  if (!Number.isFinite(cutoff)) return undefined;
  const changes = records.flatMap(record => {
    const operation = record.operation.trim();
    const paused = pauseOperations.includes(operation);
    return paused || resumeOperations.includes(operation) ? [{ record, paused, timestamp: pauseTimestamp(record.time) }] : [];
  });
  if (changes.some(change => !Number.isFinite(change.timestamp) || change.timestamp > cutoff)) return undefined;
  changes.sort((a, b) => b.timestamp - a.timestamp || Number(a.paused) - Number(b.paused));
  return changes[0]?.paused ? changes[0].record : undefined;
}
