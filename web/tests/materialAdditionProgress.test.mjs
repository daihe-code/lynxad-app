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

test('单图从点击立即显示提交中，收起不重开，真实回执覆盖本地提交状态', () => {
  const body = { productId: 'p2', type: 'IMAGE', requestId: 'pic', description: '' };
  const draft = state({ status: 'SUCCEEDED' }, [material]);
  draft.generationCounts.push({type:'IMAGE',completed:2,total:2});
  assert.equal(batchGenerationRunning(draft, true), false);
  assert.equal(batchGenerationRunning(draft, false), true);
  assert.equal(additionProgress(draft, 'pic', body).label, '正在提交生成任务');
  assert.equal(additionProgress(draft, '', body), undefined);
  assert.equal(additionProgress(draft, 'other', body), undefined);
  const image = { ...material, type: 'IMAGE', id: 'added', generationRequestId: 'pic' };
  for (const status of ['QUEUED', 'SENDING', 'RESERVED', 'ACCEPTED', 'PROCESSING', 'RUNNING', 'IMPORTING', 'UNCERTAIN', 'UNKNOWN']) {
    const active = state({ id: 'pic', type: 'IMAGE', status }, [material]);
    active.generationCounts.push({type:'IMAGE',completed:2,total:2});
    assert.equal(batchGenerationRunning(active), false);
    assert.equal(additionProgress(active, 'pic', body).job.status, status);
    assert.equal(additionProgress(active, '', body), undefined);
  }
  const receipt = { id:'pic', type:'IMAGE', status:'SUCCEEDED', materialId:'added' };
  assert.equal(additionProgress(state(receipt,[material]), 'pic', body).phase,'importing');
  assert.equal(additionProgress(state(receipt,[material,image]), 'pic', body).result.id,'added');
  const failed = additionProgress(state({...receipt,status:'FAILED',error:'生成服务暂时不可用'}), 'pic', body);
  assert.equal(failed.phase, 'failed');
  assert.equal(additionFailure(failed.job)[0], '图片生成服务暂时不可用');
});

test('新增整套图文按本次请求展示，配图同步期间不提前报成功，音频标识随实际结果变化', () => {
  const body = { productId:'p2', type:'CAROUSEL', requestId:'set', description:'' };
  const receipt = { ...job, type:body.type, id:body.requestId, materialId:'album' };
  const album = { ...material, type:body.type, id:'album', generationRequestId:'set',
    imageUrls:['1','2','3'], text:'从这一站出发。', previewUrl:'sound' };
  assert.equal(additionProgress(state(), 'set', body).phase, 'queued');
  assert.equal(additionProgress(state(receipt), 'set').detail, '正在制作配图、图文描述与音频，请稍候。');
  assert.equal(batchGenerationRunning(state(receipt)), false);
  const done = { ...receipt, status:'SUCCEEDED' };
  for (const patch of [{generationRequestId:'old'}, {processing:{stage:'SYNC'}}, {status:'PROCESSING'}]) {
    assert.equal(additionProgress(state(done,[{...album,...patch}]),'set').phase, 'importing');
  }
  const view = additionProgress(state(done,[album]), 'set');
  assert.equal(view.phase, 'done');
  assert.equal(view.result.text, album.text);
  assert.equal(additionMetadata(view.result), '图文 · 3张图片 · 含音频');
  assert.equal(additionMetadata({...album,previewUrl:undefined}), '图文 · 3张图片');
  const failed = additionProgress(state({...receipt,status:'FAILED',error:'生成服务暂时不可用'}), 'set');
  assert.equal(failed.phase,'failed');
  assert.equal(additionFailure(failed.job)[0],'图文生成服务暂时不可用');
});

test('没有本地提交或回执不显示进度，收起后轮询不自动重开，原任务仍可查', () => {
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
  for (const [type, name] of Object.entries({VIDEO:'视频',IMAGE:'图片',CAROUSEL:'图文'})) {
    const view = additionProgress(state({type}), 'new');
    assert.equal(view.label, name + '生成中');
    assert.match(additionCharge(type), type === 'VIDEO' ? /标准版 120 .*优速版 180/ : /50 积分\/张/);
    assert.equal(additionCharge(type).includes('独立旁白'), type !== 'IMAGE');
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
  assert.equal(additionMetadata({...material,type:'IMAGE',width:1024,height:1024}), '图片 · 1024 × 1024 · 1:1');
  assert.equal(additionMetadata({...material,type:'IMAGE'},{width:900,height:1200}), '图片 · 900 × 1200 · 3:4');
  assert.equal(additionMetadata({...material,type:'IMAGE'}), '图片');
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
