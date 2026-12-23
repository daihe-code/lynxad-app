import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { activeGenerationAddition, batchGenerationRunning, hasGenerationDecision, materialRevisionProgress, shouldPromptGeneration, selectedGenerationProducts, generationPromptProductIds, productSelectionLocked } from '../src/features/delivery/generationSelection.ts';

const draft = () => ({ products: [{ qcProductId: '123' }, { qcProductId: '456' }], generationStatus: 'NONE', generationProductIds: [], materials: [] });

test('批次可预览时退出进度页，后台工作期间仍锁定商品', () => {
  const state={...draft(),generationStatus:'RUNNING',batchPreviewReady:true};
  assert.equal(batchGenerationRunning(state),false);
  assert.equal(productSelectionLocked(state),true);
  assert.equal(batchGenerationRunning({...state,batchPreviewReady:false}),true);
});

test('生成弹窗不选视频风格，三类媒体各限 5，旧任务超额数和标题数不带入新请求', () => {
  const step = readFileSync(new URL('../src/pages/campaigns/create/CreateMaterialsStep.vue', import.meta.url), 'utf8');
  assert.doesNotMatch(step, /视频风格|generationVideoStyle|generation-video-style/);
  const options = step.match(/const countOptions = \[([\s\S]*?)\] as const/)[1];
  const limits = [...options.matchAll(/key: '(\w+)', label: '[^']+', max: (\d+)/g)].map(([,key,max]) => ({key,max:Number(max)}));
  assert.deepEqual(limits, ['videos','productCards','carousels'].map(key => ({ key, max: 5 })));
  const saved = step.match(/function savedGenerationCounts\(\)\s*\{([\s\S]*?)\n\}/)[1];
  const counts = new Function('props','countOptions',saved)(
    {state:{generationRequestedCounts:{videos:2,productCards:10,carousels:6,titles:8}}}, limits);
  assert.deepEqual(counts,{videos:2,productCards:5,carousels:5});
});

test('图片先就绪时继续展示本次整批进度，等待视频图文完成后再进入确认页', () => {
  const initial={...draft(),generationStatus:'RUNNING',generationCounts:[{},{},{}]};
  assert.equal(batchGenerationRunning(initial),true);
  assert.equal(batchGenerationRunning({...initial,materials:[{type:'IMAGE',status:'READY'}]}),true);
  assert.equal(batchGenerationRunning({...initial,generationStatus:'IMPORTING',materials:[{status:'PROCESSING'}]}),true);
  for(const generationStatus of ['SUCCEEDED','FAILED','CANCELLED'])assert.equal(batchGenerationRunning({...initial,generationStatus}),false);
});

test('五条视频完成两条时保持进度页，整批结束后才展示结果', () => {
  const state = {...draft(), generationStatus:'RUNNING', generationCounts:[
    {type:'VIDEO',completed:2,total:5},{type:'IMAGE',completed:0,total:0},{type:'CAROUSEL',completed:0,total:0},
  ]};
  assert.equal(batchGenerationRunning(state),true);
  assert.equal(batchGenerationRunning({...state,generationStatus:'IMPORTING'}),true);
  assert.equal(batchGenerationRunning({...state,generationStatus:'FAILED'}),false);
  assert.equal(batchGenerationRunning({...state,generationStatus:'SUCCEEDED'}),false);
});

test('新增素材与版本修订都留在素材列表，不进入整批进度页', () => {
  const existing={...draft(),generationStatus:'RUNNING',materials:[{status:'READY'}]};
  assert.equal(batchGenerationRunning({...existing,generationAdditions:[{status:'RUNNING'}]}),false);
  assert.equal(batchGenerationRunning({...existing,generationStatus:'REVISING'}),false);
  assert.equal(batchGenerationRunning({...existing,generationCounts:[{}]}),false);
});
test('单条重生成在引擎完成、导入和重新打开时均不使用历史整批计数', () => {
  const generationCounts = [{type:'VIDEO',completed:2,total:2},{type:'IMAGE',completed:4,total:4},{type:'CAROUSEL',completed:2,total:2}];
  const materials = [{id:'video-1',type:'VIDEO',status:'READY'}, {id:'card-1',type:'IMAGE',status:'READY'}, {id:'carousel-1',type:'CAROUSEL',status:'READY'}];
  for (const {id:sourceId,type} of materials) {
    const state = {...draft(),materials,generationCounts:[{type,completed:0,total:1}],generationStatus:'REVISING',materialRevision:{requestId:'r1',sourceId,status:'CONFIRMED'}};
    assert.equal(batchGenerationRunning(state),false);
    assert.deepEqual(materialRevisionProgress(state),{sourceId,label:'正在重新生成'});
    for (const generationStatus of ['RUNNING','IMPORTING']) {
      const imported = JSON.parse(JSON.stringify({...state,generationStatus,generationCounts,
        materialRevision:{...state.materialRevision,status:'SUCCEEDED',materialId:'revised'}}));
      assert.equal(batchGenerationRunning(imported),false);
      assert.equal(productSelectionLocked(imported),true);
      assert.deepEqual(materialRevisionProgress(imported),{sourceId,label:'正在准备新版本'});
    }
  }
});

test('回执待确认不切换页面，完成的修订不干扰新批次、追加或版本处理', () => {
  const base = {...draft(),generationCounts:[{},{},{}],materials:[{id:'original',status:'READY'}],
    materialRevision:{requestId:'r',sourceId:'original',status:'UNCERTAIN'}};
  const uncertain = {...base,generationStatus:'UNCERTAIN'};
  assert.equal(batchGenerationRunning(uncertain),false);
  assert.deepEqual(materialRevisionProgress(uncertain),{sourceId:'original',label:'本次生成结果待确认'});
  const done={...base,generationStatus:'SUCCEEDED',materialRevision:{...base.materialRevision,status:'SUCCEEDED'}};
  assert.equal(materialRevisionProgress(done),undefined);
  assert.equal(batchGenerationRunning(done),false);
  assert.equal(batchGenerationRunning({...done,generationStatus:'QUEUED',materialRevision:null}),true);
  assert.equal(batchGenerationRunning({...done,generationStatus:'IMPORTING',materialRevision:null}),true);
  const adding={...done,generationStatus:'IMPORTING',generationAdditions:[{type:'VIDEO',status:'IMPORTING'}]};
  assert.equal(materialRevisionProgress(adding),undefined);
  assert.equal(batchGenerationRunning(adding),false);
  const newBatch={...done,generationStatus:'RUNNING',materialRevision:{...done.materialRevision,status:'FAILED'}};
  assert.equal(materialRevisionProgress(newBatch),undefined);
  assert.equal(batchGenerationRunning(newBatch),true);
});

test('进度绑定原素材行，版本对比仍由对应素材入口打开', () => {
  const step=readFileSync(new URL('../src/pages/campaigns/create/CreateMaterialsStep.vue',import.meta.url),'utf8');
  assert.match(step, /v-if="revisions.get\(m.id\)"[^>]+role="status"/);
  assert.match(step, /class="revision-badge"[^>]+@click="reviewSourceId = m.id"/);
  assert.doesNotMatch(step, /watch\(\(\) => props\.state\.materialRevision\?\.requestId/);
  assert.match(step, /batchGenerationRunning\(props\.state, !!pendingAddition\.value \|\| !!additionDialog\.value\)/);
});

test('余额预检拒绝时草稿仍在素材选择；服务器确认排队后才进入生成进度', () => {
  const before=draft();
  assert.equal(batchGenerationRunning(before),false);
  assert.equal(shouldPromptGeneration(before),true);
  assert.equal(batchGenerationRunning({...before,generationStatus:'QUEUED'}),true);
  assert.equal(shouldPromptGeneration({...before,generationStatus:'QUEUED'}),false);
});
test('单条新增在排队、生成、导入、回执不明和重新进入时仅恢复列表进度', () => {
  const existing={...draft(),generationStatus:'SUCCEEDED',generationCounts:[{type:'VIDEO',completed:0,total:1}],materials:[{status:'READY'}]};
  for(const status of ['QUEUED','SUBMITTING','SENDING','RUNNING','IMPORTING','UNCERTAIN','UNKNOWN']) {
    const state={...existing,generationStatus:'RUNNING',generationCounts:[{},{},{}],generationAdditions:[{id:'old',status:'SUCCEEDED',type:'IMAGE'},{id:'current',status,type:'VIDEO'}]};
    assert.equal(batchGenerationRunning(state),false);
    assert.equal(batchGenerationRunning(JSON.parse(JSON.stringify(state))),false);
    assert.equal(batchGenerationRunning({...state,materials:[]}),false);
    assert.equal(productSelectionLocked(state),true);
    assert.equal(activeGenerationAddition(state).id,'current');
  }
  for(const status of ['SUCCEEDED','FAILED','CANCELLED']) {
    const state={...existing,generationStatus:status,generationAdditions:[{id:'current',status,type:'VIDEO'}]};
    assert.equal(batchGenerationRunning(state),false);
    assert.equal(activeGenerationAddition(state),undefined);
  }
});
test('生成任务的全部执行阶段均锁定商品，旧的允许调整标记不能解除限制', () => {
  for (const generationStatus of ['QUEUED','SUBMITTING','RUNNING','IMPORTING','REVISING','UNCERTAIN'])
    assert.equal(productSelectionLocked({ ...draft(), generationStatus, canAdjustProductsDuringGeneration: true }), true);
  assert.equal(productSelectionLocked(undefined),false);
  assert.equal(productSelectionLocked({ ...draft(), generationStatus:'SUCCEEDED' }),false);
});
test('只要还有单条素材或追加生成未结束就保持锁定，全部结束后解除', () => {
  assert.equal(productSelectionLocked({ ...draft(), generationStatus:'FAILED',materials:[{status:'PROCESSING'}] }),true);
  assert.equal(productSelectionLocked({ ...draft(), generationStatus:'FAILED',generationAdditions:[{status:'RUNNING'}] }),true);
  assert.equal(productSelectionLocked({ ...draft(), productSelectionLocked:true }),true);
  assert.equal(productSelectionLocked({ ...draft(), generationStatus:'FAILED',materials:[{status:'FAILED'}],generationAdditions:[{status:'FAILED'}] }),false);
});

test('未产出素材时，首次进入及关闭后重新进入均提示，空选择不代表已有素材', () => {
  assert.equal(shouldPromptGeneration(draft()), true);
  const saved = JSON.parse(JSON.stringify({ ...draft(), generationSelection: [] }));
  assert.equal(hasGenerationDecision(saved), true);
  assert.equal(shouldPromptGeneration(saved), true);
  assert.deepEqual(selectedGenerationProducts(saved), ['123','456']);
});

test('到过第三步的草稿仍逐商品核对，没有任务的商品才进入生成选择', () => {
  assert.equal(shouldPromptGeneration({...draft(),step:2,reachedStep:3}), true);
  for (const generationStatus of ['QUEUED','SUBMITTING','SENDING','RUNNING','IMPORTING','REVISING','UNCERTAIN']) {
    assert.equal(shouldPromptGeneration({ ...draft(), generationStatus }),false);
  }
  assert.equal(shouldPromptGeneration({...draft(),generationStatus:'SUCCEEDED',generationProductIds:['123','456']}),false);
  assert.equal(shouldPromptGeneration({...draft(),generationStatus:'FAILED',generationProductIds:['123','456']}),false);
});

test('默认仅勾选未准备素材的商品，不重复选择已发起生成的历史商品', () => {
  assert.deepEqual(selectedGenerationProducts(draft()), ['123', '456']);
  assert.deepEqual(selectedGenerationProducts({ ...draft(), generationSelection: ['456', '789'] }), ['123']);
  assert.deepEqual(selectedGenerationProducts({ ...draft(), generationProductIds: ['123'] }), ['456']);
});

test('智能生成、素材库选择和本地上传的现有素材均排除，不能只按计划是否有素材判断', () => {
  for(const origin of [{source:'LYNX'},{source:'LYNX',addedVia:'LIBRARY'},{source:'UPLOAD',addedVia:'UPLOAD'}]) {
    const state={...draft(),materials:[{productId:'123',status:'READY',...origin}]};
    assert.equal(shouldPromptGeneration(state),true);
    assert.deepEqual(generationPromptProductIds(state),['456']);
    assert.deepEqual(selectedGenerationProducts(state),['456']);
    assert.equal(shouldPromptGeneration({...state,materials:[...state.materials,{productId:'456',status:'READY'}]}),false);
  }
});

test('调整商品后同时提示保留商品与新增商品中未准备素材的部分', () => {
  const state={...draft(),products:[...draft().products,{qcProductId:'789'}],generationSelection:[],generationPendingProductIds:['789'],materials:[{productId:'123',status:'READY'}]};
  assert.deepEqual(selectedGenerationProducts(JSON.parse(JSON.stringify(state))),['456','789']);
  assert.equal(shouldPromptGeneration(state),true);
  assert.deepEqual(selectedGenerationProducts({...state,materials:[...state.materials,{productId:'789',status:'READY'}]}),['456']);
});

test('追加生成或素材上传处理未结束时不弹出新一轮生成选择', () => {
  const state={...draft(),generationStatus:'SUCCEEDED',generationAdditions:[{productId:'123',status:'RUNNING'}]};
  assert.equal(shouldPromptGeneration(state),false);
  assert.deepEqual(generationPromptProductIds(state),['456']);
  assert.equal(shouldPromptGeneration({...draft(),materials:[{productId:'123',status:'PROCESSING'}]}),false);
});

test('失败素材与失败生成保留原重试入口，不自动重新选择已处理商品', () => {
  assert.deepEqual(generationPromptProductIds({...draft(),materials:[{productId:'123',status:'FAILED'}],generationSelection:['456']}),[]);
  assert.equal(shouldPromptGeneration({...draft(),generationStatus:'FAILED',generationSelection:['123','456']}),false);
});
