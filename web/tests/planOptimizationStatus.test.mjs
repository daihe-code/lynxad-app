import test from 'node:test';
import assert from 'node:assert/strict';
import { planOptimizationEntryTab, planOptimizationPresentation as present } from '../src/features/delivery/planOptimizationStatus.ts';
import { campaignTableColumns } from '../src/features/delivery/campaignTableColumns.ts';

const plan = { qcPlanId: '1880818347348088', status: 'DELIVERING' };
const state = { planId: 'p', enabled: true, mode: 'AUTO_LIMITED', stale: false, failed: false, state: 'READY' };
test('monitoring column remains available with either metric template and without control tools', () => {
  for (const template of ['PAYMENT', 'NET']) for (const tools of [true, false]) {
    const keys = campaignTableColumns(template, tools).map(c => c.key);
    assert.ok(keys.includes('optimization'));
    assert.equal(keys.includes('tools'), tools);
    assert.ok(keys.indexOf('optimization') < keys.indexOf('actions'));
  }
});
test('unconfigured, disabled and observing plans have distinct truthful entries', () => {
  assert.deepEqual(present(plan), { label: '待配置', tone: 'warning', action: '设置盯盘规则' });
  assert.equal(planOptimizationEntryTab(plan), 'optimization-setup');
  assert.equal(planOptimizationEntryTab({...plan,status:'FINISHED'}), 'optimization');
  assert.equal(present(plan, { ...state, enabled: false }).label, '已关闭');
  assert.equal(present(plan, { ...state, mode: 'OBSERVE' }).label, '观察中');
  assert.equal(present(plan, state).label, '优化中');
});
test('loading and failed requests never appear as unconfigured or healthy', () => {
  assert.equal(present(plan, undefined, true).label, '加载中');
  assert.equal(present(plan, undefined, false, true).action, '重试');
  assert.equal(present(plan, { ...state, stale: true }).label, '等待数据');
  assert.deepEqual(present(plan, { ...state, failed: true }), { label: '等待数据', tone: 'muted', action: '查看盯盘详情' });
  assert.equal(present(plan, { ...state, holdReason: 'manual' }).label, '需核对配置');
});
test('only already configured, enabled rules with a configuration hold open the rule-review drawer', () => {
  const held = { ...state, ruleBased: true, holdReason: '配置待核对' };
  assert.deepEqual(present(plan, held), { label: '需核对配置', tone: 'warning', action: '核对盯盘规则' });
  assert.equal(planOptimizationEntryTab(plan, held), 'optimization-review');
  assert.equal(planOptimizationEntryTab(plan, { ...held, ruleBased: false }), 'optimization');
  assert.equal(planOptimizationEntryTab(plan, { ...held, enabled: false }), 'optimization');
  assert.equal(planOptimizationEntryTab({ ...plan, status: 'FINISHED' }, held), 'optimization');
  for (const [holdReason, label] of [['AUTHORIZATION_REQUIRED', '待核对授权'], ['SERVICE_EXPIRED', '服务到期'],
    ['WRITE_REVIEW_REQUIRED', '自动执行已暂停'], ['REVISION_REQUIRED', '规则待生效'], ['PLAN_ENDED', '已结束']]) {
    const lifecycle = { ...held, holdReason };
    assert.equal(planOptimizationEntryTab(plan, lifecycle), 'optimization');
    assert.equal(present(plan, lifecycle).label, label);
  }
  assert.deepEqual(present(plan, { ...held, holdReason: undefined }), { label: '盯盘中', tone: 'success', action: '查看盯盘详情' });
});
test('a verified transfer requires rule review even when monitoring was manually paused', () => {
  const pending = { ...state, enabled: false, ruleBased: true, holdReason: 'TRANSFER_REVIEW' };
  assert.equal(planOptimizationEntryTab(plan, pending), 'optimization-review');
  assert.deepEqual(present(plan, pending), { label: '需核对规则', tone: 'warning', action: '核对盯盘规则' });
  assert.equal(planOptimizationEntryTab(plan, { ...pending, holdReason: 'TRANSFER_INACTIVE' }), 'optimization');
  assert.equal(present(plan, { ...pending, holdReason: 'TRANSFER_INACTIVE' }).label, '原方案');
  assert.equal(present(plan, { ...pending, holdReason: undefined }).label, '已暂停');
});
test('verified zero delivery is distinct from waiting for data', () => {
  const zeroDelivery = { ...state, state: 'NO_DELIVERY' };
  assert.equal(present(plan, zeroDelivery).label, '持续无曝光');
  assert.equal(present(plan, { ...zeroDelivery, stale: true }).label, '等待数据');
  assert.equal(present(plan, { ...zeroDelivery, failed: true }).label, '等待数据');
  assert.equal(present({ ...plan, status: 'PAUSED' }, zeroDelivery).label, '观察暂停');
});
test('plan lifecycle and platform restrictions override historical ready results', () => {
  assert.equal(present({ ...plan, status: 'PAUSED' }, state).label, '观察暂停');
  for (const qcStatus of ['AUDIT', 'REAUDIT', 'TIME_NO_REACH', 'PRE_ONLINE']) assert.equal(present({ ...plan, qcStatus }, state).label, '待投放生效');
  assert.equal(present({ ...plan, qcStatus: 'OFFLINE_AUDIT' }, state).label, '投放受限');
  assert.equal(present({ ...plan, qcStatus: 'TIME_DONE' }, state).label, '已结束');
  assert.equal(present({ status: 'DRAFT' }, state).action, '');
  assert.equal(present({ ...plan, status: 'DELETED' }, state).action, '');
});
test('transfer-paused plans keep the same monitoring entry as manually paused plans', () => {
  const paused = { ...plan, status: 'PAUSED', qcStatus: 'DISABLE' };
  const transferred = { status: 'PAUSED', qcStatus: 'TRANSFER_ARCHIVED' };
  for (const monitoring of [undefined, state, { ...state, failed: true }, { ...state, enabled: false, ruleBased: true }]) {
    assert.deepEqual(present(transferred, monitoring), present(paused, monitoring));
  }
  assert.equal(present(transferred, { ...state, failed: true }).label, '观察暂停');
});
