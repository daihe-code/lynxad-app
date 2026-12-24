import test from 'node:test';
import assert from 'node:assert/strict';
import { activeOptimizationRuleSection, defaultOptimizationRules, validateOptimizationRules, numericOptimizationRules, optimizationRuleScrollTarget } from '../src/features/delivery/optimizationRules.ts';

test('切换盯盘规则时按抽屉滚动区域定位，并限制在可滚动范围内', () => {
  assert.equal(optimizationRuleScrollTarget(280, 180, 230, 1000, 420), 322);
  assert.equal(optimizationRuleScrollTarget(950, 180, 230, 1000, 420), 580);
  assert.equal(optimizationRuleScrollTarget(150, 180, 0, 1000, 420), 0);
  assert.equal(optimizationRuleScrollTarget(250, 180, 0, 380, 420), 0);
});
import { isPausedPlanResume, manualPlanPauseLog, monitoringDuration, optimizationDetailState } from '../src/features/delivery/optimizationDetails.ts';

test('initial rule amounts follow this plan and never default to automatic pause', () => {
  const rules = defaultOptimizationRules(4.9, 300);
  assert.equal(rules.roiFloor, 4.9); assert.equal(rules.spendReminder, 300); assert.equal(rules.spendProtection, 360);
  assert.equal(rules.protectionAction, 'CONFIRM'); assert.deepEqual(validateOptimizationRules(rules), {});
});
test('rule validation catches amount relationships, incomplete values and fractional minutes', () => {
  const rules = defaultOptimizationRules();
  for (const [key, value] of [['roiFloor', ''], ['roiFloor', 101], ['spendProtection', 399], ['runawayMinutes', 1.1], ['runawaySpend', 'NaN'], ['maxAddition', 201], ['dailyAddition', '1.001'], ['protectionAction', 'AUTO_ALL']]) {
    const errors = validateOptimizationRules({ ...rules, [key]: value }); assert.ok(Object.keys(errors).length, key);
  }
  assert.equal(numericOptimizationRules({ ...rules, spendProtection: '480.50' }).spendProtection, 480.5);
});
test('跑飞拦截默认提醒，可独立于当天消耗保护授权', () => {
  const rules = defaultOptimizationRules();
  assert.equal(rules.runawayAction, 'CONFIRM');
  const legacy = { ...rules, protectionAction: 'AUTO_PAUSE', runawayAction: undefined };
  assert.equal(numericOptimizationRules(legacy).runawayAction, 'CONFIRM');
  assert.equal(validateOptimizationRules({ ...rules, runawayAction: 'AUTO_ALL' }).runawayAction, '请选择跑飞处理方式');
  const request = numericOptimizationRules({ ...rules, runawayAction: 'AUTO_PAUSE' });
  assert.equal(request.protectionAction, 'CONFIRM');
  assert.equal(request.runawayAction, 'AUTO_PAUSE');
});
test('runaway validation gives independent field messages and keeps the original limits', () => {
  const rules = defaultOptimizationRules();
  assert.deepEqual(validateOptimizationRules({ ...rules, runawayMinutes: '', runawaySpend: '' }), {
    runawayMinutes: '请输入观察时长', runawaySpend: '请输入消耗金额',
  });
  assert.deepEqual(validateOptimizationRules({ ...rules, runawayMinutes: 61, runawaySpend: '1.001' }), {
    runawayMinutes: '请输入 1–60 的整数', runawaySpend: '请输入有效金额，最多两位小数',
  });
  assert.equal(validateOptimizationRules({ ...rules, runawaySpend: '1000000000' }).runawaySpend, '金额须在 0.01–999,999,999.99 元之间');
  assert.deepEqual(validateOptimizationRules({ ...rules, runawayMinutes: 1, runawaySpend: '0.01' }), {});
  assert.deepEqual(validateOptimizationRules({ ...rules, runawayMinutes: 60, runawaySpend: '999999999.99' }), {});
});
test('the last rules tab activates at the scroll limit even if its heading cannot reach the activation line', () => {
  assert.equal(activeOptimizationRuleSection([-480, -210, 78], 498.7, 1020, 520), 2);
  assert.equal(activeOptimizationRuleSection([-460, -190, 98], 479, 1020, 520), 1);
  assert.equal(activeOptimizationRuleSection([16, 272, 565], 0, 1020, 520), 0);
  assert.equal(activeOptimizationRuleSection([-710, -315, 44], 735, 1520, 520), 2);
});
test('the last-tab fallback does not activate on a page that does not actually scroll', () => {
  assert.equal(activeOptimizationRuleSection([16, 260, 460], 0, 620, 620), 0);
  assert.equal(activeOptimizationRuleSection([16, 260, 460], 0, 621, 620), 0);
  assert.equal(activeOptimizationRuleSection([-480, -210, undefined], 500, 1020, 520), 1);
});
const fixture = () => ({ view: { policy: { enabled: true }, stale: false, result: { state: 'READY', daily_spend: '120', daily_net_revenue: '600' } }, pending: [], effectiveSeconds: 0, summary: { found: 0, completed: 0, protectedCount: 0 }, history: { records: [], total: 0 } });
test('in-flight verification is separate from user pause and actually completed processing', () => {
  const data = fixture(); data.pending = [{ status: 'VERIFY_PENDING' }]; data.view.policy.enabled = false; data.view.policy.rules = {};
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '已暂停');
  assert.equal(data.summary.completed, 0);
});
test('reliable spend stays available when business data is limited; stale or missing spend waits', () => {
  for (const [change, label, tone] of [
    [{ result: { state: 'WAITING_DATA', complete: true, daily_spend: '0', daily_net_revenue: null, strategy_approved: false, business_ready: false } }, '部分受限', 'warning'],
    [{ result: { ...fixture().view.result, complete: false } }, '等待数据', 'muted'],
    [{ result: { ...fixture().view.result, business_ready: false } }, '部分受限', 'warning'],
    [{ result: undefined }, '等待数据', 'muted'],
    [{ stale: true }, '等待数据', 'muted'],
    [{ error: '暂时无法获取最新投放数据，系统会自动重试。' }, '等待数据', 'muted'],
  ]) {
    const data = fixture();
    Object.assign(data.view, change);
    const state = optimizationDetailState(data, 'DELIVERING', 'ACTIVE');
    assert.equal(state.label, label);
    assert.equal(state.tone, tone);
    assert.equal(optimizationDetailState(data, 'DELIVERING', 'EXPIRED').label, '授权失效');
  }
});
test('discarding a pending revision is not a grant and no longer advertises a pending change', () => {
  const data = fixture();
  data.view.holdReason = 'REVISION_REQUIRED';
  data.view.pendingRules = {};
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '规则待生效');
  data.view.pendingRules = null;
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '需重新核对');
});

