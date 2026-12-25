import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import test from 'node:test';

// Load the real presentation and watcher definitions without starting HTTP/store infrastructure.
registerHooks({
  resolve(specifier, context, nextResolve) {
    if (specifier === './inboxGeneration') return { url: new URL('../src/features/tenant/inboxGeneration.ts', import.meta.url).href, shortCircuit: true };
    if (specifier === '@/features/agentops/agentopsApi') return { url: new URL('../src/features/agentops/agentopsApi.ts', import.meta.url).href, shortCircuit: true };
    if (specifier === '@/api/http') return { url: 'data:text/javascript,export function apiGet(){throw new Error("Unexpected HTTP call")}', shortCircuit: true };
    return nextResolve(specifier, context);
  },
});
const presentation = await import('../src/features/tenant/inboxPresentation.ts');
const message = (id, bizType, unread = true) => ({ id, bizType, unread, title: id, body: '', sentAt: '2026-10-19T10:00:00Z' });

test('登录待办按未读事项分类，成功回执、自动检查和普通消息不需要处理', () => {
  const todo = presentation.inboxTodo;
  const proposal = message('新的盯盘建议', 'OPTIMIZATION_ADVICE');
  assert.equal(todo({ ...proposal, body: '测试计划：预算限制健康交付，可确认小额调整' }), '放量确认');
  assert.equal(todo(proposal), '优化建议确认');
  assert.equal(todo({ ...proposal, title: '自动调控建议已进入执行检查' }), null);
  assert.equal(todo(message('审核未通过', 'AUDIT_REJECT', false)), null);
  assert.equal(todo(message('审核未通过', 'AUDIT_REJECT')), '广告审核反馈');
  assert.equal(todo(message('暂停投放结果待核对', 'OPTIMIZATION_EXECUTION')), '盯盘操作核对');
  assert.equal(todo(message('新版本已生成，待确认', 'CREATION_GENERATED')), '素材版本确认');
  for (const type of ['AUDIT_PASS', 'VIDEO_REMAKE_COMPLETED', 'CREATION_GENERATED', 'SYSTEM', 'DAILY_REPORT'])
    assert.equal(todo(message('完成', type)), null);
});

test('放量确认由关联建议决定，已读不是已执行，已结束的建议不再提醒', () => {
  const legacy = { ...message('新的盯盘建议', 'OPTIMIZATION_ADVICE', false),
    body: '运动装备 · 直播全域：预算限制健康交付，可确认小额调整' };
  const item = { ...legacy, decision: { planName: '运动装备 · 直播全域', kind: 'BUDGET', pending: true } };
  assert.equal(presentation.inboxTodo(item), '放量确认');
  const detail = presentation.inboxDecisionDetail(item);
  assert.equal(detail.plan, item.decision.planName);
  assert.equal(detail.title, '小灵发现新的放量机会');
  assert.equal(detail.note, '仍待确认 · 阅读消息不会追加预算');
  assert.equal(presentation.inboxTodo(legacy), null);
  assert.equal(presentation.inboxDecisionDetail(legacy).note, '处理状态以盯盘记录为准');
  const ended = { ...item, unread: true, decision: { ...item.decision, pending: false } };
  assert.equal(presentation.inboxTodo(ended), null);
  assert.notEqual(presentation.inboxReminder(ended).kind, 'decision');
  assert.equal(presentation.inboxDecisionDetail(ended).note, '此建议已不再待确认');
});

test('汇总按消息计数，待办示例按类别去重，零待办不显示处理提示', () => {
  const todos = ['广告审核反馈', '广告审核反馈', '放量确认'];
  assert.deepEqual(presentation.inboxDigest(3, todos, true), {
    kind: 'digest', label: '待办汇总', title: '你有 3 项待处理事项', body: '包括广告审核反馈和放量确认。', duration: 3000,
  });
  assert.equal(presentation.inboxDigest(5, todos, false).body, '其中 3 条需要你处理。');
  assert.equal(presentation.inboxDigest(2, [], false).body, '可在消息通知中查看。');
});

