import assert from 'node:assert/strict';
import test from 'node:test';
import { activeGenerationIssues, generationFailureRows, materialFailed, materialFailureReason, productHasFailure } from '../src/features/delivery/materialFailures.ts';

test('已挂在原素材的重新生成失败不再单列为批量失败，其他失败项保留',()=>{
  const s={materials:[{id:'old',productId:'bag',type:'VIDEO',status:'READY'}],
    materialRevision:{sourceId:'old',requestId:'r1',status:'FAILED'},
    generationIssues:['revision:r1','batch-video'].map(slotId=>({slotId,productId:'bag',type:'VIDEO'}))};
  assert.deepEqual(generationFailureRows(s,'bag','VIDEO').map(i=>i.slotId),['batch-video']);
  assert.equal(productHasFailure(s,'bag','VIDEO'),true);
  s.materials=[];
  assert.equal(generationFailureRows(s,'bag','VIDEO').length,2);
});

const state=()=>({materials:[],generationIssues:[{productId:'p2',type:'VIDEO',slotId:'video-2',message:'视频服务超时',title:'户外通勤视频'}]});
test('音轨待复核可预览但不是生成失败，也不增加投放素材',()=>{
  const s=state();s.generationIssues[0]={...s.generationIssues[0],materialId:'preview',previewOnly:true,message:'音轨待复核'};
  assert.equal(productHasFailure(s,'p2','VIDEO'),false);
  assert.equal(generationFailureRows(s,'p2','VIDEO')[0].previewOnly,true);
  assert.equal(s.materials.length,0);
});
test('失败只标记对应商品和素材类型，未产出文件也有失败条目',()=>{
  const s=state();assert.equal(productHasFailure(s,'p1'),false);assert.equal(productHasFailure(s,'p2'),true);
  assert.equal(productHasFailure(s,'p2','VIDEO'),true);
  for(const type of ['IMAGE','CAROUSEL','TITLE'])assert.equal(productHasFailure(s,'p2',type),false);
  assert.equal(generationFailureRows(s,'p2','VIDEO')[0].message,'视频服务超时');
  assert.deepEqual(generationFailureRows(s,'p1','VIDEO'),[]);
});
test('旧回执中的生成错误也只展示生成失败，其他校验保留操作提示',()=>{
  const s=state();
  const m={id:'v2',status:'FAILED',error:'internal error 429',processing:{stage:'GENERATION'}};
  assert.equal(materialFailureReason(m,s),'生成失败');
  delete m.processing;
  s.generationIssues[0].materialId=m.id;
  assert.equal(materialFailureReason(m,s),'生成失败');
  assert.equal(materialFailureReason({id:'other',error:'素材标题过短',processing:{stage:'VALIDATION'}},s),'素材标题过短');
});
test('同步异常交给后台恢复，不暴露技术原因及错误徽标',()=>{
  const m={id:'v2',productId:'p2',type:'VIDEO',status:'FAILED',error:'千川上传被拒绝',processing:{stage:'SYNC',generationStatus:'SUCCEEDED',storageStatus:'SUCCEEDED',reviewStatus:'SUCCEEDED',syncStatus:'FAILED'}};
  const s=state();s.generationIssues[0].materialId='v2';s.materials=[m];
  assert.equal(materialFailed(m),false);assert.equal(materialFailureReason(m,s),'');
  assert.deepEqual(generationFailureRows(s,'p2','VIDEO'),[]);
  assert.equal(productHasFailure(s,'p2','VIDEO'),false);assert.deepEqual(activeGenerationIssues(s),[]);
});
test('成功回显后移除过期失败标记，历史原因不污染现有结果',()=>{
  const s=state();s.generationIssues[0].materialId='v2';
  s.materials=[{id:'v2',productId:'p2',type:'VIDEO',status:'READY',processing:{stage:'READY',syncStatus:'SUCCEEDED'}}];
  assert.equal(materialFailed(s.materials[0]),false);assert.deepEqual(activeGenerationIssues(s),[]);
  assert.equal(productHasFailure(s,'p2','VIDEO'),false);assert.deepEqual(generationFailureRows(s,'p2','VIDEO'),[]);
});
test('缺少类型的旧记录仅在对应商品下提示，不猜测四个tab均失败',()=>{
  const s=state();s.generationIssues=[{productId:'p2',message:'创意规划失败'}];
  assert.equal(productHasFailure(s,'p2'),true);
  for(const type of ['VIDEO','IMAGE','CAROUSEL','TITLE'])assert.equal(productHasFailure(s,'p2',type),false);
});

test('本地上传的聚合阶段仍为REVIEW时，也不展示同步底层原因',()=>{
  const m={id:'upload',productId:'p1',status:'PROCESSING',error:'错误码 1511',processing:{stage:'REVIEW',syncStatus:'FAILED',reviewStatus:'PENDING',components:[]}};
  assert.equal(materialFailed(m),false);assert.equal(materialFailureReason(m,{materials:[m]}),'');
});
