import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import { computed, nextTick, ref, watch } from 'vue';
import { parse } from 'vue/compiler-sfc';

const source = readFileSync(new URL('../src/pages/creatives/VideoRemakeDialog.vue', import.meta.url), 'utf8');
const { descriptor } = parse(source);
const asJs = code => ts.transpile(code, { target: ts.ScriptTarget.ES2022 });

test('重拍由后台处理，不暂停轮询或显示重拍选择，仅旧版预览允许手动开始', async () => {
  const setup = descriptor.scriptSetup.content;
  const logic = [
    setup.slice(setup.indexOf('const legacyPreviewQuote ='), setup.indexOf('const sourceIssue:')),
    setup.slice(setup.indexOf('async function startLegacyPreview'), setup.indexOf('async function resumeCheckpoint')),
    '({legacyPreviewQuote, startLegacyPreview})',
  ].join('\n');
  const task = ref({ id: 'same', phase: 'REVIEW', outputSpec: { remake_driven: true }, quote: { points: 1680 } });
  const calls = [];
  const api = runInNewContext(asJs(logic), {
    task, computed, busy: ref(false), taskRequest: 0, poll: null, clearTimeout, alive: true, taskError: ref(''),
    confirmTemplateRemake: async (...args) => { calls.push(args); }, openTask: async () => {},
  });
  assert.doesNotMatch(source, /暂不重拍|同意重拍|会先请你确认|等你确认后再生成|adaptEdit|经确认，已按原片/);
  assert.match(setup, /again = inProgress.has\(result.phase\) && !legacyPreviewQuote.value/);
  for (const phase of ['PLANNING', 'CONFIRMING', 'SENDING', 'GENERATING', 'SUCCEEDED']) {
    for (const change of ['full', 'partial', 'idea']) {
      task.value.phase = phase;
      task.value.plan = { scene_change: change };
      assert.equal(api.legacyPreviewQuote.value, undefined);
      await api.startLegacyPreview();
      assert.equal(calls.length, 0);
    }
  }
  task.value.phase = 'REVIEW';
  await Promise.all([api.startLegacyPreview(), api.startLegacyPreview()]);
  assert.deepEqual(calls, [['same', 1680, true]]);
  task.value.plan = {};
  await api.startLegacyPreview();
  assert.deepEqual(calls[1], ['same', 1680, false]);
});

test('主站切换店铺时重置选品，迟到的旧商品响应不能覆盖当前店铺', async () => {
  const setup = descriptor.scriptSetup.content;
  const code = setup.slice(setup.indexOf('async function loadProducts('), setup.indexOf('let previousSettings:'));
  const pending = [];
  let changeAccount, resets = 0;
  const state = Object.fromEntries(('bindingId awemeId products productsLoading productsError productPageError productPageInput '
    + 'productTotal productPage productTotalPages selectedProduct lastDraft keyword configuring portraitTerms setupStep furthestStep')
    .split(' ').map(key => [key, { value: undefined }]));
  runInNewContext(asJs(code), {
    ...state, alive: true, productRequest: 0, productQuery: '', cancelUpload() {}, resetSetup() { resets++; },
    watch: (_, callback) => { changeAccount = callback; },
    creationProducts: (binding, aweme) => new Promise(resolve => pending.push({ binding, aweme, resolve })),
  });
  state.bindingId.value = 'A';
  state.awemeId.value = 'A1';
  changeAccount(['A', 'A1'], []);
  state.selectedProduct.value = { qcProductId: 'previous' };
  state.bindingId.value = 'B';
  state.awemeId.value = 'B2';
  changeAccount(['B', 'B2'], ['A', 'A1']);
  assert.equal(resets, 1);
  assert.equal(state.selectedProduct.value, undefined);
  assert.deepEqual(pending.map(r => [r.binding, r.aweme]), [['A', 'A1'], ['B', 'B2']]);
  pending[1].resolve({ items: [{ qcProductId: 'new' }], total: 1 });
  pending[0].resolve({ items: [{ qcProductId: 'old' }], total: 1 });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(state.products.value[0].qcProductId, 'new');
});