test('账户授权失效提示三秒并计入待办，保留各自的操作入口', () => {
  for (const type of ['TOKEN_EXPIRED', 'OPTIMIZATION_ACCOUNT_HOLD']) {
    const item = { ...message('授权已失效', type), bizId: 'source-1' };
    assert.deepEqual(presentation.inboxReminder(item), {
      kind: 'attention', label: '账户授权', duration: 3000,
      title: '店铺广告账户授权已失效', body: '部分盯盘检查受限，请重新授权。',
    });
    assert.equal(presentation.inboxTodo(item), '账户重新授权');
    assert.equal(presentation.inboxTodo({ ...item, unread: false }), null);
    const view = presentation.inboxPresentation(item);
    assert.equal(view.action, type === 'TOKEN_EXPIRED' ? '重新授权' : '查看盯盘');
    assert.equal(view.destination, type === 'TOKEN_EXPIRED' ? 'authorization' : 'optimization');
  }
  for (const type of ['OPTIMIZATION_SERVICE_HOLD', 'OPTIMIZATION_ERROR', 'OPTIMIZATION_TAKEOVER', 'AUDIT_REJECT', 'SYSTEM']) {
    const item = message('授权已失效', type);
    assert.notEqual(presentation.inboxReminder(item).label, '账户授权');
    assert.notEqual(presentation.inboxTodo(item), '账户重新授权');
  }
});

test('only delivery risk stays pinned; automatic checks and observation are not user decisions', () => {
  const policy = (type, title = '新的盯盘建议') => presentation.inboxReminder(message(title, type));
  for (const type of ['BUDGET_EXHAUST', 'QC_ABNORMAL_PAUSE', 'OPTIMIZATION_ERROR']) {
    assert.deepEqual(policy(type), { kind: 'risk', duration: null, label: '投放风险' });
  }
  assert.deepEqual(policy('OPTIMIZATION_ADVICE'), { kind: 'decision', label: '待确认', duration: 3000 });
  for (const title of ['自动调控建议已进入执行检查', '盯盘观察提醒'])
    assert.equal(policy('OPTIMIZATION_ADVICE', title).kind, 'notice');
  for (const type of ['OPTIMIZATION_EXECUTION', 'OPTIMIZATION_RECOVERED', 'POINTS_BATCH_EXPIRING', 'SYSTEM'])
    assert.deepEqual(policy(type), { kind: 'notice', duration: 3000 });
  assert.equal(policy('AUDIT_REJECT').kind, 'attention');
});

test('跑飞待确认和失败持续提醒，已核实暂停显示成功', () => {
  const pending = message('跑飞拦截待确认', 'OPTIMIZATION_ADVICE');
  assert.equal(presentation.inboxReminder(pending).duration, null);
  assert.equal(presentation.inboxReminder({ ...pending, decision: { pending: false } }).kind, 'notice');
  const failed = message('跑飞拦截暂停未成功', 'OPTIMIZATION_EXECUTION');
  assert.equal(presentation.inboxReminder(failed).duration, null);
  assert.equal(presentation.inboxReminder({ ...failed, title:'跑飞拦截已暂停投放' }).kind, 'success');
});
test('only a verified daily spend pause uses a success shield and the real threshold', () => {
  const receipt = message('消耗保护：已暂停投放', 'OPTIMIZATION_EXECUTION');
  const detail = '计划「测试计划」已暂停投放，平台已核实。当天消耗 ¥1299.50，保护金额 ¥1088.10。这次暂停的是广告投放，不是盯盘规则。';
  assert.deepEqual(presentation.inboxReminder({ ...receipt, body: detail }), {
    kind: 'success', shield: true, label: '消耗保护', duration: 5000,
    title: '小灵已按规则暂停 1 个计划', body: '当天消耗已达到保护金额 ¥1088.1。',
  });
  assert.equal(presentation.inboxReminder(receipt).body, '当天消耗已达到保护金额。');
  assert.deepEqual(presentation.inboxReminder({ ...receipt, title: '消耗保护暂停未成功' }), {
    kind: 'risk', shield: true, label: '重要风险', duration: null,
    title: '消耗保护暂停未成功', body: '计划可能仍在消耗，请立即核对。',
  });
  for (const title of ['暂停投放结果待核对', '已人工核对：暂停投放', '未执行：暂停投放', '已暂停投放'])
    assert.equal(presentation.inboxReminder({ ...receipt, title, body: detail }).kind, 'notice');
});

