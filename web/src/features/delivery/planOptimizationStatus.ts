import type { PlanOptimizationStatus } from './optimizationApi';
import { isOptimizationPlanEnded } from './optimizationDetails.ts';
import { isOptimizationConfigHold } from './optimizationRules.ts';
import { planStatusDisplay } from './planStatus.ts';

type OptimizationPlan = { qcPlanId?: string | null; status: string; qcStatus?: string | null };

export function hasPlanOptimization(plan: OptimizationPlan) {
  const group = planStatusDisplay(plan.status, plan.qcStatus).group;
  return (Boolean(plan.qcPlanId) || plan.status === 'PAUSED' && plan.qcStatus === 'TRANSFER_ARCHIVED') && !['DRAFT', 'DELETED'].includes(group);
}

export function planOptimizationEntryTab(plan: OptimizationPlan, state?: PlanOptimizationStatus) {
  if(!hasPlanOptimization(plan) || isOptimizationPlanEnded(planStatusDisplay(plan.status, plan.qcStatus).group))return 'optimization';
  if(!state)return 'optimization-setup';
  return state.holdReason === 'TRANSFER_REVIEW' || state.enabled && state.ruleBased && isOptimizationConfigHold(state.holdReason)
    ? 'optimization-review' : 'optimization';
}

export function planOptimizationPresentation(plan: OptimizationPlan, state: PlanOptimizationStatus | undefined, loading = false, failed = false) {
  const status = planStatusDisplay(plan.status, plan.qcStatus);
  if (!hasPlanOptimization(plan)) return { label: '—', tone: 'muted', action: '' };
  if (loading) return { label: '加载中', tone: 'muted', action: '' };
  if (failed) return { label: '加载失败', tone: 'warning', action: '重试' };
  const action = state ? '查看盯盘详情' : '设置盯盘规则';
  if (isOptimizationPlanEnded(status.group) || state?.holdReason === 'PLAN_ENDED') return { label: '已结束', tone: 'muted', action: state ? action : '' };
  if (!state) return { label: '待配置', tone: 'warning', action };
  if (state.holdReason === 'TRANSFER_REVIEW') return { label: '需核对规则', tone: 'warning', action: '核对盯盘规则' };
  if (state.holdReason === 'TRANSFER_INACTIVE') return { label: '原方案', tone: 'muted', action };
  if (!state.enabled) return state.ruleBased ? { label: '已暂停', tone: 'warning', action } : { label: '已关闭', tone: 'muted', action };
  if (state.holdReason === 'AUTHORIZATION_REQUIRED') return { label: '待核对授权', tone: 'warning', action };
  if (state.holdReason === 'SERVICE_EXPIRED') return { label: '服务到期', tone: 'warning', action };
  if (state.holdReason === 'WRITE_REVIEW_REQUIRED') return { label: '自动执行已暂停', tone: 'warning', action };
  if (state.holdReason === 'REVISION_REQUIRED') return { label: '规则待生效', tone: 'warning', action };
  if (state.holdReason) return { label: '需核对配置', tone: 'warning', action: planOptimizationEntryTab(plan, state) === 'optimization-review' ? '核对盯盘规则' : action };
  if (status.detail === 'TIME_NO_REACH' || ['PENDING_AUDIT', 'AUDIT', 'REAUDIT'].includes(status.group) || plan.qcStatus === 'PRE_ONLINE') return { label: '待投放生效', tone: 'muted', action };
  if (status.group === 'PAUSED') return { label: '观察暂停', tone: 'muted', action };
  if (status.group !== 'DELIVERING') return { label: '投放受限', tone: 'warning', action };
  if (!state.failed && !state.stale && state.state === 'NO_DELIVERY') return { label: '持续无曝光', tone: 'warning', action };
  if (state.failed || state.stale || state.state !== 'READY') return { label: '等待数据', tone: 'muted', action };
  return { label: state.ruleBased ? '盯盘中' : state.mode === 'AUTO_LIMITED' ? '优化中' : '观察中', tone: 'success', action };
}
