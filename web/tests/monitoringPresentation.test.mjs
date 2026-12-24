import test from 'node:test';
import assert from 'node:assert/strict';
import { ruleDifferences, checkRows, monitoringFocus, monitoringTodos, patrolSummary } from '../src/features/delivery/monitoringPresentation.ts';

const time = '2026-12-15T10:03:00Z';
const manual = { group: 'PAUSED', detail: 'DISABLE', label: '手动暂停' };
const state = { label: '等待投放', reason: '' };
function details() {
  return {
    view: { policy: { enabled: true }, result: { complete: true, daily_spend: '0', fetched_at: time } },
    pending: [],
    coverage: [
      { code: 'DELIVERY', status: 'PARTIAL', result: '计划已暂停。本项不单独检查店铺和抖音号。' },
      { code: 'OBJECTS', status: 'WAITING', result: '广告已暂停，盯盘本轮未查素材审核和调控任务。' },
      { code: 'DATA', status: 'PARTIAL', fetchedAt: time },
      { code: 'SPEND', status: 'WAITING', result: '广告已暂停，投放后重新收集 10 分钟的消耗和净成交数据，再判断是否跑飞。' },
      { code: 'ROI', status: 'WAITING' },
      { code: 'GROWTH', status: 'WAITING' },
    ],
  };
}

test('广告暂停时不把暂停采样当故障，保留真实检查范围和恢复时长', () => {
  const data = details();
  data.view.result.delivery_pause_source = 'MANUAL';
  const focus = monitoringFocus(data, manual, state, true);
  assert.equal(focus.manual, true);
  assert.equal(focus.frozenDuration, true);
  assert.equal(focus.warning, '');
  assert.match(focus.description, /不会自动恢复广告/);
  assert.deepEqual(focus.conditions.map(c => c.title), ['广告恢复投放']);
  assert.match(focus.conditions[0].description, /10 分钟/);
  assert.deepEqual(monitoringTodos(data, false, false, [], () => undefined), []);
  const rows = checkRows(data.coverage, data.view.result, true);
  assert.deepEqual(rows.map(c => c.label), ['已查计划', '等待投放', '已读报表', '等待投放', '等待投放', '等待投放']);
  assert.match(rows[0].result, /不单独检查店铺和抖音号/);
  assert.match(rows[2].result, /当日消耗 ¥0；报表未返回净成交金额；报表读取于 12\/15 18:03/);
  assert.doesNotMatch(rows[2].result, /更新至|数据截至/);
});

test('投放时顶部和列表使用同一条具体原因，净成交为零不算缺失', () => {
  const data = details();
  data.view.result.daily_net_revenue = '0';
  const reason = '连续记录还没满 5 分钟，暂不判断跑飞。当日消耗仍按设定金额检查。';
  data.coverage[3] = {code:'SPEND', status:'PARTIAL', result:reason};
  const focus = monitoringFocus(data, {group:'DELIVERING'}, {label:'等待数据'}, true);
  const rows = checkRows(data.coverage, data.view.result);
  assert.equal(focus.warning, reason);
  assert.equal(rows[3].result, reason);
  assert.equal(rows[3].label, '仅查金额');
  assert.match(rows[2].result, /净成交 ¥0/);
  assert.equal(monitoringFocus(data, manual, state, true).warning, '');
});

test('正在盯盘不等于经营数据已齐，也不放宽有效时长条件', () => {
  const data = details();
  const plan = { group: 'DELIVERING' };
  const collecting = { label: '等待数据', reason: '正在积累完整小时和成交回补数据' };
  Object.assign(data.view.result, { state: 'WAITING_DATA', effective_monitoring: false });
  const focus = monitoringFocus(data, plan, collecting, true);
  assert.equal(focus.monitoring, true);
  assert.equal(focus.frozenDuration, true);
  assert.equal(focus.description, collecting.reason);
  data.view.result.monitoring_active = true;
  assert.equal(monitoringFocus(data, plan, collecting, true).frozenDuration, false);
  assert.equal(monitoringFocus(data, manual, state, true).frozenDuration, true);
  assert.equal(monitoringFocus(data, plan, collecting, false).monitoring, false);
  assert.equal(monitoringFocus(data, manual, state, true).monitoring, false);
  for (const change of [{stale:true}, {error:'读取失败'}, {holdReason:'TRANSFER_REVIEW'}, {policy:{enabled:false}}, {pendingRules:{}}]) {
    const held = {...data,view:{...data.view,...change}};
    assert.equal(monitoringFocus(held, plan, collecting, true).monitoring, false);
  }
});

test('素材和调控按巡检证据展示，只有实际查询报错才显示检查受限', () => {
  const checks = ['CHECKED','PARTIAL','WAITING','ISSUE','STOPPED'].map(status => ({code:'OBJECTS', status, result:'巡检结果'}));
  const rows = checkRows(checks);
  assert.deepEqual(rows.map(row => row.label), ['已检查','部分可用','待核实','发现异常','已停止']);
  assert.ok(rows.every(row => row.result === '巡检结果'));
  const failed = checkRows(checks, {}, false, '调控任务查询失败');
  assert.equal(failed[0].label, '检查受限');
  assert.equal(failed[0].result, '调控任务查询失败');
  assert.deepEqual(failed.slice(3), rows.slice(3));
});

