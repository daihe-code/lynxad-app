import type { PointBatch, PointBatchSource, PointBatchSplit, PointTaskBatches } from './pointBatchApi';
import { pointTaskTime } from './pointTaskReportFormat.ts';

export const pointBatchSources: Record<PointBatchSource,string> = {
  SUBSCRIPTION: '套餐月度积分', CARRY:'迁移余额（非新增）', SWITCH_TAIL:'套餐变更余款换分', RECHARGE: '充值积分', LEGACY: '历史余额',
};
export const pointBatchGroups=(batches: PointBatch[]) => (Object.keys(pointBatchSources) as PointBatchSource[])
  .map(source=>({source,label:pointBatchSources[source],items:batches.filter(batch=>batch.source===source)}))
  .filter(group=>group.items.length||!['CARRY','SWITCH_TAIL'].includes(group.source));
export const pointBatchExpiry=(at?: string | null,expired=false) => !at ? '无到期日'
  : `${pointTaskTime(at) || '时间未记录'}${expired?'（已到期）':''}`;
export function pointSplitOrder(split: PointBatchSplit,state: PointTaskBatches['state']) {
  if(split.repayment)return '充值抵欠';
  if(state==='HELD')return '暂占';
  return split.charged==='0'&&split.expiredReturn!=='0'?'到期未退回':'原批结算';
}
