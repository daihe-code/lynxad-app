import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { parsePlanWorkspaceStep, readPlanEditStep, rememberPlanEditStep, resolvePlanWorkspaceStep } from '../src/features/delivery/planEditStep.ts';

const scope = { tenantId: 'workspace', userId: 'editor', planId: 'lip-balm' };
const edit = (options = {}) => resolvePlanWorkspaceStep({ mode: 'edit', published: true, archived: false, viewDefault: 1, ...options });
const disk = () => {
  const data = new Map();
  return { data, getItem: key => data.get(key) ?? null, setItem: (key, value) => data.set(key, value) };
};

test('已发布计划第一次点修改默认到投放结果，下次恢复上次步骤', () => {
  const storage = disk();
  assert.equal(edit({lastEdited: readPlanEditStep(scope, storage)}), 4);
  for (const step of [3, 1, 2, 4]) {
    rememberPlanEditStep(scope, step, storage);
    assert.equal(edit({lastEdited: readPlanEditStep(scope, storage)}), step);
  }
  assert.deepEqual([...storage.data.values()], ['4']);
});

test('同一用户的两个计划、同一计划的不同用户和工作区各自记录位置', () => {
  const storage = disk(), basketball = {...scope, planId: 'basketball'};
  const otherUser = {...scope, userId: 'another-editor'}, otherTenant = {...scope, tenantId: 'another-workspace'};
  rememberPlanEditStep(scope, 3, storage);
  rememberPlanEditStep(basketball, 1, storage);
  rememberPlanEditStep(otherUser, 2, storage);
  assert.equal(readPlanEditStep(scope, storage), 3);
  assert.equal(readPlanEditStep(basketball, storage), 1);
  assert.equal(readPlanEditStep(otherUser, storage), 2);
  assert.equal(edit({lastEdited: readPlanEditStep(otherTenant, storage)}), 4);
});

test('明确链接的步骤优先；详情、转投、归档及未发布草稿保留各自的默认流程', () => {
  assert.equal(edit({requested: '2', lastEdited: 3}), 2);
  assert.equal(edit({requested: '3', lastEdited: 4}), 3);
  assert.equal(edit({mode: 'view', viewDefault: 4, lastEdited: 1}), 4);
  assert.equal(edit({mode: 'transfer', viewDefault: 4, lastEdited: 1}), 2);
  assert.equal(edit({archived: true, lastEdited: 3}), 2);
  assert.equal(edit({published: false, viewDefault: 1, lastEdited: 3}), 1);
});

test('无效步骤、不完整的登录身份和浏览器拒绝存储时安全回退', () => {
  for (const invalid of [undefined, null, '', '0', '5', '01', '2.0', ['3'], ['2','3'], {}]) {
    assert.equal(parsePlanWorkspaceStep(invalid), undefined);
    assert.equal(edit({requested: invalid}), 4);
  }
  const storage = disk();
  rememberPlanEditStep({...scope, userId: ''}, 3, storage);
  assert.equal(storage.data.size, 0);
  rememberPlanEditStep(scope, 3, storage);
  storage.data.set([...storage.data.keys()][0], 'corrupt');
  assert.equal(edit({lastEdited: readPlanEditStep(scope, storage)}), 4);
  const denied = { getItem() { throw Error('blocked'); }, setItem() { throw Error('blocked'); } };
  assert.equal(readPlanEditStep(scope, denied), undefined);
  assert.doesNotThrow(() => rememberPlanEditStep(scope, 3, denied));
});

test('只记录已加载且与当前路由匹配的投放编辑页，不覆盖转投或详情访问', () => {
  const source = readFileSync(new URL('../src/pages/campaigns/PlanWorkspace.vue', import.meta.url), 'utf8');
  assert.match(source, /props\.mode !== 'edit'.*current\.planId !== route\.params\.id/);
  assert.match(source, /!loading\.value && !loadError\.value \? editStepScope\.value : undefined/);
  assert.match(source, /rememberPlanEditStep\(scope, currentStep\)/);
});