test('重复任务：查看或关闭不新建，回执未明不能重发，明确再建绑定原 ID 和本次请求', async () => {
  const body = descriptor.scriptSetup.content.split('async function createWithReminder')[1].split('async function continueSetup')[0];
  for (const [stage, action, view, repeat] of [
    ['duplicate_active', 'cancel', true, false],
    ['duplicate_active', 'close', false, false],
    ['duplicate_active', 'confirm', false, true],
    ['duplicate_active', 'changed', false, false],
    ['duplicate_receipt_pending', 'confirm', true, false],
    ['duplicate_receipt_pending', 'cancel', false, false],
  ]) {
    const calls = [], opened = [], bindingId = { value: 'binding' };
    const input = { requestId: 'request', bindingId: 'binding' };
    const submit = runInNewContext(asJs('async function createWithReminder' + body + '; createWithReminder'), {
      alive: true, requestId: 'request', bindingId,
      createRemake: async (body, ack) => {
        calls.push([body, ack]);
        return ack ? { id: 'new' } : { id: 'original', stage };
      },
      openTask: async id => opened.push(id),
      ElMessageBox: { confirm: async (message, title, options) => {
        assert.equal(options.distinguishCancelAndClose, true);
        if (action === 'changed') bindingId.value = 'changed';
        if (action === 'close' || action === 'cancel') throw action;
      } },
    });
    const created = await submit(input);
    assert.equal(created?.id, repeat ? 'new' : undefined);
    assert.deepEqual(opened, view ? ['original'] : []);
    assert.deepEqual(calls, repeat ? [[input, undefined], [input, 'original']] : [[input, undefined]]);
  }
});

test('复核在原任务内完成，未交付显示具体原因且不再挂起', () => {
  assert.doesNotMatch(source, /待调整|待解决/);
  const setup = descriptor.scriptSetup.content;
  const task = { value: { phase: 'PLANNING', stage: 'reviewing_source' } };
  const state = runInNewContext(asJs([
    'const needsAdjustment = ' + setup.split('const needsAdjustment = ')[1].split('const phaseLabel')[0],
    'const sourceIssue: ' + setup.split('const sourceIssue: ')[1].split('async function loadCapability')[0],
    '({ needsAdjustment, taskProgress, sourceIssue, adjustmentMessage })',
  ].join('\n')), { computed: fn => ({ get value() { return fn(); } }), task, legacyPreviewQuote: { value: null } });
  assert.equal(state.taskProgress.value, '正在复核参考画面');
  task.value.stage = 'reviewing_gallery';
  assert.equal(state.taskProgress.value, '正在复核商品参考图');
  task.value.stage = 'reviewing_portrait';
  assert.equal(state.taskProgress.value, '正在复核指定人物图');
  assert.equal(state.needsAdjustment('FAILED', 'source_safety_uncertain'), true);
  const issue = { stage: 'source_safety', issueSecond: 0 };
  assert.match(state.adjustmentMessage(issue), /^原片约第 0 秒/);
  for (const subject of ['gallery', 'upload', 'portrait']) {
    const message = state.adjustmentMessage({ ...issue, sourceIssue: { subject, image: 2, reason: 'rights' } });
    assert.match(message, /重新选择/);
    assert.doesNotMatch(message, /原片|0 秒|第|授权冲突|rights/);
    const card = state.adjustmentMessage({ stage: 'source_card_model', sourceIssue: { subject, image: 1, reason: 'fixed_logo' } });
    assert.match(card, /调整出镜方式/);
    assert.doesNotMatch(card, /第|标识|fixed_logo|正脸/);
  }
  assert.doesNotMatch(state.adjustmentMessage({ ...issue, sourceIssue: { subject: 'gallery', reason: 'secret' } }), /secret/);
  task.value = { phase: 'FAILED', stage: 'source_logo' };
  assert.equal(state.taskProgress.value, '未生成可交付的成片');
  assert.equal(state.needsAdjustment('FAILED', 'source_face'), true);
  for (const [code, text] of Object.entries({
    source_watermark: '无水印原片', source_interference: '遮挡', source_motion: '只学拍法',
    source_visual_uncertain: '复核后仍无法确认',
    source_brand_position: '稳定跟踪', output_brand_unconfirmed: '成片未通过标识检查',
    output_safety_unconfirmed: '未能确认成片内容',
    output_caption_residual: '还有旧字幕，无法安全清除', output_caption_unconfirmed: '是否还带有旧字幕',
    pitch_legacy: '旁白没通过检查', pitch_timing: '说话时段', pitch_evidence: '核对所选商品',
    pitch_benefit: '为什么值得买', output_lip_timing: '口型和配音', output_cast_mismatch: '出镜人物不匹配',
    output_pitch_unconfirmed: '购买理由', output_dialogue_unconfirmed: '逐句一致',
  })) {
    assert.equal(state.needsAdjustment('FAILED', code), true);
    assert.ok(state.sourceIssue[code].includes(text));
    assert.equal(state.needsAdjustment('GENERATING', code), false);
  }
  assert.doesNotMatch(state.sourceIssue.pitch_evidence, /图片|换图/);
  assert.match(state.sourceIssue.output_lip_timing, /生成的视频/);
  assert.doesNotMatch(state.sourceIssue.output_lip_timing, /换用|原片|遮挡|重新选择/);
  assert.equal(state.needsAdjustment('FAILED', 'toString'), false);
  assert.equal(state.needsAdjustment('FAILED', 'submit_declined'), false);
  assert.equal(state.needsAdjustment('GENERATING', 'source_face'), false);
  assert.doesNotMatch(setup.split('async function adjustSource()')[1].split('async function history')[0],
    /createRemake|continueSetup|resumeCheckpoint/);
});

