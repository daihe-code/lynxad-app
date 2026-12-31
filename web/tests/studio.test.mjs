import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import test from 'node:test';
import ts from 'typescript';
import { computed, ref, watch } from 'vue';
import { parse } from 'vue/compiler-sfc';

const component = readFileSync(new URL('../src/pages/creatives/StudioDialog.vue', import.meta.url), 'utf8');
const setup = parse(component).descriptor.scriptSetup.content;
const logic = setup.slice(setup.indexOf('const binding ='), setup.indexOf('watch([ready, binding'));
const js = ts.transpile(logic + '\n({open, choose, draft, quote, submit, estimate, task, cover, save, run})',
  { target: ts.ScriptTarget.ES2022 });

function mount(studio) {
  return runInNewContext(js, { computed, ref, watch, studio, clearTimeout, emit() {}, user: {}, accounts: {} });
}

test('工作台预览、编辑与切换方案均不自动提交，确认只使用当前报价', async () => {
  let submitted = 0;
  const api = mount({
    async detail() { return { id: 'studio', phase: 'ready', ideas: ['原创', '第二版'].map(title =>
      ({ title, shots: [{ seconds: 15, visual: '全身', voice: '' }] })) }; },
    async quote(id, index) { return { points: 100, approval: String(index) }; },
    async confirm(id, estimate) {
      assert.equal(id,'studio');
      assert.equal(estimate.approval,'1');
      submitted++;
    },
  });
  await api.open('studio');
  await api.quote();
  api.draft.value.shots[0].visual = '侧面走过';
  assert.equal(api.estimate.value, undefined);
  await api.quote();
  api.choose(1);
  assert.equal(api.estimate.value, undefined);
  await api.submit();
  assert.equal(submitted,0);
  await api.quote();
  await Promise.all([api.run(api.submit),api.run(api.submit)]);
  assert.equal(submitted,1);
});

test('保存只传任务和选中的封面编号，刷新后保留锁定选择', async () => {
  let stored;
  const api = mount({
    async detail() { return { id: 'movie', phase: 'succeeded', coverIndex: stored }; },
    async save(id, index) { assert.equal(id, 'movie'); stored = index; },
  });
  await api.open('movie');
  api.cover.value = 2;
  await api.save();
  assert.equal(stored, 2);
  assert.equal(api.task.value.saved, true);
  await api.open('movie');
  assert.equal(api.cover.value, 2);
});
