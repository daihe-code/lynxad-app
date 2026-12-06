import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import * as Vue from 'vue';
import { compileTemplate, parse } from 'vue/compiler-sfc';
import { renderToString } from 'vue/server-renderer';

const sfc = readFileSync(new URL('../src/pages/creatives/VideoRemakeDialog.vue', import.meta.url), 'utf8');
const { descriptor } = parse(sfc);

function find(node, predicate) {
  if (predicate(node)) return node;
  for (const child of Array.isArray(node.children) ? node.children : []) {
    const match = find(child, predicate);
    if (match) return match;
  }
}

const result = find(descriptor.template.ast, node => node.props?.some(prop =>
  prop.name === 'class' && prop.value?.content === 'remake-result'));
const compiled = compileTemplate({ source: result.loc.source, filename: 'VideoRemakeDialog.vue', id: 'cover-preview',
  compilerOptions: { mode: 'function', hoistStatic: false } });
assert.deepEqual(compiled.errors, []);
const render = new Function('Vue', compiled.code)(Vue);
const DialogStub = { props: ['modelValue'], setup(props, { slots }) {
  return () => props.modelValue ? Vue.h('div', { role: 'dialog' }, slots.default?.()) : null;
} };
const ButtonStub = { setup(_props, { slots }) { return () => Vue.h('button', slots.default?.()); } };
const cover = 'https://media.example/cover.jpg';

const resultHtml = (coverUrl, coverPreviewOpen) => renderToString(Vue.createSSRApp({
  components: { 'el-dialog': DialogStub, 'el-button': ButtonStub, AssetIcon: ButtonStub },
  data: () => ({ task: { phase: 'SUCCEEDED', videoUrl: 'https://media.example/final.mp4', coverUrl },
    coverPreviewOpen, previewVersion: 0, previewFailed: false, busy: false, taskLoading: false,
    taskError: '', formatDate: () => '', save: () => {}, refreshTask: () => {} }),
  render,
}));

test('复刻播放器、封面缩略图和大图使用同一个任务封面', async () => {
  const before = await resultHtml(cover, false);
  assert.ok(before.includes(`poster="${cover}"`));
  assert.ok(before.match(/<img\b[^>]*>/)?.[0].includes(`src="${cover}"`), before);
  assert.match(before, /预览封面/);
  assert.doesNotMatch(before, /class="remake-cover-full"/);
  const trigger = find(result, node => node.props?.some(prop => prop.value?.content === 'remake-cover-trigger'));
  assert.equal(trigger.props.find(prop => prop.name === 'on' && prop.arg.content === 'click').exp.content,
    'coverPreviewOpen = true');
  const open = await resultHtml(cover, true);
  assert.ok(open.match(/<img\b[^>]*class="remake-cover-full"[^>]*>/)?.[0].includes(`src="${cover}"`), open);
});

test('旧任务没有封面链接时仍可预览成片，不显示无效封面按钮', async () => {
  const html = await resultHtml(undefined, false);
  assert.match(html, /src="https:\/\/media\.example\/final\.mp4"/);
  assert.doesNotMatch(html, /预览封面|poster=/);
});
