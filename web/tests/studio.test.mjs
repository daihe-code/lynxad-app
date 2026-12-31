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
const js = ts.transpile(logic + '\n({open, choose, draft, quote, submit, estimate, task, cover, save, run, findDraft, addToDraft, target, recheck, expired, validScript, total, mode, templateId, changeMode, selectProduct, rights, start})',
  { target: ts.ScriptTarget.ES2022 });

function mount(studio, creationAdd, storage = new Map()) {
  const sessionStorage = { setItem: (k,v) => storage.set(k,v), getItem: k => storage.get(k), removeItem: k => storage.delete(k) };
  return runInNewContext(js, { computed, ref, watch, studio, creationAdd, sessionStorage,
    clearTimeout, setTimeout: () => 1, emit() {}, user: { me: { tenantId: 'shop', userId: 'actor' } },
    crypto: { randomUUID: () => '0'.repeat(32) },
    accounts: { selectedAccount: { status: 'ACTIVE', accountId: 'a' }, selectedAwemeId: 'd' } });
}
const script = { title: '看这双通勤细跟鞋的上脚效果', shots: [
  { seconds: 7, visual: '全身穿搭', voice: '' }, { seconds: 8, visual: '跟拍鞋跟', voice: '' }] };
const ready = () => ({ id: 'studio', binding: 'account', phase: 'ready', seconds: 15, ideas: [script, script] });
const future = () => Math.floor(Date.now() / 1000) + 600;

test('Clipcat 模板绑定当前商品，切换模式或商品不复用旧选择，提交仅携带案例编号', async () => {
  const calls = [];
  const api = mount({
    async start(body) { calls.push(body); return { id: 'job' }; },
    async detail(id) { return { id, phase: 'planning' }; },
  });
  assert.equal(api.mode.value, 'clipcat');
  api.selectProduct({ qcProductId: 'p1' });
  api.rights.value = true;
  await api.start();
  api.templateId.value = 'cc:old';
  api.changeMode('original');
  api.changeMode('clipcat');
  assert.equal(api.templateId.value, '');
  api.templateId.value = 'cc:old';
  api.selectProduct({ qcProductId: 'p2' });
  assert.equal(api.templateId.value, '');
  assert.equal(api.rights.value, false);
  api.templateId.value = 'cc:new';
  await api.start();
  assert.equal(calls.length, 0);
  api.rights.value = true;
  await api.start();
  assert.deepEqual(JSON.parse(JSON.stringify(calls)), [{ binding: 'a', aweme: 'd', productId: 'p2',
    mode: 'clipcat', instruction: '', caseId: 'cc:new', rights: true, requestId: '0'.repeat(32) }]);
});

test('方案独立计时，按编辑后的分镜重新报价，越界或未填完整时不可报价', async () => {
  const quoted = [];
  const other = structuredClone(script);
  other.shots[0].seconds = 9;
  const api = mount({
    async detail() { return { ...ready(), seconds: null, ideas: [script, other] }; },
    async quote(id, index, selected) {
      quoted.push(selected.shots.reduce((sum, s) => sum + s.seconds, 0));
      return { points: 100, approval: String(index), expires: future() };
    },
  });
  await api.open('studio');
  assert.equal(api.total.value, 15);
  api.choose(1);
  assert.equal(api.total.value, 17);
  await api.quote();
  const shots = api.draft.value.shots;
  shots[1].seconds = 10;
  assert.equal(api.total.value, 19);
  assert.equal(api.estimate.value, undefined);
  await api.quote();
  shots[0].seconds = 30;
  shots[1].seconds = 15;
  await api.quote();
  for (const invalid of [15.01, 0, -1, NaN, Infinity, '']) {
    shots[1].seconds = invalid;
    assert.equal(api.validScript.value, false);
    await api.quote();
  }
  assert.deepEqual(quoted, [17, 19, 45]);
});

test('小数秒分镜如实提交，标题、画面和口播不套用字数限制', async () => {
  const api = mount({
    async detail() { return ready(); },
    async quote(id, index, selected) {
      assert.equal(selected.shots[1].seconds, 1.5);
      assert.equal(selected.title, '鞋');
      return { points: 100, approval: 'offer', expires: future(), seconds: 15 };
    },
  });
  await api.open('studio');
  const draft = api.draft.value;
  draft.title = '鞋';
  draft.shots = [2, 1.5, 2, 2, 2, 3, 2].map((seconds, i) => ({
    seconds, visual: i ? '鞋' : '全身穿搭'.repeat(100), voice: '细节展示'.repeat(30),
  }));
  assert.equal(api.total.value, 14.5);
  await api.quote();
  assert.equal(api.estimate.value.seconds, 15);
  draft.title = '通勤'.repeat(120);
  assert.equal(api.validScript.value, true);
  assert.equal(api.estimate.value, undefined);
  draft.shots[1].seconds = 0.25;
  assert.equal(api.total.value, 13.25);
  draft.shots[0].visual = ' ';
  assert.equal(api.validScript.value, false);
});

