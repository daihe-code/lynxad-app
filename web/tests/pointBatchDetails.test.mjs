import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pointBatchExpiry, pointBatchGroups, pointSplitOrder } from '../src/features/billing/pointBatchFormat.ts';

test('批次按账本来源分组，历史无到期日和已到期批次清晰区分', () => {
  const groups=pointBatchGroups([{ id:'old',source:'LEGACY' },{ id:'monthly',source:'SUBSCRIPTION' },{ id:'paid',source:'RECHARGE' }]);
  assert.deepEqual(groups.map(g=>g.items[0].id),['monthly','paid','old']);
  assert.equal(pointBatchExpiry(null),'无到期日');
  assert.match(pointBatchExpiry('2026-04-30T16:00:00Z',true),/^2026-05-01.*00:00:00（已到期）$/);
});

test('套餐变更的迁移余额和余款换分区别于充值和新发套餐积分', () => {
  const groups=pointBatchGroups([{id:'tail',source:'SWITCH_TAIL'},{id:'held',source:'CARRY'}]);
  assert.equal(groups.find(g=>g.items[0]?.id==='tail').label,'套餐变更余款换分');
  assert.equal(groups.find(g=>g.items[0]?.id==='held').label,'迁移余额（非新增）');
});

test('当前暂占、原批结算和充值抵欠是不同记账用途', () => {
  const stored={charged:'10',expiredReturn:'0',repayment:false};
  assert.equal(pointSplitOrder(stored,'HELD'),'暂占');
  assert.equal(pointSplitOrder(stored,'REFUNDED'),'原批结算');
  assert.equal(pointSplitOrder({...stored,repayment:true},'SETTLED'),'充值抵欠');
  assert.equal(pointSplitOrder({charged:'0',expiredReturn:'4',repayment:false},'SETTLED'),'到期未退回');
});