test('ROI advice shows a short warning without inferring a missed target from a decline', () => {
  for (const title of ['净成交 ROI 低于预期', '净成交 ROI 走弱', 'ROI 环比下降']) {
    const item = title === 'ROI 环比下降' ? message('ROI 环比下降超过 30%', 'ROI_DROP') : message(title, 'OPTIMIZATION_ADVICE');
    assert.deepEqual(presentation.inboxReminder(item), {
      kind: 'attention', duration: 3000, label: '投放风险', title, body: '小灵发现 1 个计划需要关注。',
    });
  }
});

test('five-second success reminders require delivered materials', () => {
  for (const bizType of ['CREATION_GENERATED', 'CREATION_EDIT_GENERATED']) {
    for (const [outcome, produced, success] of [
      ['GENERATED', 3, true], ['NEW_VERSION', 1, true], ['GENERATED', 0, false],
      ['PARTIAL', 1, false], ['FAILED', 0, false],
    ]) {
      const card = presentation.inboxReminder({ ...message('m', bizType), result: { produced, outcome } });
      assert.equal(card.kind, success ? 'success' : 'attention');
      assert.equal(card.duration, success ? 5000 : 3000);
    }
  }
  assert.equal(presentation.inboxReminder(message('m', 'CREATIVE_DONE')).duration, 5000);
  assert.equal(presentation.inboxReminder(message('m', 'CREATIVE_FAIL')).kind, 'attention');
});

test('material cards report only verified failures and keep remake and review actions distinct', () => {
  const failed = { ...message('a','CREATION_GENERATED'), result: { outcome: 'FAILED', produced: 0, materialType: 'VIDEO', failed: 1 } };
  assert.deepEqual(presentation.inboxReminder(failed), { kind: 'attention', label: '素材生成', duration: 3000,
    title: '有 1 条视频生成失败', body: '请查看失败原因，再决定是否重试。' });
  assert.equal(presentation.inboxReminder({...failed, result: { outcome: 'PARTIAL', produced: 2, failed: 3, materialType: 'IMAGE' }}).title,
    '有 3 张商品卡图片生成失败');
  assert.equal(presentation.inboxReminder({...failed, result: { outcome: 'FAILED', produced: 0 }}).title, undefined);
  const done = { ...message('b','VIDEO_REMAKE_COMPLETED'), bizId: 'task' };
  assert.deepEqual(presentation.inboxReminder(done), {kind:'notice',label:'爆款复刻',duration:5000});
  assert.equal(presentation.inboxPresentation(done).destination, 'remake');
  assert.equal(presentation.inboxPresentation(done).action, '查看复刻效果');
  const error = { ...done, bizType:'VIDEO_REMAKE_FAILED' };
  assert.equal(presentation.inboxReminder(error).kind, 'attention');
  assert.equal(presentation.inboxPresentation(error).action, '查看失败原因');
  const reject = message('c', 'AUDIT_REJECT');
  assert.equal(presentation.inboxReminder(reject).label, '广告审核');
  assert.equal(presentation.inboxPresentation(reject).action, '查看审核原因');
  assert.equal(presentation.inboxPresentation(reject).destination, 'plan');
  assert.deepEqual(presentation.filterInbox([done, failed, reject], 'unread', 'material'), [done, failed, reject]);
  assert.deepEqual(presentation.filterInbox([done, failed, reject], 'unread', 'approval'), [reject]);
});

