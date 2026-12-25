import { canRequestPublish, productMedia, publishBlocker } from '../src/features/delivery/materialProcessing.ts';
import { confirmedReplacement, revisionFor } from '../src/features/delivery/materialRevision.ts';
test('只在同一计划确认替换后跟随新版，保留两者、待核对和其他选中项不跳转',()=>{
  for (const type of ['VIDEO','IMAGE','CAROUSEL']) {
    const a={id:'old',type,productId:'a',title:'同名'};
    const b={...a,id:'added'};
    const candidate={...a,id:'new'};
    const before={planId:'draft',materials:[b,a],materialVersions:[{sourceId:a.id,material:candidate}]};
    const after={planId:'draft',materials:[b,candidate],materialVersions:[]};
    assert.equal(confirmedReplacement(before,after,'old'),candidate);
    assert.equal(confirmedReplacement(before,after,'added'),undefined);
    assert.equal(confirmedReplacement(before,before,'old'),undefined);
    assert.equal(confirmedReplacement(before,{...after,materials:[a,b,candidate]},'old'),undefined);
    assert.equal(confirmedReplacement(before,{...after,materials:[b,{...candidate,productId:'b'}]},'old'),undefined);
    assert.equal(confirmedReplacement(before,{...after,planId:'other'},'old'),undefined);
  }
});
test('新版本先对比，回执确认才允许替换，真实生成失败保留失败操作',()=>{
  const version={sourceId:'source',decision:'PENDING',material:{...material('UNCERTAIN'),id:'next',type:'VIDEO'}};
  const state={materialVersions:[version]};
  assert.equal(revisionFor(state,'source').previewOnly,true);
  version.material={...version.material,status:'READY',processing:undefined};
  assert.equal(revisionFor(state,'source').phase,'ready');
  assert.ok(!revisionFor(state,'source').previewOnly);
  version.material.status='FAILED';
  assert.equal(revisionFor(state,'source').phase,'failed');
});
test('两商品各五条，晚回执可预览但不算可投放，恢复不重复',()=>{
  const state={materials:[],heldMaterials:[]};
  for(const [productId,ready] of [['yoga',3],['gloves',4]]) {
    for(let i=0;i<5;i++) {
      const m={...material('UNCERTAIN'),productId,type:'VIDEO',id:productId+i,previewUrl:'/preview'};
      if(i<ready)state.materials.push({...m,status:'READY',processing:undefined});
      else state.heldMaterials.push(m);
    }
    const {rows,held}=productMedia(state,productId);
    assert.equal(rows.length,5);assert.equal(rows.filter(materialIsReady).length,ready);
    assert.ok(held.every(materialHasPreview));
    assert.equal(rows.filter(materialDisplayIsReady).length,5);
    assert.equal(materialProcessingLabel(held[0]),'生成完成');
    assert.equal(compositionMediaIsReady({...state,products:[{qcProductId:productId}]}),false);
    assert.equal(canRequestPublish({...state,products:[{qcProductId:productId}]}),true);
  }
  state.materials.push({...state.heldMaterials.at(-1),status:'READY',processing:undefined});
  assert.equal(productMedia(state,'gloves').rows.length,5);
  assert.equal(productMedia(state,'gloves').held.length,0);
});
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { canPreviewWhileSyncing, compositionMediaIsReady, materialProcessingLabel, materialDisplayIsReady, materialIsReady, materialHasPreview, generationResultLabel, processingSummary, componentLabel } from '../src/features/delivery/materialProcessing.ts';
import { materialFailed, materialFailureReason, productHasFailure } from '../src/features/delivery/materialFailures.ts';
const material=(syncStatus,stage='SYNC')=>({status:'FAILED',engineMaterialId:'engine-result',processing:{generationStatus:'SUCCEEDED',storageStatus:'SUCCEEDED',reviewStatus:'SUCCEEDED',syncStatus,stage,components:[],canRetrySync:syncStatus==='FAILED'}});
test('只允许已入库且质检通过的素材排队发布，不能替代已投放计划的保存校验',()=>{
  const m={...material('PENDING'),id:'late',productId:'p',type:'VIDEO'};
  const s={products:[{qcProductId:'p'}],materials:[m]};
  assert.equal(canRequestPublish(s),true);
  assert.equal(canRequestPublish({...s,contentEdit:{}}),false);
  assert.equal(canRequestPublish({...s,products:[...s.products,{qcProductId:'missing'}]}),false);
  for(const fields of [{stage:'GENERATION'},{reviewStatus:'REJECTED'},{storageStatus:'PENDING'},{syncStatus:'REJECTED'}]){
    assert.equal(canRequestPublish({...s,materials:[{...m,processing:{...m.processing,...fields}}]}),false);
  }
});
test('发布提示定位阻塞的图文，六图无声组合就绪后恢复发布，不放行拒审素材',()=>{
  const items=['VIDEO','VIDEO','IMAGE','CAROUSEL'].map((type,id)=>({
    ...material('SUCCEEDED','READY'),status:'READY',id:String(id),productId:'p',type
  }));
  const state={products:[{qcProductId:'p'}],materials:items};
  const carousel=items[3];
  const p=carousel.processing;
  p.components=['TEXT',...Array.from({length:6},(_,i)=>'IMAGE_'+i)].map(component=>({
    component,storageStatus:'SUCCEEDED',reviewStatus:'NOT_REQUIRED',syncStatus:'SUCCEEDED'
  }));
  const pending={component:'AUDIO',storageStatus:'PENDING'};
  p.components.push(pending);
  Object.assign(p,{stage:'REGISTRATION',storageStatus:'PENDING'});
  assert.equal(canRequestPublish(state),false);
  assert.deepEqual(publishBlocker(state),{message:'图文：正在保存音频',material:carousel});
  p.components.pop();
  Object.assign(p,{stage:'READY',storageStatus:'SUCCEEDED'});
  assert.equal(publishBlocker(state),undefined);
  assert.equal(canRequestPublish(state),true);
  p.stage='SYNC';
  p.components[5].syncStatus='REJECTED';
  assert.equal(canRequestPublish(state),false);
  assert.equal(publishBlocker(state).message,'图文：平台审核未通过');
});
test('后台同步不展示独立状态或刷新按钮，不能将预览当作可发布回执',()=>{
  for(const sync of ['FAILED','UNCERTAIN','WAITING_AUTH','RUNNING','PENDING','PAUSED','SUCCEEDED']){
    const m={...material(sync),status:'PROCESSING'};
    assert.equal(materialProcessingLabel(m),'生成完成');
    assert.equal(materialDisplayIsReady(m),true);
    assert.equal(materialIsReady(m),false);
    assert.equal(materialFailed(m),false);
  }
  const step=readFileSync(new URL('../src/pages/campaigns/create/CreateMaterialsStep.vue',import.meta.url),'utf8');
  assert.doesNotMatch(step,/刷新预览|刷新状态|刷新素材状态|暂未加入投放|千川同步待确认/);
  assert.match(step,/素材 <b>{{ materials.length }}/);
  assert.equal(generationResultLabel({generationResultStatus:'SUCCEEDED',generationStatus:'FAILED'}),'生成完成');
});
test('质检、登记、投放校验分开归因，不能全部显示成上传失败',()=>{
  const m=material('PENDING','REVIEW');m.processing.reviewStatus='REJECTED';assert.equal(materialProcessingLabel(m),'已生成 · 质检失败');
  m.processing.stage='REGISTRATION';m.processing.storageStatus='FAILED';assert.equal(materialProcessingLabel(m),'已生成 · 登记失败');
  m.processing.stage='VALIDATION';assert.equal(materialProcessingLabel(m),'素材处理中');
});
test('人工素材不标成AI生成；旧接口的失败不猜测原因',()=>{
  const m=material('FAILED');m.processing.generationStatus='NOT_REQUIRED';assert.equal(materialProcessingLabel(m),'素材处理中');
  assert.equal(materialProcessingLabel({status:'FAILED',previewUrl:'https://preview.test/image.png'}),'素材处理中');
});
test('文件有预览也不能绕过质检与同步状态的发布门槛',()=>{
  const m=material('UNCERTAIN');m.status='READY';m.previewUrl='https://preview.test/file';assert.equal(materialIsReady(m),false);
  m.processing.stage='READY';assert.equal(materialIsReady(m),true);
  assert.equal(materialIsReady({status:'READY'}),true);
});
test('汇总按阶段计数，原始图片、视频封面和图文组件均有明确名称',()=>{
  const ready=material('SUCCEEDED','READY');ready.status='READY';
  assert.equal(processingSummary([ready,material('FAILED'),material('PENDING','REVIEW')]),'可投放 1/3 条 · 质检待处理 1 条 · 千川同步待处理 1 条');
  assert.equal(componentLabel('COVER'),'视频封面');assert.equal(componentLabel('IMAGE_1'),'图片 2');
  assert.equal(generationResultLabel({generationResultStatus:'PARTIAL_FAILED',generationStatus:'FAILED'}),'部分生成未完成');
});
test('预览失效只影响预览入口，不把已就绪素材改为生成失败',()=>{
  const m=material('SUCCEEDED','READY');m.status='READY';m.type='VIDEO';
  assert.equal(materialHasPreview(m),false);assert.equal(materialIsReady(m),true);assert.equal(materialProcessingLabel(m),'已就绪');
  m.type='CAROUSEL';m.previewUrl='https://preview.test/audio.mp3';assert.equal(materialHasPreview(m),false);
  m.imageUrls=['https://preview.test/image.jpg'];assert.equal(materialHasPreview(m),true);
});
test('Muse 视频和图文可在同步完成前预览，不会变成可投放',()=>{
  for(const type of ['VIDEO','CAROUSEL']){
    const m={...material('PENDING'),id:'engine-result',type,enginePreviewAvailable:true};
    assert.equal(canPreviewWhileSyncing(m),true);
    assert.equal(materialIsReady(m),false);
    assert.equal(canPreviewWhileSyncing({...m,enginePreviewAvailable:false}),false);
    assert.equal(canPreviewWhileSyncing({...m,id:'other-result'}),false);
    assert.equal(canPreviewWhileSyncing({...m,type:'IMAGE'}),false);
  }
});
test('旧标题复核记录直接显示质检失败，不能误报生成失败或已就绪',()=>{
  const shared=material('SUCCEEDED','REVIEW');shared.status='READY';shared.type='VIDEO';shared.productId='lip';
  shared.processing.reviewStatus='REJECTED';
  shared.processing.components=[{component:'VIDEO',reviewStatus:'SUCCEEDED'},{component:'COVER',reviewStatus:'SUCCEEDED'},{component:'TEXT',reviewStatus:'MANUAL_REVIEW'}];
  const videos=['one','two','three'].map(id=>({...shared,id}));
  const [pass,pending,rejected]=videos;
  pass.auditStatus='PASS';pending.auditStatus='IN_PROGRESS';rejected.auditStatus='REJECT';
  assert.deepEqual(videos.map(m=>materialDisplayIsReady(m)),[false,false,false]);
  assert.deepEqual(videos.map(m=>materialFailed(m)),[true,true,true]);
  assert.equal(materialFailureReason({...pass,error:'建议人工复核'},{generationIssues:[{materialId:pass.id}]}),'标题质检失败');
  assert.equal(productHasFailure({materials:videos},'lip','VIDEO'),true);
  assert.equal(productHasFailure({materials:videos},'lip'),true);
  assert.equal(productHasFailure({materials:videos},'lip','TITLE'),false);
  assert.equal(materialIsReady(videos[0]),false);
  const badCover={...shared,processing:{...shared.processing,components:[shared.processing.components[0],{component:'COVER',reviewStatus:'REJECTED'},shared.processing.components[2]]}};
  assert.equal(materialDisplayIsReady(badCover),false);
  assert.equal(materialProcessingLabel(badCover),'已生成 · 质检失败');
  assert.equal(productHasFailure({materials:[...videos,badCover]},'lip','VIDEO'),true);
});
test('投放素材页没有单独加载视频审核结果，仍保留素材失败提示和预览',()=>{
  const list=readFileSync(new URL('../src/pages/campaigns/create/CreateMaterialsStep.vue',import.meta.url),'utf8');
  assert.doesNotMatch(list,/videoAudits|creationVideoAudits|视频不符合规则/);
  assert.match(list,/productHasFailure\(state, productId, key\)/);
  assert.match(list,/失败原因：\{\{ materialFailureReason\(m, state\) \}\}/);
  assert.match(list,/<MaterialPreview :material="active"/);
});
test('已投放编辑保存复用的素材不被历史质检拦住，新素材仍需要实际就绪',()=>{
  const existing={...material('SUCCEEDED','REVIEW'),id:'existing',productId:'lip',status:'READY'};
  existing.processing.reviewStatus='REJECTED';
  existing.processing.components=[{component:'TEXT',reviewStatus:'MANUAL_REVIEW'},{component:'VIDEO',reviewStatus:'SUCCEEDED'}];
  const publishedEdit={materials:[existing],products:[{qcProductId:'lip'}],contentEdit:{retainedMaterialIds:['existing']}};
  assert.equal(compositionMediaIsReady({...publishedEdit,contentEdit:undefined}),false);
  assert.equal(compositionMediaIsReady(publishedEdit),true);
  const newVideo={...existing,id:'new',processing:{...existing.processing,components:[{component:'TEXT',reviewStatus:'MANUAL_REVIEW'},{component:'VIDEO',reviewStatus:'REJECTED'}]}};
  assert.equal(compositionMediaIsReady({...publishedEdit,materials:[existing,newVideo]}),false);
  assert.equal(compositionMediaIsReady({...publishedEdit,materials:[existing,{...newVideo,processing:{...existing.processing}}]}),false);
  assert.equal(compositionMediaIsReady({...publishedEdit,products:[...publishedEdit.products,{qcProductId:'not-covered'}]}),false);
});
