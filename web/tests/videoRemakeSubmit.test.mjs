import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { parse } from 'vue/compiler-sfc';

const source = readFileSync(new URL('../src/pages/creatives/VideoRemakeDialog.vue', import.meta.url), 'utf8');
const { descriptor } = parse(source);

function findSubmit(node) {
  if (node.tag === 'el-button' && node.props.some(prop => prop.name === 'class' && prop.value?.content === 'remake-submit')) {
    return node;
  }
  for (const child of Array.isArray(node.children) ? node.children : []) {
    const button = findSubmit(child);
    if (button) return button;
  }
}

const button = findSubmit(descriptor.template.ast);
const expression = button.props.find(prop => prop.name === 'bind' && prop.arg?.content === 'disabled').exp.content;
const disabled = (setupStep, rights, portraitTerms = false) =>
  runInNewContext(expression, { setupStep, rights, portraitTerms, portraitTermsRequired: true });

test('参考视频授权未勾选时下一步置灰，勾选后恢复，取消勾选再次置灰', () => {
  assert.equal(disabled(0, false), true);
  assert.equal(disabled(0, true), false);
  assert.equal(disabled(0, false), true);
});

test('选择商品和人物授权步骤仍沿用原来的按钮规则', () => {
  assert.equal(disabled(1, true), false);
  assert.equal(disabled(2, true, false), true);
  assert.equal(disabled(2, true, true), false);
});