test('原片声音默认全选，手动取消后切换模式不重选，换片恢复默认，未授权不复用', async () => {
  const setup = descriptor.scriptSetup.content;
  const code = setup.slice(setup.indexOf('const defaultSound = '), setup.indexOf('const rangeError = '));
  const options = setup.split('remake: isHappyWan.value ? ')[1].split(' : undefined });')[0];
  const rights = ref(false), reference = ref(), referenceLinkUrl = ref(''), libraryVideo = ref();
  const { form, payload } = runInNewContext(asJs(code + '; ({ form: remake.value, payload: () => (' + options + ') })'), {
    ref, computed, watch, crypto, rights, reference, referenceLinkUrl, libraryVideo,
    referenceSource: ref('upload'), bindingId: ref('binding'), referenceLinkAssetId: ref(), requestId: '', setupIssue: ref(),
    preserve: false, adaptEdit: ref(false), capability: ref({ platformOverlaySupported: true }),
  });
  const check = (music, singing, voice) => {
    const result = payload();
    assert.deepEqual([result.reuseMusic, result.reuseSinging, result.reuseVoice], [music, singing, voice]);
  };
  check(false, false, false);
  rights.value = true;
  for (const source of [reference, referenceLinkUrl, libraryVideo]) {
    source.value = 'new';
    check(true, true, true);
    form.reuseMusic = false;
    await nextTick();
    check(false, false, true);
    form.reuseMusic = true;
    form.reuseVoice = false;
    check(true, false, false);
  }
  for (const legacy of ['silent', 'native', 'narration']) {
    form.audio = legacy;
    assert.equal(payload().audio, 'auto');
  }
  for (const [key, value] of [['mode', 'idea'], ['mode', 'montage']]) {
    form[key] = value;
    check(false, false, false);
    form[key] = 'auto';
    check(true, false, false);
  }
  rights.value = false;
  check(false, false, false);
});

test('复刻续查只展示生成进度，不展示旧任务中的网络诊断', () => {
  const progress = descriptor.scriptSetup.content.split('const taskProgress = ')[1].split('async function loadCapability')[0];
  const task = { value: { phase: 'GENERATING', stage: 'waiting_network', error: 'ReadError 第1次恢复' } };
  assert.equal(runInNewContext(asJs(progress), { computed: fn => fn(), task, legacyPreviewQuote: { value: null } }), '正在生成视频');
  for (const [stage, label] of Object.entries({
    recovering_2_of_3: '正在找回第 2 段，共 3 段', rendering_1_of_2: '正在生成第 1 段，共 2 段',
    receipt_pending: '原提交结果待确认，未重复提交', reviewing_output: '正在复核成片画面',
    saving_segment_frame: '正在准备片段衔接画面', restoring_media: '正在恢复已生成的视频',
  })) {
    task.value.stage = stage;
    assert.equal(runInNewContext(asJs(progress), { computed: fn => fn(), task, legacyPreviewQuote: { value: null } }), label);
  }
  assert.doesNotMatch(source, /shownTaskError|task(?:\.value)?\??\.error\b/);
});

