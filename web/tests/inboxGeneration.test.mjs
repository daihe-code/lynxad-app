import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { generationNotice, generationNoticeRoute } from '../src/features/tenant/inboxGeneration.ts';
import { generationNoticeTarget } from '../src/features/delivery/generationNoticeTarget.ts';
const legacy = (count) => ({id:'notice',bizType:'CREATION_GENERATED',bizId:'plan',title:'部分素材生成未完成',body:`计划「旧计划」生成阶段已结束，已产出 ${count} 条素材。成功结果已保留，可重试失败项。素材登记、检查和千川同步状态请返回本计划查看。`});
test('新增素材结果仅从消息通知定位，不在投放计划列表提示',()=>{
  const failed={...legacy(0),unread:true,result:{outcome:'FAILED',operationId:'addition:request',materialType:'VIDEO',creationPlanId:'plan',produced:0}};
  const done={...failed,id:'next',result:{...failed.result,outcome:'GENERATED',produced:1,operationId:'addition:next',materialId:'video'}};
  const state={planId:'plan',materials:[{id:'video',productId:'perfume',type:'VIDEO'}],
    generationAdditions:[{id:'request',productId:'bag',type:'VIDEO'},{id:'next',productId:'perfume',type:'VIDEO'}]};
  assert.equal(generationNoticeTarget(state,failed).productId,'bag');
  assert.equal(generationNoticeTarget(state,done).materialId,'video');
  assert.equal(generationNotice(failed).title,'视频生成失败');
  assert.equal(generationNotice(done).title,'视频已生成');
  assert.deepEqual(generationNoticeRoute(done),{path:'/campaigns/plan',query:{step:'3',notice:'next'}});
  for (const [materialType,label] of [['VIDEO','视频'],['IMAGE','商品卡图片'],['CAROUSEL','图文']]) {
    for (const item of [done,failed]) {
      const message={...item,result:{...item.result,materialType}};
      assert.equal(generationNotice(message).title,label+(item===done?'已生成':'生成失败'));
      assert.equal(generationNoticeRoute(message).query.notice,item.id);
    }
  }
});
test('重新生成的成功和失败均可从消息中心进入，旧失败不指向同一素材的新任务',()=>{
  const failed={...legacy(0),unread:true,result:{outcome:'FAILED',operationId:'revision:r1',materialId:'source',creationPlanId:'plan',produced:0}};
  const done={...failed,id:'next',result:{...failed.result,outcome:'NEW_VERSION',operationId:'r2',materialId:'new',produced:1}};
  const state={planId:'plan',materials:[{id:'source',type:'IMAGE',productId:'bag'}],materialRevision:{sourceId:'source',requestId:'r1'}};
  assert.equal(generationNoticeTarget(state,failed).failedRevision,true);
  assert.equal(generationNotice(failed).title,'素材重新生成失败');
  state.materialRevision.requestId='r2';
  assert.equal(generationNoticeTarget(state,failed),null);
  assert.equal(generationNotice(done).title,'新版本已生成，待确认');
  for(const message of [done,failed,{...done,unread:false}]) {
    assert.deepEqual(generationNoticeRoute(message),{path:'/campaigns/plan',query:{step:'3',notice:message.id}});
  }
});
test('投放计划列表不再订阅未读素材结果或渲染查看结果入口',()=>{
  const list=readFileSync(new URL('../src/pages/campaigns/List.vue',import.meta.url),'utf8');
  assert.doesNotMatch(list,/additionInbox|addition-result|查看结果|generationNotice/);
  assert.match(list,/<PlanContentSummary\b/);
});
test('历史0产出消息改为失败，部分结果只保留一份计划摘要和短说明',()=>{
  const zero=generationNotice(legacy(0));assert.equal(zero.title,'素材生成失败');assert.equal(zero.action,'查看素材结果');assert.equal(zero.planName,'旧计划');assert.equal(zero.body,'本次未生成素材。');
  const partial=generationNotice(legacy(4));assert.equal(partial.title,'部分素材生成完成');assert.equal(partial.action,'查看素材结果');assert.match(partial.body,/4 条素材/);assert.doesNotMatch(partial.body,/旧计划|返回本计划/);
});
test('新旧生成成功通知只呈现生成结果，不暴露后台同步过程',()=>{
  const old={...legacy(4),title:'素材生成完成'};
  const current={...old,result:{outcome:'GENERATED',creationPlanId:'plan',jobId:'job',produced:4}};
  for(const item of [old,current]) assert.equal(generationNotice(item).body,'已生成 4 条素材，可查看本次结果。');
  const state={planId:'plan',engineJobId:'job',materials:[]};
  assert.equal(generationNoticeTarget(state,current).note,'素材当前状态请在下方查看。');
});
test('消息进入素材步骤并携带唯一消息标识，修改中的素材使用确切工作草稿',()=>{
  assert.deepEqual(generationNoticeRoute(legacy(4)),{path:'/campaigns/plan',query:{step:'3',notice:'notice'}});
  const version={...legacy(1),bizType:'CREATION_EDIT_GENERATED',bizId:'original',result:{outcome:'NEW_VERSION',planName:'原计划',creationPlanId:'working',jobId:'job',materialId:'new',produced:1}};
  assert.equal(generationNotice(version).action,'查看新版本');assert.deepEqual(generationNoticeRoute(version),{path:'/campaigns/create',query:{draftId:'working',step:'3',notice:'notice'}});
});
test('任务入口定位新版本及失败商品，旧任务不冒充当前任务',()=>{
  const state={planId:'plan',engineJobId:'job',products:[],materials:[{id:'new',engineJobId:'job',type:'VIDEO',productId:'product'}],generationIssues:[{productId:'failed-product',type:'IMAGE',message:'服务返回失败'}]};
  const current={...legacy(1),result:{outcome:'NEW_VERSION',planName:'计划',creationPlanId:'plan',jobId:'job',operationId:'batch',materialId:'new',produced:1}};
  const target=generationNoticeTarget(state,current);assert.equal(target.materialId,'new');assert.equal(target.productId,'product');assert.equal(target.type,'VIDEO');assert.deepEqual(target.reasons,['生成失败']);
  const past=generationNoticeTarget(state,{...current,result:{...current.result,jobId:'old-job',materialId:'removed'}});assert.match(past.note,/较早的生成任务/);assert.deepEqual(past.reasons,[]);assert.equal(past.materialId,undefined);
  assert.equal(generationNoticeTarget(state,{...current,result:{...current.result,creationPlanId:'other'}}),null);
  assert.match(generationNoticeTarget(state,legacy(4)).note,/历史消息未记录具体任务/);
});
test('查看新版本可定位尚未加入投放计划的候选素材',()=>{
  const state={planId:'plan',materials:[{id:'old',productId:'product',type:'VIDEO'}],materialVersions:[{sourceId:'old',material:{id:'new',productId:'product',type:'VIDEO',status:'READY'}}]};
  const message={...legacy(1),result:{outcome:'NEW_VERSION',creationPlanId:'plan',materialId:'new',jobId:'past-job'}};
  assert.equal(generationNoticeTarget(state,message).materialId,'new');assert.equal(state.materials.length,1);
});

test('素材页不渲染任务消息提示，合法的通知入口仍定位到对应素材',()=>{
  const step=readFileSync(new URL('../src/pages/campaigns/create/CreateMaterialsStep.vue',import.meta.url),'utf8');
  assert.doesNotMatch(step,/GenerationNoticeResult|重新加载任务消息|任务消息已不存在/);
  assert.match(step,/useGenerationNoticeFocus\(\(\) => props\.state, focusNotice\)/);
});

test('移除页首人工核查入口，保存及后台轮询仍接收完成回执',()=>{
  const wizard=readFileSync(new URL('../src/pages/campaigns/Create.vue',import.meta.url),'utf8');
  assert.doesNotMatch(wizard,/核查保存结果|verifyContent/);
  assert.match(wizard,/acceptWrite\(await api\.saveContentEdit\(state.value!\)\);await contentSaved\(\);schedulePoll\(\)/);
  assert.match(wizard,/acceptRead\(updated\); if\(contentEditing.value\)await contentSaved\(\)/);
  assert.match(wizard,/busy \|\| contentLocked \|\| draftRestoring/);
});