test('模板列表按商品查询，中英分镜可切换，分页和请求失败均清空选择', async () => {
  const picker = readFileSync(new URL('../src/pages/creatives/ClipcatPicker.vue', import.meta.url), 'utf8');
  const content = parse(picker).descriptor.scriptSetup.content;
  const code = ts.transpile(content.slice(content.indexOf('const catalog ='), content.indexOf('onMounted(()'))
    + '\n({ load, query, script, language, error, pages })', { target: ts.ScriptTarget.ES2022 });
  const choice = ref(''), calls = [];
  const api = runInNewContext(code, { computed, ref, choice, props: { binding: 'a', aweme: 'd', productId: 'p' },
    studio: { async templates(body) {
      calls.push(body);
      if (body.page === 2) throw new Error('不可用');
      return { total: 7, items: [{ id: 'cc:a', zh: { style: '穿搭' }, en: { style: 'OOTD' } }] };
    } } });
  api.query.value = '  女鞋 ';
  await api.load();
  assert.equal(calls[0].query, '女鞋');
  assert.equal(calls[0].productId, 'p');
  assert.equal(api.pages.value, 2);
  choice.value = 'cc:a';
  assert.equal(api.script.value.style, '穿搭');
  api.language.value = 'en';
  assert.equal(api.script.value.style, 'OOTD');
  await api.load(2);
  assert.equal(choice.value, '');
  assert.equal(api.script.value, undefined);
  assert.ok(api.error.value);
});

test('工作台预览、编辑与切换方案均不自动提交，确认只使用当前报价', async () => {
  let submitted = 0;
  const api = mount({
    async detail() { return ready(); },
    async quote(id, index) { return { points: 100, approval: String(index), expires: future() }; },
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

test('刷新恢复编辑，但只能复用未修改且有效的服务端报价', async () => {
  const storage = new Map();
  const data = { ...ready(), selection: { choice: 1, script }, estimate: { points: 10, approval: 'secret', expires: future() } };
  const studio = { async detail() { return data; } };
  const first = mount(studio, undefined, storage);
  await first.open('studio');
  assert.equal(first.estimate.value.approval, 'secret');
  first.draft.value.shots[0].visual = '走到落地镜前';
  assert.equal(first.estimate.value, undefined);
  assert.equal([...storage.values()].some(v => v.includes('secret')), false);
  const second = mount(studio, undefined, storage);
  await second.open('studio');
  assert.equal(second.draft.value.shots[0].visual, '走到落地镜前');
  assert.equal(second.estimate.value, undefined);
  second.draft.value.shots[0].seconds = 7.5;
  assert.equal(second.validScript.value, true);
  assert.equal(second.total.value, 15.5);
  data.estimate.expires = 1;
  const expired = mount(studio);
  await expired.open('studio');
  assert.equal(expired.expired.value, true);
  assert.equal(expired.estimate.value, undefined);
  await expired.submit();
});

test('预览草稿不写入，显式确认沿用版本、商品、标题和封面，重复操作只加入一次', async () => {
  const film = { id: 'studio', phase: 'succeeded', saved: true, productId: 'p' };
  const target = { planId: 'draft', revision: 7, productId: 'p', title: script.title,
    videoAssetId: 'film', coverAssetId: 'poster', alreadyAdded: false };
  const calls = [];
  const api = mount({ async detail() { return film; }, async draft() { return { target }; } },
    async (item, selection) => { calls.push([item.planId, item.revision, selection]); });
  await api.open('studio');
  await api.findDraft();
  assert.equal(calls.length, 0);
  await api.run(api.addToDraft);
  await api.run(api.addToDraft);
  assert.equal(api.target.value.alreadyAdded, true);
  assert.deepEqual(JSON.parse(JSON.stringify(calls)), [['draft', 7, {
    productId: 'p', type: 'VIDEO', addedVia: 'LIBRARY', videoAssetId: 'film', coverAssetId: 'poster', titles: [script.title],
  }]]);
});

test('无草稿、版本冲突均保留已保存视频，不自动覆盖草稿', async () => {
  let target = null, writes = 0;
  const api = mount({
    async detail() { return { id: 'studio', phase: 'succeeded', saved: true, productId: 'p' }; },
    async draft() { return { target }; },
  }, async () => { writes++; throw new Error('草稿已更新'); });
  await api.open('studio');
  await api.findDraft();
  assert.equal(api.target.value, null);
  await api.addToDraft();
  assert.equal(writes, 0);
  target = { productId: 'p', planId: 'draft', revision: 7 };
  await api.findDraft();
  await api.run(api.addToDraft);
  assert.equal(api.target.value, undefined);
  await api.addToDraft();
  assert.equal(writes, 1);
  assert.equal(api.task.value.saved, true);
});

test('仅可核对有原回执且未耗尽核对次数的任务', async () => {
  let checks = 0, allowed = false;
  const api = mount({
    async detail() { return { id: 'studio', phase: 'uncertain', canRecheck: allowed }; },
    async recheck(id) { assert.equal(id, 'studio'); checks++; allowed = false; },
  });
  await api.open('studio');
  await api.recheck();
  assert.equal(checks, 0);
  allowed = true;
  await api.open('studio');
  await api.recheck();
  await api.recheck();
  assert.equal(checks, 1);
});
