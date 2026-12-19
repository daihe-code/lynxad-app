import test from 'node:test';
import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';

let failure = false;
registerHooks({ resolve(specifier, context, next) {
  if (specifier === '@/api/http') return { url: 'data:text/javascript,export const apiGet=()=>{};export const apiPost=(...args)=>globalThis.monitoringPostFixture(...args);export const apiPut=(...args)=>globalThis.monitoringSaveFixture(...args);', shortCircuit: true };
  if (specifier === '@/features/tenant/inboxRefresh') return { url: new URL('../src/features/tenant/inboxRefresh.ts', import.meta.url).href, shortCircuit: true };
  return next(specifier, context);
} });
globalThis.window = new EventTarget();
const requests = [];
globalThis.monitoringPostFixture = async (path, body) => {
  requests.push({path,body});
  return { ticket: 'single-use' };
};
globalThis.monitoringSaveFixture = async (path,body) => {
  requests.push({path,body});
  if (failure) throw new Error('Save rejected');
  return { version: 2 };
};
const { saveOptimizationRules, pauseOptimizationRules } = await import('../src/features/delivery/optimizationApi.ts');
const { INBOX_CHANGED } = await import('../src/features/tenant/inboxRefresh.ts');

test('only a successful rules save requests an immediate inbox refresh', async () => {
  let refreshes = 0;
  window.addEventListener(INBOX_CHANGED, () => refreshes++);
  assert.deepEqual(await saveOptimizationRules('plan', {roiFloor:3.12}, true, 1), { version: 2 });
  assert.match(requests[0].path, /rules\/intent$/);
  assert.equal(requests[0].body.rules.roiFloor, '3.12');
  assert.deepEqual(requests[1].body, {...requests[0].body,ticket:'single-use'});
  assert.equal(refreshes, 1);
  failure = true;
  await assert.rejects(saveOptimizationRules('plan', {}, true, 1), /Save rejected/);
  assert.equal(refreshes, 1);
});
test('本地暂停绑定相同计划和版本，使用一次性凭证', async () => {
  requests.length = 0;
  await pauseOptimizationRules('plan', 3);
  assert.match(requests[0].path, /rules\/pause\/intent$/);
  assert.equal(requests[0].path,requests[1].path + '/intent');
  assert.deepEqual(requests[1].body, {expectedVersion:3,ticket:'single-use'});
});