test('a rejected write keeps reminders visible and cannot override pause or loss of read access', () => {
  const data = fixture();
  data.view.holdReason = 'WRITE_REVIEW_REQUIRED';
  data.view.policy.rules = {};
  const detail = optimizationDetailState(data, 'DELIVERING', 'ACTIVE');
  assert.equal(detail.label, '自动执行已暂停');
  assert.match(detail.reason, /提醒.*重新核对/);
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'EXPIRED').label, '授权失效');
  data.view.policy.enabled = false;
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '已暂停');
});

test('a later service or authorization block does not erase transfer review or independent user pause', () => {
  const data = fixture();
  data.view.holdReason = 'TRANSFER_REVIEW';
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '规则待核对');
  data.view.policy.enabled = false;
  data.view.policy.rules = {};
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '已暂停');
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'EXPIRED').label, '授权失效');
  data.view.error = '盯盘服务已停止，当前不做新的巡检。';
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'EXPIRED').label, '服务已停止');
  assert.equal(optimizationDetailState(data, 'FINISHED', 'EXPIRED').label, '已结束');
  assert.equal(data.view.holdReason, 'TRANSFER_REVIEW');
});
test('ready results show active monitoring even while the strategy is being calibrated', () => {
  const data = fixture();
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '盯盘中');
  data.view.result.strategy_approved = false;
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '盯盘中');
  data.view.result.state = 'NO_DELIVERY';
  assert.equal(optimizationDetailState(data, 'DELIVERING', 'ACTIVE').label, '持续无曝光');
});
test('paused plans with running independent tasks are not presented as fully handled', () => {
  assert.equal(optimizationDetailState(fixture(), 'PAUSED', 'ACTIVE', 1).label, '部分生效');
  assert.equal(optimizationDetailState(fixture(), 'PAUSED', 'ACTIVE', 0).label, '等待投放');
});
test('only a paused plan uses the waiting-for-delivery confirmation', () => {
  assert.equal(isPausedPlanResume({ planStatus: 'PAUSED', qcStatus: 'DISABLE', outcome: 'PLAN_NOT_DELIVERING' }), true);
  assert.equal(isPausedPlanResume({ planStatus: 'PENDING_AUDIT', outcome: 'PLAN_NOT_DELIVERING' }), false);
  assert.equal(isPausedPlanResume({ planStatus: 'DELIVERING', outcome: 'LIMIT_PAUSE' }), false);
});
test('pause details use the latest explicit plan operation observed at the time of verification', () => {
  const pause = { operation: '暂停投放', time: '2026-11-08 14:00:00', actor: '店主' };
  const resume = { operation: '恢复投放', time: '2026-11-08 14:10:00', actor: '店主' };
  const task = { operation: '暂停素材追投', time: '2026-11-08 14:15:00', actor: '运营' };
  const checked = '2026-11-08T06:20:00Z';
  assert.equal(manualPlanPauseLog([task, pause], checked), pause);
  assert.equal(manualPlanPauseLog([task, pause, resume], checked), undefined);
  assert.equal(manualPlanPauseLog([pause, { ...resume, time: '2026-11-08 14:21:00' }], checked), undefined);
});
test('monitoring duration uses observed seconds and never invents historical time', () => {
  assert.equal(monitoringDuration(0), '0分钟'); assert.equal(monitoringDuration(undefined), '—');
  assert.equal(monitoringDuration(20), '不足1分钟'); assert.equal(monitoringDuration(90), '1分钟'); assert.equal(monitoringDuration(194400), '2天6小时');
});
