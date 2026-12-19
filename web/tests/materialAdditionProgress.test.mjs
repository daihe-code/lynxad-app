import assert from 'node:assert/strict';
import test from 'node:test';
import { additionProgress, additionCharge } from '../src/features/delivery/materialAdditionProgress.ts';
import { batchGenerationRunning, activeGenerationAddition } from '../src/features/delivery/generationSelection.ts';

const job = { id: 'new', productId: 'p2', type: 'VIDEO', status: 'RUNNING' };
const material = { id: 'video', productId: 'p2', type: 'VIDEO', status: 'READY', generationRequestId: 'new' };
const state = (patch = {}, materials = []) => ({
  generationStatus: 'RUNNING', generationCounts: [{type:'VIDEO',completed:5,total:5}],
  products: [{qcProductId:'p1'}, {qcProductId:'p2'}],
  generationAdditions: [{...job, id: 'old', status: 'SUCCEEDED'}, {...job,...patch}],
  materials,
});

test('未获回执不显示进度，收起后轮询不自动重开，原任务仍可查', () => {
  assert.equal(additionProgress(state(), 'not-submitted'), undefined);
  assert.equal(additionProgress(state(), ''), undefined);
  assert.equal(batchGenerationRunning(state()), false);
  for (const [status,phase] of Object.entries({QUEUED:'queued', SUBMITTING:'queued', SENDING:'queued',
    RUNNING:'running', IMPORTING:'importing', UNKNOWN:'checking', UNCERTAIN:'checking'})) {
    const s = state({status}, [material]);
    assert.equal(batchGenerationRunning(s), false);
    const view = additionProgress(s, activeGenerationAddition(s).id);
    assert.equal(view.product.qcProductId,'p2');
    assert.equal(view.phase,phase);
  }
});

test('历史计数、其他商品、其他类型及尚未入库的素材不能当成新增完成', () => {
  const done = {status: 'SUCCEEDED', materialId:'video'};
  for (const wrong of [{productId:'p1'}, {type:'IMAGE'}, {id:'old'}, {status:'PROCESSING'}, {processing:{stage:'SYNC'}}]) {
    assert.equal(additionProgress(state(done,[{...material,...wrong}]),'new').phase,'importing');
  }
  const view = additionProgress(state(done,[material]),'new');
  assert.equal(view.phase,'done');
  assert.equal(view.result.id,'video');
  assert.equal(additionProgress(state({status:'SUCCEEDED'},[material]),'new').result.id,'video');
});

test('单条视频、商品卡、图文分别使用本次类型和对应计费口径，失败不透出技术信息', () => {
  for (const [type, name] of Object.entries({VIDEO:'视频',IMAGE:'商品卡图片',CAROUSEL:'图文'})) {
    const view = additionProgress(state({type}), 'new');
    assert.equal(view.label, name + '生成中');
    assert.match(additionCharge(type), type === 'VIDEO' ? /按实际成片时长/ : /按实际生成张数/);
    const failed = additionProgress(state({type, status:'FAILED', error:'ReadError'}), 'new');
    assert.equal(failed.label,'生成失败');
    assert.doesNotMatch(failed.detail,/ReadError/);
  }
  assert.equal(additionProgress(state({status:'CANCELLED'}),'new').label, '生成已取消');
  assert.equal(batchGenerationRunning(state({status:'SUCCEEDED'})),true);
});
