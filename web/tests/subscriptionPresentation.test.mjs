import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import {
  annualSavings, benefitRows, catalogCardPrice, currentTier, formatCount, parseTerm, planAction, planPrice, seriesPlans,
} from '../src/features/billing/subscriptionPresentation.ts';

const sku = (code, series, rank, name, monthFen, monthlyPoints, accounts, members, spaces, monitoring = true) => ({
  code, series, rank, name, monthFen, yearFen: Math.trunc(monthFen * 12 * .95),
  monthlyPoints, accounts, members, spaces, monitoring, version: 'v1', termsVersion: 't1',
});
const p0 = sku('P0', 'PERSONAL', 1, '个人体验版', 19900, 11000, 1, 1, 1, false);
const p1 = sku('P1', 'PERSONAL', 2, '个人入门版', 89900, 35000, 1, 1, 1);
const p2 = sku('P2', 'PERSONAL', 3, '个人专业版', 249900, 200000, 2, 1, 1);
const p3 = sku('P3', 'PERSONAL', 4, '个人高阶版', 699900, 600000, 5, 1, 1);
const e1 = sku('E1', 'TEAM', 1, '团队标准版', 349900, 250000, 5, 3, 5);
const e2 = sku('E2', 'TEAM', 2, '团队高阶版', 649900, 450000, 10, 5, 10);
const e3 = sku('E3', 'TEAM', 3, '团队尊享版', 1199900, 850000, 25, 10, 25);
const catalog = [e2, p3, p1, e3, p2, e1, p0];

test('个人包月四档、团队包月三档以目录为准，切换系列不改价格或排序', () => {
  const personal = seriesPlans(catalog, 'PERSONAL');
  const team = seriesPlans(catalog, 'TEAM');
  assert.deepEqual(personal.map(row => row.code), ['P0', 'P1', 'P2', 'P3']);
  assert.deepEqual(team.map(row => row.code), ['E1', 'E2', 'E3']);
  assert.deepEqual(personal.map(row => planPrice(row, 'MONTH').headline), ['¥199.00', '¥899.00', '¥2,499.00', '¥6,999.00']);
  assert.deepEqual(team.map(row => planPrice(row, 'MONTH').headline), ['¥3,499.00', '¥6,499.00', '¥11,999.00']);
  assert.equal(planPrice(e2, 'MONTH').payment, '按月支付');
  assert.equal(catalog[0], e2);
});

test('个人与团队包年都区分折合月价与实付年费，折扣来自目录', () => {
  const options = [['PERSONAL', ['¥2,268.60', '¥10,248.60', '¥28,488.60', '¥79,788.60']],
    ['TEAM', ['¥39,888.60', '¥74,088.60', '¥136,788.60']]];
  for (const [series, totals] of options) {
    const rows = seriesPlans(catalog, series);
    assert.deepEqual(rows.map(row => planPrice(row, 'YEAR').payment), totals.map(total => '一次支付 ' + total + ' / 年'));
    assert.equal(annualSavings(rows), 5);
  }
  assert.deepEqual(planPrice(p1, 'YEAR'), { headline: '¥854.05', unit: '/月（折合）', payment: '一次支付 ¥10,248.60 / 年' });
  assert.equal(planPrice(e2, 'YEAR').headline, '¥6,174.05');
  assert.equal(annualSavings([e2, {...e3, yearFen: e3.monthFen * 12}]), undefined);
  assert.equal(annualSavings([]), undefined);
});

test('权益表不造示例额度，团队显示客户空间，不添加智能分析次数', () => {
  const personal = benefitRows('PERSONAL', seriesPlans(catalog, 'PERSONAL'));
  const team = benefitRows('TEAM', seriesPlans(catalog, 'TEAM'));
  assert.deepEqual(personal[0].values, ['11,000', '35,000', '200,000', '600,000']);
  assert.deepEqual(personal.at(-1).values, ['不包含', '包含', '包含', '包含']);
  assert.equal(personal.some(row => row.label === '客户空间'), false);
  assert.deepEqual(team.find(row => row.label === '成员名额（含所有者）').values, ['3 人', '5 人', '10 人']);
  assert.deepEqual(team.find(row => row.label === '客户空间').values, ['5 个', '10 个', '25 个']);
  assert.equal(team.some(row => /智能分析/.test(row.label)), false);
  assert.equal(formatCount(0), '0');
  assert.equal(formatCount(undefined), '—');
});

