import assert from 'node:assert/strict';
import test from 'node:test';
import { additionProgress, additionCharge, additionBilling, additionMetadata, additionFailure, prepareAddition } from '../src/features/delivery/materialAdditionProgress.ts';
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
  for (const wrong of [{productId:'p1'}, {type:'IMAGE'}, {id:'old'}, {generationRequestId:'old'}, {status:'PROCESSING'}, {processing:{stage:'SYNC'}}]) {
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

test('成功弹框只展示真实结算，时长、画幅和张数取自本次素材', () => {
  assert.equal(additionMetadata({...material,width:720,height:1280,durationSec:18}), '视频 · 18秒 · 竖屏 9:16');
  assert.equal(additionMetadata({...material,width:1920,height:1080}), '视频 · 横屏 16:9');
  assert.equal(additionMetadata({...material,type:'CAROUSEL',imageUrls:['a','b']}), '图文 · 2张图片');
  assert.equal(additionMetadata({...material,type:'IMAGE',width:1024,height:1024}), '商品卡图片 · 1024 × 1024');
  assert.deepEqual(additionBilling({...job,chargedPoints:1170,billedSeconds:18,pointsPerSecond:'65.0000'}),
    {label:'本次扣除：1,170 积分',detail:'18秒 × 65积分/秒'});
  assert.equal(additionBilling({...job,chargedPoints:100,billedSeconds:18,pointsPerSecond:'65'}).detail,'');
  assert.match(additionBilling({...job,status:'FAILED'}).label,/待确认/);
  assert.match(additionBilling({...job,chargedPoints:0}).label,/未扣除/);
  assert.doesNotMatch(additionFailure({...job,error:'ReadError 403'}).join(''),/ReadError|403/);
});

test('重试复用未确认的请求号，只有上次已收到回执才换号，按计划和商品隔离', () => {
  const storage = new Map();
  const session = { getItem:k=>storage.get(k),setItem:(k,v)=>storage.set(k,v) };
  const draft={planId:'a',generationAdditions:[]}, body={productId:'p',type:'VIDEO',description:'通勤'};
  const first=prepareAddition(draft,body,session);
  assert.deepEqual(prepareAddition(draft,body,session),first);
  assert.notEqual(prepareAddition({...draft,planId:'b'},body,session).requestId,first.requestId);
  assert.notEqual(prepareAddition(draft,{...body,productId:'p2'},session).requestId,first.requestId);
  draft.generationAdditions.push({id:first.requestId,status:'FAILED'});
  assert.notEqual(prepareAddition(draft,body,session).requestId,first.requestId);
});