test('PRD four categories classify watcher, approval, optimization and system events', () => {
  assert.equal(typeof presentation.filterCategory, 'function', 'four-category mapping must exist');
  const cases = [
    ['TOKEN_EXPIRED', 'system'], ['DAILY_REPORT', 'system'], ['INSIGHT_REPORT', 'system'], ['PLAN_DAILY_REPORT', 'system'], ['PLAN_PUBLISHED', 'system'], ['SYSTEM', 'system'], [undefined, 'system'], ['FUTURE_EVENT', 'system'],
    ['ROI_DROP', 'warning'], ['BUDGET_EXHAUST', 'warning'], ['QC_ABNORMAL_PAUSE', 'warning'], ['OPTIMIZATION_ERROR', 'warning'],
    ['AUDIT_PASS', 'approval'], ['AUDIT_REJECT', 'approval'],
    ['OPTIMIZATION_RULES', 'optimization'], ['OPTIMIZATION_ADVICE', 'optimization'], ['OPTIMIZATION_EXECUTION', 'optimization'], ['OPTIMIZATION_TAKEOVER', 'optimization'], ['OPTIMIZATION_RECOVERED', 'optimization'], ['CREATIVE_DONE', 'optimization'], ['CREATIVE_READY', 'optimization'], ['CREATIVE_FAIL', 'optimization'],
  ];
  for (const [type, expected] of cases) assert.equal(presentation.filterCategory(message('id', type)), expected, String(type));
});

test('monitoring notices open a read-only destination, never an old decision or a rule editor', () => {
  for (const type of ['OPTIMIZATION_ADVICE', 'OPTIMIZATION_ACCOUNT_HOLD', 'OPTIMIZATION_ERROR', 'OPTIMIZATION_TAKEOVER']) {
    assert.deepEqual(presentation.optimizationInboxRoute({ ...message('old', type), bizId: 'plan-1' }),
      { path: '/campaigns', query: { plan: 'plan-1', tab: 'optimization-current' } });
  }
  for (const [days, historyDays] of [[0, undefined], [8, '30'], [40, '180']]) {
    const sentAt = new Date(Date.now() - days * 86400000).toISOString();
    const old = { ...message('old', 'OPTIMIZATION_EXECUTION'), bizId: 'plan-1', sentAt };
    assert.deepEqual(presentation.optimizationInboxRoute(old),
      { path: '/campaigns', query: { plan: 'plan-1', tab: 'optimization-events', historyDays } });
  }
  const recovered = { ...message('old', 'OPTIMIZATION_RECOVERED'), bizId: 'plan-1' };
  assert.equal(presentation.optimizationInboxRoute({ ...recovered, title: '盯盘采集已恢复' }).query.tab, 'optimization-current');
  assert.equal(presentation.optimizationInboxRoute({ ...recovered, title: '自动调控授权已恢复' }).query.tab, 'optimization-history');
  assert.deepEqual(presentation.optimizationInboxRoute(message('expired', 'OPTIMIZATION_SERVICE_HOLD')), { path: '/subscription' });
  assert.deepEqual(presentation.optimizationInboxRoute({ ...message('old', 'OPTIMIZATION_EXECUTION'), bizId: '  ' }), { path: '/campaigns' });
});

test('monitoring lifecycle messages open the matching plan detail or the campaign list', () => {
  const item = { ...message('rules', 'OPTIMIZATION_RULES'), bizId: 'plan-1' };
  assert.equal(presentation.inboxPresentation(item).category, '盯盘优化');
  assert.deepEqual(presentation.optimizationInboxRoute(item), { path: '/campaigns', query: { plan: 'plan-1', tab: 'optimization' } });
  const noPlan = message('rules', 'OPTIMIZATION_RULES');
  assert.equal(presentation.inboxPresentation(noPlan).action, '查看投放计划');
  assert.deepEqual(presentation.optimizationInboxRoute(noPlan), { path: '/campaigns' });
  assert.equal(presentation.optimizationInboxRoute(message('other', 'AUDIT_PASS')), null);
});