test('轮询中断后仍用原任务 ID 刷新，不把接口报错显示给用户', async () => {
  const code = descriptor.scriptSetup.content.split('async function fetchTask')[1].split('async function openTask')[0];
  const taskError = { value: '' };
  const ids = [];
  let retry;
  const fetch = runInNewContext(asJs('async function fetchTask' + code + '; fetchTask'), {
    alive: true, taskRequest: 1, taskLoading: {}, taskError, poll: undefined,
    getRemake: async id => { ids.push(id); throw new Error('ReadError'); },
    setTimeout: fn => { retry = fn; },
  });
  await fetch('original', 1, true);
  assert.equal(taskError.value, '');
  retry();
  assert.deepEqual(ids, ['original', 'original']);
  await fetch('original', 1, false);
  assert.equal(taskError.value, '暂未获取任务进度，请稍后刷新。');
});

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
const checks = descriptor.scriptSetup.content.split('function stepIssue')[1].split('function validateStep')[0];
const eligibility = descriptor.scriptSetup.content.split('const canContinue = ')[1].split(';')[0];
const disabled = (step, fields = {}) => {
  const values = {
    setupStep: step, rights: true, usePhotoPortrait: true, portraitImage: null, portraitTerms: false,
    useCardModel: false, cardModelSupported: true, selectedCard: undefined,
    preserveSourcePeople: false, sourcePeopleSupported: true, productPeopleMode: 'auto', portraitTermsRequired: true, referenceSource: 'upload', reference: { file: { size: 10 } },
    libraryVideo: null, useMuse: true, referenceMetadata: {}, referenceLinkUrl: '', referenceError: '', linkFormatError: '',
    bindingId: 'binding', awemeId: 'aweme', selectedProduct: {}, photos: [{}], choosingProduct: false, rangeError: '',
    busy: false, linkBusy: false, productsPending: false, ...fields,
  };
  const state = Object.fromEntries(Object.entries(values).map(([key, value]) => [key, { value }]));
  return runInNewContext(asJs('function stepIssue' + checks + '\nconst canContinue = ' + eligibility + '; ' + expression),
    { ...state, computed: fn => fn() });
};

test('参考视频必须授权且检查完成，上传、素材库与链接分别检查来源', () => {
  for (const step of [0, 1, 2]) {
    assert.equal(disabled(step, { bindingId: '', portraitTerms: true }), true);
    assert.equal(disabled(step, { awemeId: '', portraitTerms: true }), true);
  }
  assert.equal(disabled(0, { rights: false }), true);
  assert.equal(disabled(0), false);
  assert.equal(disabled(0, { referenceMetadata: undefined }), true);
  assert.equal(disabled(0, { referenceSource: 'library' }), true);
  assert.equal(disabled(0, { referenceSource: 'library', libraryVideo: { sizeBytes: 100 } }), false);
  assert.equal(disabled(0, { referenceSource: 'link', referenceLinkUrl: 'bad', linkFormatError: 'invalid' }), true);
});

test('选品后再验证参考图和肖像授权，确认生成前验证成片选段', () => {
  assert.equal(disabled(1, { choosingProduct: true }), false);
  assert.equal(disabled(1, { choosingProduct: true, selectedProduct: null }), true);
  assert.equal(disabled(1, { portraitTerms: true, photos: [] }), true);
  assert.equal(disabled(1), true);
  assert.equal(disabled(1, { portraitTerms: true }), false);
  assert.equal(disabled(1, { portraitTerms: true, productPeopleMode: undefined }), true);
  assert.equal(disabled(1, { portraitTermsRequired: false, productPeopleMode: 'none' }), false);
  assert.equal(disabled(2, { rangeError: 'invalid' }), true);
  assert.equal(disabled(2, { busy: true }), true);
});

