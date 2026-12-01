import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { materialGenerationProgress as progress } from '../src/features/delivery/materialGenerationProgress.ts';

const counts = (...pairs) => pairs.map(([completed,total]) => ({ completed, total }));

test('总进度以和文字相同的成品数量为准，不停在引擎的 1%', () => {
  const c = counts([0,1], [4,4], [0,1], [0,6]);
  assert.deepEqual(progress(c, 'RUNNING', 1), { completed: 4, total: 12, percent: 33 });
  assert.deepEqual(progress(counts([0,2], [6,6], [2,3], [0,10]), 'RUNNING', 1), { completed: 8, total: 21, percent: 38 });
  assert.equal(progress(counts([0,12]), 'RUNNING', 50).percent, 0);
  assert.equal(progress([{ completed: 4, total: 12, failed: 2 }], 'RUNNING', 1).percent, 33);
});

test('无法核对总数时不编造分母，仍使用服务端阶段进度', () => {
  assert.deepEqual(progress(counts([4,4], [0,null]), 'RUNNING', 16), { completed: 4, total: null, percent: 16 });
  assert.equal(progress([], 'QUEUED', 1).percent, 1);
  assert.equal(progress(counts([0,0]), 'SUBMITTING', Number.NaN).percent, 0);
});

test('转入同步不倒退，未真正结束不显示 100%', () => {
  assert.equal(progress(counts([11,12]), 'RUNNING', 1).percent, 92);
  assert.equal(progress(counts([11,12]), 'IMPORTING', 80).percent, 92);
  assert.equal(progress(counts([12,12]), 'IMPORTING', 100).percent, 99);
  assert.equal(progress(counts([12,12]), 'RUNNING', 100).percent, 99);
  assert.equal(progress(counts([4,12]), 'IMPORTING', 91).percent, 91);
  assert.equal(progress(counts([12,12]), 'SUCCEEDED', 99).percent, 100);
});

test('用户进度页统一显示生成中，不展示后台同步', () => {
  const page = readFileSync(new URL('../src/pages/campaigns/create/MaterialGenerationProgress.vue', import.meta.url), 'utf8');
  assert.match(page, /class="gauge__cap">生成中/);
  assert.doesNotMatch(page, /千川|同步中|正在登记/);
});
