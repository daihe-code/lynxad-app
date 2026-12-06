import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { workspaceUseAllowed } from '../src/features/billing/workspaceAccess.ts';

test('未购和到期不能操作，当前有效订阅及待降级在有效期内可以操作', () => {
  const from = '2026-12-01T00:00:00Z', until = '2027-01-01T00:00:00Z';
  const row = { subscriptionStatus: 'ACTIVE', periodStart: from, periodEnd: until };
  assert.equal(workspaceUseAllowed({ trialActive: true }, Date.parse(from)), false);
  assert.equal(workspaceUseAllowed(row, Date.parse(from) - 1), false);
  assert.equal(workspaceUseAllowed(row, Date.parse(from)), true);
  assert.equal(workspaceUseAllowed({ ...row, subscriptionStatus: 'PENDING_DOWNGRADE' }, Date.parse(until) - 1), true);
  assert.equal(workspaceUseAllowed(row, Date.parse(until)), false);
});

test('选品的下一步不等待组合推荐，也不展示已停用的商品智能分析', () => {
  const ui = readFileSync(new URL('../src/pages/campaigns/create/CreateProductsStep.vue', import.meta.url), 'utf8');
  assert.match(ui, /商品组合推荐/);
  assert.match(ui, /class="btn-next"[^\n]*@click="emit\('next'\)"/);
  assert.doesNotMatch(ui, /商品智能分析|ProductPreparationAnalysis|分析所选商品|10 积分/);
});