test('四种卡片状态使用目录实付、折合月价和真实比较价，不借用参考图的金额', () => {
  const discounted = {...p1,standardMonthFen:99900};
  assert.deepEqual(catalogCardPrice(discounted,'MONTH'),{
    headline:'¥899',comparison:'¥999.00',contract:'首月 ¥899.00',renewal:'次月按续订报价',payment:'按月支付 · 以上为每月实付',
  });
  assert.equal(catalogCardPrice(discounted,'YEAR').headline,'¥854.05');
  assert.equal(catalogCardPrice(discounted,'YEAR').contract,'首年 ¥10,248.60');
  assert.equal(catalogCardPrice(e2,'MONTH').headline,'¥6,499');
  assert.equal(catalogCardPrice(e2,'YEAR').headline,'¥6,174.05');
  assert.equal(catalogCardPrice(e2,'YEAR').comparison,'¥6,499.00');
  assert.equal(catalogCardPrice(e2,'YEAR').contract,'首年 ¥74,088.60');
});

test('当前档位独立于预览周期，并区分续订、包年切换、升档、降档和独立团队', () => {
  for (const [current, higher, lower] of [[p2, p3, p1], [e2, e3, e1]]) {
    const state = { workspaceSeries: current.series, current: { sku: current, term: 'MONTH' } };
    assert.equal(currentTier(state, current), true);
    assert.equal(currentTier(state, higher), false);
    assert.equal(planAction(state, current, 'MONTH', true), '预约续订');
    assert.equal(planAction(state, current, 'YEAR', true), '下期改为包年');
    assert.equal(planAction(state, higher, 'MONTH', true), '查看升级补差');
    assert.equal(planAction(state, higher, 'YEAR', true), '查看下期报价');
    assert.equal(planAction(state, lower, 'MONTH', true), '查看下期报价');
    assert.equal(planAction({ ...state, current: { sku: current, term: 'YEAR' } }, current, 'MONTH', true), '下期改为包月');
  }
  assert.equal(planAction({ workspaceSeries: 'PERSONAL' }, e2, 'YEAR', false), '开通独立团队');
  assert.equal(planAction({ workspaceSeries: 'PERSONAL', ownedTeamId: 'team' }, e2, 'YEAR', false), '进入已有团队');
});

test('套餐按钮按周期打开所选报价，待付原单独立处理且不放宽权限', () => {
  assert.equal(parseTerm('YEAR'), 'YEAR');
  assert.equal(parseTerm('MONTH'), 'MONTH');
  assert.equal(parseTerm(['MONTH', 'YEAR']), undefined);
  assert.equal(parseTerm('year'), undefined);
  const source = readFileSync(new URL('../src/pages/subscription/SubscriptionBilling.vue', import.meta.url), 'utf8');
  assert.match(source, /plan:p\.code,term:cycle/);
  assert.match(source, /onPlan\(agreement\.current\.sku,currentTerm\)/);
  assert.match(source, /q\.term!==checkoutTerm\.value/);
  const checkout = readFileSync(new URL('../src/pages/subscription/UnifiedCheckout.vue', import.meta.url), 'utf8');
  assert.match(source, /:preview-only="!!pendingOrder && !checkoutOrder"/);
  assert.match(source, /@view-pending="openPending\(false\)"/);
  assert.match(checkout, /canAgree=computed\(\(\)=>!previewOnly\.value/);
  assert.match(checkout, /if\(previewOnly\.value\|\|!agreed\.value/);
  assert.match(source, /<PaymentBills v-if="canManage"/);
  assert.match(source, /workspace\?\.wallet\?\.available/);
  assert.match(source, /agreement\.current\?\.nextGrantAt/);
});

test('积分与订单详情保留在订阅页，订单详情使用原单只读查询', () => {
  const source = readFileSync(new URL('../src/pages/subscription/SubscriptionBilling.vue', import.meta.url), 'utf8');
  const result = readFileSync(new URL('../src/pages/subscription/PaymentResult.vue', import.meta.url), 'utf8');
  assert.match(source, /<PointLedgerTable :fetch-page="workspacePointHistory"/);
  assert.match(source, /<WorkspaceRecharge v-if="canManage && rechargeOpen"/);
  assert.match(source, /@detail="viewPaymentResult"/);
  assert.match(source, /<PaymentResult :embedded-order-id="detailOrder"/);
  assert.match(result, /detail \? getBillOrder\(orderId, signal\) : checkOrderPayment\(orderId, signal\)/);
});