test('category and unread filters compose without mutating inbox or unread total', () => {
  assert.equal(typeof presentation.filterInbox, 'function', 'composable inbox filtering must exist');
  const inbox = [message('s', 'TOKEN_EXPIRED'), message('w', 'ROI_DROP'), message('a', 'AUDIT_PASS', false), message('o', 'OPTIMIZATION_ADVICE')];
  assert.deepEqual(presentation.filterInbox(inbox, 'all', 'all').map(i => i.id), ['s', 'w', 'a', 'o']);
  for (const [category, expected] of [['system', ['s']], ['warning', ['w']], ['approval', ['a']], ['optimization', ['o']]]) {
    assert.deepEqual(presentation.filterInbox(inbox, 'all', category).map(i => i.id), expected);
  }
  assert.deepEqual(presentation.filterInbox(inbox, 'unread', 'all').map(i => i.id), ['s', 'w', 'o']);
  assert.deepEqual(presentation.filterInbox(inbox, 'unread', 'approval'), []);
  assert.deepEqual(presentation.filterInbox(inbox, 'unread', 'warning').map(i => i.id), ['w']);
  assert.deepEqual(presentation.filterInbox([], 'all', 'system'), []);
  assert.equal(inbox.filter(i => i.unread).length, 3);
  assert.equal(inbox.length, 4);
});

test('filter categories preserve business labels and destinations', () => {
  assert.deepEqual(presentation.inboxPresentation(message('s', 'TOKEN_EXPIRED')), { category: '授权', tone: 'authorization', action: '重新授权', destination: 'authorization' });
  assert.equal(presentation.inboxPresentation(message('a', 'AUDIT_PASS')).destination, 'plan');
  assert.equal(presentation.inboxPresentation(message('o', 'OPTIMIZATION_ADVICE')).destination, 'optimization');
  assert.equal(presentation.inboxPresentation(message('c', 'CREATIVE_READY')).category, '素材');
});

test('免费授权提醒去购买套餐，低余额提醒去充值，不误报千川凭证失效', () => {
  const auth=message('trial','QIANCHUAN_TRIAL_EXPIRING');
  const low=message('balance','POINTS_LOW_BALANCE');
  assert.equal(presentation.inboxPresentation(auth,'owner').action,'购买套餐');
  assert.deepEqual(presentation.billingReminderRoute(auth,'owner'),{path:'/subscription'});
  assert.equal(presentation.billingReminderRoute(auth,null),null);
  assert.equal(presentation.inboxReminder(auth).kind,'notice');
  assert.equal(presentation.filterCategory(low),'points');
  assert.equal(presentation.inboxPresentation(low,'owner').destination,'pointRecharge');
  assert.equal(presentation.inboxPresentation(low,null).destination,null);
});

test('套餐提醒只给所有者手动续订入口，积分提醒打开对应批次', () => {
  const renewal=message('plan','BILLING_PLAN_EXPIRING');
  const batch={...message('batch','POINTS_BATCH_EXPIRING'),bizId:'374fa7a2-5878-4a10-8b01-2826b0b25369'};
  assert.equal(presentation.inboxPresentation(renewal,'owner').action,'去手动续订');
  assert.deepEqual(presentation.billingReminderRoute(renewal,'owner'),{path:'/subscription'});
  assert.equal(presentation.billingReminderRoute(renewal,'finance'),null);
  assert.equal(presentation.filterCategory(batch),'points');
  assert.equal(presentation.inboxPresentation(batch,'finance').action,'');
  assert.deepEqual(presentation.billingReminderRoute(batch,'finance'),null);
  assert.equal(presentation.billingReminderRoute(batch,null),null);
  assert.deepEqual(presentation.billingReminderRoute({...batch,bizId:'<invalid>'},'owner'),{path:'/accounts',query:{tab:'workspace'}});
});