test('投放条件异常、暂停规则与授权中断不能显示正常经营中', () => {
  for (const view of [{ stale: true }, { policy: { enabled: false } }, { holdReason: 'AUTHORIZATION_REQUIRED' }, { pendingRules: {} }]) {
    const data = details();
    Object.assign(data.view, view);
    const focus = monitoringFocus(data, manual, state, true);
    assert.equal(focus.manual, false);
    assert.equal(focus.warning, '');
    assert.deepEqual(focus.conditions, []);
  }
  assert.equal(monitoringFocus(details(), {group:'PAUSED', detail:'OFFLINE_BUDGET'}, state, true).manual, false);
  const rows = checkRows([{code:'ROI',status:'STOPPED',result:'已暂停'}, {code:'OBJECTS',status:'ISSUE',result:'已驳回'}], {}, true);
  assert.deepEqual(rows.map(r => r.result), ['已暂停', '已驳回']);
});

test('同一建议只计一次，等待平台核实和观察不算待办，未知结果才需要人工核查', () => {
  const data = details();
  data.pending = [{id:'a',status:'VERIFY_PENDING'}, {id:'b',status:'UNKNOWN',title:'核实预算'}];
  const rec = { type:'GROWTH', requires_confirmation:true, title:'追加预算' };
  const list = monitoringTodos(data, true, true, [rec, rec, {...rec,type:'DELIVERY_OBSERVING'}, {...rec,requires_confirmation:false}],
    item => ({ id:item.type, status:'RECOMMENDED' }));
  assert.deepEqual(list.map(i => i.id), ['rules','authorization','b','GROWTH']);
});

test('巡检从历史快照展示首末累计消耗和次数，旧快照不补填金额或推算次数', () => {
  const report = { ...details().view.result, plan_status:'PAUSED', platform_status:'DISABLE',
    first_daily_spend:'0', daily_spend:'99.5', check_count:17, patrol:details().coverage };
  const event = { report, version:2, finishedAt:time };
  const item = patrolSummary(event);
  assert.match(item.title, /已暂停/);
  assert.doesNotMatch(item.title, /手动/);
  report.delivery_pause_source = 'PROTECTION';
  assert.match(patrolSummary(event).title, /消耗保护/);
  const data = details();
  data.view.result = report;
  assert.equal(monitoringFocus(data, manual, state, true).manual, false);
  assert.match(monitoringFocus(data, manual, state, true).headline, /消耗保护/);
  report.delivery_pause_source = 'MANUAL';
  assert.match(patrolSummary(event).title, /手动暂停/);
  assert.match(item.description, /¥0 → ¥99.5/);
  assert.match(item.subtitle, /检查 17 次/);
  const old = patrolSummary({ ...event, report:{patrol:report.patrol,plan_status:'PAUSED'} });
  assert.match(old.description, /未留存金额/);
  assert.doesNotMatch(old.description, /¥/);
  assert.doesNotMatch(old.title, /手动/);
  assert.doesNotMatch(old.subtitle, /次/);
  assert.equal(patrolSummary({ version: 1 }).tag, '历史摘要');
});

test('可靠短窗及成交数据都存在时不报数据缺失，真实阻断优先展示', () => {
  const data = details();
  data.view.result.daily_net_revenue = '0';
  data.coverage[3].status = 'CHECKED';
  const focus = monitoringFocus(data,manual,state,true);
  assert.equal(focus.warning,'');
  assert.deepEqual(focus.conditions.map(c=>c.title),['广告恢复投放']);
  const blocked = patrolSummary({report:{patrol:[{code:'DELIVERY',status:'ISSUE',result:'商品不可投'}]}});
  assert.equal(blocked.tag,'发现异常');
  assert.match(blocked.description,/商品不可投/);
});

test('只读成员不能把系统核实、授权受限或配置提醒计成本人待办', () => {
  const value = {...details(), operations: {manage:false},pending:[{status:'UNKNOWN',id:'op'}]};
  assert.deepEqual(monitoringTodos(value,true,true,[],()=>undefined),[]);
});
test('未生效修改只展示发生变化的字段，已启用的旧配置仍区分显示', () => {
  const before={spendProtection:120,protectionAction:'AUTO_PAUSE'};
  const after={...before,spendProtection:100,protectionAction:'CONFIRM'};
  assert.deepEqual(ruleDifferences(before,after),['消耗保护：¥120 → ¥100','达到保护金额：允许自动暂停本计划 → 暂停须确认']);
  assert.deepEqual(ruleDifferences(null,after),[]);
  assert.deepEqual(ruleDifferences(before,{...before,runawayAction:'CONFIRM'}),[]);
  assert.deepEqual(ruleDifferences(before,{...before,runawayAction:'AUTO_PAUSE'}),['跑飞拦截处理方式：暂停须确认 → 允许自动暂停本计划']);
  const value=details();
  value.view.policy.rules=before;
  value.view.pendingRules=after;
  assert.equal(monitoringFocus(value,manual,state,true).active,true);
  assert.equal(monitoringTodos(value,true,false,[],()=>undefined).length,1);
});
test('报表读取和业务数据时间分离，不因读取时间更新而声称数据成熟', () => {
  const check={...details().coverage[2],dataAsOf:'2026-12-15T09:00:00Z'};
  assert.match(checkRows([check],details().view.result)[0].result,/数据截至 12\/15 17:00；报表读取于 12\/15 18:03/);
});
