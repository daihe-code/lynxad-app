import test from 'node:test';
import assert from 'node:assert/strict';
import { materialSourceLabel, materialTimeLabel, isGeneratedMaterial, materialSelectionAccepted } from '../src/features/delivery/materialSelection.ts';

test('按每条素材的北京时间标注生成、入库和上传，缺失时间不猜测', () => {
  const m = { source: 'LYNX', generatedAt: '2026-12-25T16:05:09Z', assetCreatedAt: '2026-12-26T01:02:03+08:00' };
  assert.equal(materialTimeLabel(m), '生成时间：2026-12-26 00:05:09');
  assert.equal(materialTimeLabel({ ...m, generatedAt: null, addedVia: 'LIBRARY' }), '入库时间：2026-12-26 01:02:03');
  assert.equal(materialTimeLabel({ ...m, deliverySource: 'product_reference' }), '入库时间：2026-12-26 01:02:03');
  assert.equal(materialTimeLabel({ ...m, source: 'UPLOAD' }), '上传时间：2026-12-26 01:02:03');
  assert.equal(materialTimeLabel({ source: 'LYNX', generatedAt: 'invalid' }), '');
  assert.equal(materialTimeLabel({ source: 'UPLOAD' }), '');
});

test('素材库复用的生成视频沿用文件来源，无需伪造引擎任务绑定', () => {
  const m = { source: 'LYNX', engineMaterialId: undefined };
  assert.equal(isGeneratedMaterial(m), true);
  assert.equal(materialSourceLabel(m), '智能生成');
  assert.equal(materialSourceLabel({ source: 'UPLOAD' }), '人工上传');
  assert.equal(materialSourceLabel({ engineMaterialId: 'legacy' }), '智能生成');
  assert.equal(materialSourceLabel({ source: 'LYNX', deliverySource: 'product_reference' }), '商品原图版');
});

test('复用已有条目的成功响应无需新增行即可确认，等待中或错误响应不得确认成功', () => {
  assert.equal(materialSelectionAccepted(true, false, ''), true);
  assert.equal(materialSelectionAccepted(false, false, ''), false);
  assert.equal(materialSelectionAccepted(true, true, ''), false);
  assert.equal(materialSelectionAccepted(true, false, '提交失败'), false);
});

test('素材本身的生成方式与素材库添加渠道分别展示', () => {
  assert.equal(materialSourceLabel({ source: 'LYNX', addedVia: 'LIBRARY' }), '智能生成 · 来源素材库');
  assert.equal(materialSourceLabel({ source: 'UPLOAD', addedVia: 'LIBRARY' }), '人工上传 · 来源素材库');
  assert.equal(materialSourceLabel({ source: 'UPLOAD', addedVia: 'UPLOAD' }), '人工上传');
  assert.equal(materialSourceLabel({ source: 'LYNX' }), '智能生成');
});
