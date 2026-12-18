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

test('新版复刻提供三种选角方式，仅不出镜可免肖像授权，不免素材授权', () => {
  const options = [...source.matchAll(/v-model="portraitMode" type="radio" value="(\w+)"/g)];
  assert.deepEqual(options.map(m => m[1]), ['auto', 'replace', 'none']);
  const rules = descriptor.scriptSetup.content.split('const productPeopleMode = ')[1].split('const portraitTermsLabel')[0];
  for (const [mode, expected] of [['auto', 'auto'], ['replace', undefined], ['none', 'none']]) {
    const ctx = { computed: fn => ({ value: fn() }), isHappyWan: { value: true },
      portraitMode: { value: mode }, productPeopleSupported: { value: true } };
    const [people, required] = runInNewContext('const productPeopleMode = ' + rules +
      '[productPeopleMode.value, portraitTermsRequired.value]', ctx);
    assert.equal(people, expected);
    assert.equal(required, mode !== 'none');
    assert.equal(runInNewContext(expression, {setupStep: 0, rights: false, portraitTermsRequired: required}), true);
  }
});

test('长参考片按选段长度校验，不限制起点为前 120 秒', () => {
  const rules = descriptor.scriptSetup.content.split('const rangeError = ')[1].split('const usePhotoPortrait')[0];
  const check = (start, end, seconds = '') => runInNewContext(rules, {
    computed: fn => fn(), isHappyWan: { value: true }, referenceMetadata: { value: { duration: 300 } },
    remake: { value: { start, end, seconds } },
  });
  assert.equal(check(180, 205), '');
  assert.equal(check(180, ''), '');
  assert.ok(check(0, ''));
  assert.ok(check(180, 182));
  assert.ok(check(285, 301));
  assert.ok(check(180, 205, 121));
});