test('商品卡模特需要可用的服务、选定图片及授权', () => {
  const input = { useCardModel: true, productPeopleMode: 'card', selectedCard: {src: 'card'}, portraitTerms: true };
  assert.equal(disabled(1, input), false);
  for (const change of [{ selectedCard: undefined }, { portraitTerms: false }, { cardModelSupported: false }])
    assert.equal(disabled(1, { ...input, ...change }), true);
});

test('新版复刻提供五种选角方式，仅不出镜可免肖像授权，不免素材授权', () => {
  const options = [...source.matchAll(/v-model="portraitMode" type="radio" value="(\w+)"/g)];
  assert.deepEqual(options.map(m => m[1]), ['auto', 'card', 'source', 'replace', 'none']);
  const rules = descriptor.scriptSetup.content.split('const productPeopleMode = ')[1].split('const portraitTermsLabel')[0];
  for (const [mode, expected] of [['auto', 'auto'], ['card', 'card'], ['source', undefined], ['replace', undefined], ['none', 'none']]) {
    const ctx = { computed: fn => ({ value: fn() }), isHappyWan: { value: true },
      portraitMode: { value: mode }, productPeopleSupported: { value: true } };
    const [people, required] = runInNewContext('const productPeopleMode = ' + rules +
      '[productPeopleMode.value, portraitTermsRequired.value]', ctx);
    assert.equal(people, expected);
    assert.equal(required, mode !== 'none');
    if (mode === 'source') {
      const fields = { preserveSourcePeople: true, productPeopleMode: people, portraitTerms: true };
      assert.equal(disabled(1, fields), false);
      assert.equal(disabled(1, { ...fields, portraitTerms: false }), true);
      assert.equal(disabled(1, { ...fields, sourcePeopleSupported: false }), true);
    }
    assert.equal(disabled(0, { rights: false, portraitTermsRequired: required }), true);
  }
});

test('复刻新提交不启用抖音角标跟踪，旧表单和服务能力不能自动开启', () => {
  assert.doesNotMatch(descriptor.template.content, /processPlatformOverlay|处理抖音角标和独立片尾|角标遮挡主体时/);
  assert.doesNotMatch(source, /在「设置与确认」中确认处理授权/);
  const options = descriptor.scriptSetup.content.split('remake: isHappyWan.value ? ')[1].split(' : undefined });')[0];
  for (const [authorized, supported] of [
    [true, true], [false, true], [true, false], [true, undefined],
  ]) {
    const payload = runInNewContext('(' + options + ')', {
      preserve: false, adaptEdit: { value: false }, rights: { value: authorized }, sourceSound: ref({}),
      capability: { value: { platformOverlaySupported: supported } },
      remake: { value: { mode: 'auto', processPlatformOverlay: true } },
    });
    assert.equal(Object.hasOwn(JSON.parse(JSON.stringify(payload)), 'processPlatformOverlay'), false);
  }
});

test('复刻提交直接生成，选段和旧表单数据不会开启预算确认', () => {
  assert.doesNotMatch(descriptor.template.content, /remake\.preview|确认预算并生成|确认后再生成/);
  const options = descriptor.scriptSetup.content.split('remake: isHappyWan.value ? ')[1].split(' : undefined });')[0];
  const input = runInNewContext('(' + options + ')', {
    rights: { value: true }, capability: { value: { platformOverlaySupported: true } }, sourceSound: ref({}),
    preserve: false, adaptEdit: { value: false },
    remake: { value: { start: 12, end: 37, seconds: 25, mode: 'reference', preview: true } },
  });
  assert.equal(input.preview, false);
  assert.equal(input.mode, 'reference');
  assert.equal(input.end - input.start, input.seconds);
  for (const preserve of [true, false]) {
    const payload = runInNewContext('(' + options + ')', {
      rights: { value: true }, capability: { value: { platformOverlaySupported: true } }, sourceSound: ref({}),
      preserve, remake: { value: { mode: 'edit', audio: 'auto' } },
    });
    assert.equal(payload.processPlatformOverlay, undefined);
    assert.equal(payload.mode, 'edit');
    assert.equal(payload.preview, false);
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
