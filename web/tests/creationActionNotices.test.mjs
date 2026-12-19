import test from 'node:test';
import assert from 'node:assert/strict';
import { createCreationActionNotices } from '../src/features/delivery/creationActionNotices.ts';
const state=(extra={})=>({planId:'plan',revision:1,materials:[],generationStatus:'SUCCEEDED',...extra});
const material=(id,status='READY',extra={})=>({id,type:'VIDEO',productId:'product',status,titles:[],...extra});
function setup(){const shown=[];return {shown,notices:createCreationActionNotices(options=>{assert.equal(options.duration,3000);shown.push(options.message);})};}

test('单张图片即时返回或轮询完成时，弹框内显示结果，收起后只提醒一次',()=>{
  for (const immediate of [true,false]) for (const visible of ['pic','']) for (const success of [true,false]) {
    const {shown,notices}=setup();
    const job={id:'pic',productId:'product',type:'IMAGE',materialId:'photo'};
    const draft={products:[{qcProductId:'product'}]};
    const done=state({...draft,generationAdditions:[{...job,status:success?'SUCCEEDED':'FAILED'}],
      materials:success?[material('photo','READY',{type:'IMAGE',generationRequestId:'pic'})]:[]});
    notices.addition(immediate?done:state({...draft,generationAdditions:[{...job,status:'QUEUED'}]}),'pic',visible);
    notices.observe(done,visible);
    notices.observe(done,'');
    assert.deepEqual(shown,visible?[]:[success?'图片已生成，已加入素材列表':'图片生成失败，已有素材不受影响']);
  }
});

test('图文收起后仅提醒本套结果，不能在导入期间提醒或重复播报',()=>{
  for (const success of [true,false]) {
    const {shown,notices}=setup();
    const job={id:'album',productId:'product',type:'CAROUSEL',materialId:'set'};
    const receipt=status=>state({products:[{qcProductId:'product'}],generationAdditions:[{...job,status}],
      materials:status==='SUCCEEDED'?[material('set','READY',{type:'CAROUSEL',generationRequestId:'album'})]:[]});
    notices.addition(receipt('RUNNING'),'album','album');
    notices.observe(receipt('IMPORTING'),'');
    assert.deepEqual(shown,[]);
    const done=receipt(success?'SUCCEEDED':'FAILED');
    notices.observe(done,'');
    notices.observe(done,'');
    assert.deepEqual(shown,[success?'图文已生成，已加入素材列表':'图文生成失败，已有素材不受影响']);
  }
});

test('each newly added video, product card and carousel waits for readiness for library and upload',()=>{
  for(const type of ['VIDEO','IMAGE','CAROUSEL'])for(const addedVia of ['LIBRARY','UPLOAD']){
    const {shown,notices}=setup(),before=state(),waiting=state({materials:[material('new','PROCESSING',{type,addedVia})]});
    notices.observe(before);notices.added(before,waiting);assert.deepEqual(shown,[]);
    const done=state({materials:[material('new','READY',{type,addedVia})]});notices.observe(done);notices.observe(done);notices.added(before,done);
    assert.deepEqual(shown,['新增完成']);
  }
});
test('synchronous additions notify once; old completed materials and duplicate library selections stay quiet',()=>{
  const {shown,notices}=setup(),before=state({materials:[material('existing')]});
  notices.observe(before);notices.added(before,before);assert.deepEqual(shown,[]);
  notices.added(before,state({materials:[...before.materials,material('new')]}));assert.deepEqual(shown,['新增完成']);
});
test('AI additions require the matching job success AND the resulting material to be ready',()=>{
  const {shown,notices}=setup(),job={id:'add',status:'QUEUED',materialId:'new'};
  notices.addition(state({generationAdditions:[job],materials:[material('original')]}),'add');
  notices.observe(state({generationAdditions:[{...job,status:'SUCCEEDED'}],materials:[material('new','PROCESSING')]}));assert.deepEqual(shown,[]);
  const done=state({generationAdditions:[{...job,status:'SUCCEEDED'}],materials:[material('new')]});notices.observe(done);notices.observe(done);
  assert.deepEqual(shown,['新增完成']);
});
test('单条结果：打开时不叠加提醒，收起后成功和失败都只通知一次，未确认不误报',()=>{
  for(const shownDialog of [true,false])for(const success of [true,false]){
    const shown=[], notices=createCreationActionNotices(o=>shown.push(o));
    const job={id:'new',productId:'product',type:'VIDEO',materialId:'added'};
    const snapshot=(status,items=[])=>state({products:[{qcProductId:'product'}],generationAdditions:[{...job,status}],materials:items});
    notices.observe(snapshot('UNCERTAIN'));
    notices.observe(snapshot('IMPORTING'));
    if(success)notices.observe(snapshot('SUCCEEDED',[material('added','READY',{productId:'other'})]));
    assert.equal(shown.length,0);
    const done=success?snapshot('SUCCEEDED',[material('added')]):snapshot('FAILED');
    notices.observe(done,shownDialog?'new':'');
    notices.observe(done);
    notices.observe(done);
    assert.equal(shown.length,shownDialog?0:1);
    if(!shownDialog){
      assert.equal(shown[0].type,success?'success':'error');
      assert.match(shown[0].message,success?/视频已生成/:/视频生成失败/);
    }
  }
});
test('failed or excluded additions never report success from an existing usable material',()=>{
  const {shown,notices}=setup();notices.addition(state({generationAdditions:[{id:'bad',status:'RUNNING'}],materials:[material('old')]}),'bad');
  notices.observe(state({generationAdditions:[{id:'bad',status:'FAILED'}],materials:[material('old')]}));assert.deepEqual(shown,[]);
  notices.added(state(),state({materials:[material('new','PROCESSING')]}));notices.observe(state({materials:[]}));assert.deepEqual(shown,[]);
});
test('regeneration waits for the new version, not the original, and does not wait for a version decision',()=>{
  const {shown,notices}=setup(),receipt={requestId:'revision',sourceId:'old',materialId:'new',status:'ACCEPTED'};
  notices.regenerated(state({materialRevision:receipt,materials:[material('old')]}));assert.deepEqual(shown,[]);
  notices.observe(state({materialRevision:receipt,materials:[material('old')],materialVersions:[{sourceId:'old',material:material('new','PROCESSING')}]}));assert.deepEqual(shown,[]);
  const done=state({materialRevision:receipt,materials:[material('old')],materialVersions:[{sourceId:'old',material:material('new'),decision:'PENDING'}]});notices.observe(done);notices.regenerated(done);
  assert.deepEqual(shown,['新版本已生成，请在原素材下查看']);
});
test('failed regeneration and receipts pointing to the original never report success',()=>{
  for(const receipt of [{requestId:'bad',sourceId:'old',materialId:'old',status:'ACCEPTED'},{requestId:'bad',sourceId:'old',materialId:'new',status:'FAILED'}]){
    const {shown,notices}=setup();notices.regenerated(state({materialRevision:receipt,materials:[material('old'),material('new')]}));
    assert.deepEqual(shown,receipt.status==='FAILED'?['重新生成失败，原素材已保留']:[]);
  }
});
test('重新生成：同步期间恢复跟踪；未收起时只在弹框展示，收起后只通知一次',()=>{
  for(const type of ['VIDEO','IMAGE','CAROUSEL'])for(const visible of ['old','', 'another'])for(const success of [true,false]){
    const {shown,notices}=setup();
    const draft={materials:[material('old','READY',{type})],materialRevision:{requestId:'rev',sourceId:'old',status:'SUCCEEDED',materialId:'new'}};
    notices.observe(state({...draft,generationStatus:'IMPORTING'}),undefined,visible);
    assert.deepEqual(shown,[]);
    const done=state({...draft,materialVersions:[{sourceId:'old',material:material('new',success?'READY':'FAILED',{type})}]});
    notices.observe(done,undefined,visible);
    notices.observe(done);
    assert.deepEqual(shown,visible==='old'?[]:[success?'新版本已生成，请在原素材下查看':'重新生成失败，原素材已保留']);
  }
});
test('manual and AI titles and product card titles use the same completion text',()=>{
  for(const kind of ['CUSTOM','CARD']){
    const {shown,notices}=setup(),pool={customTitles:[],cardTitles:[]},field=kind==='CARD'?'cardTitles':'customTitles';
    const before=state({titlePools:{product:pool}}),next=state({revision:2,titlePools:{product:{...pool,[field]:['新增商品标题']}}});
    notices.titleAdded(before,next,'product',kind,false);notices.titleAdded(before,next,'product',kind,false);assert.deepEqual(shown,['新增完成']);
    const receipt={requestId:'ai-'+kind,status:'PROCESSING',addition:true};notices.titleAdded(next,state({titleGeneration:receipt}),'product',kind,true);assert.equal(shown.length,1);
    notices.observe(state({titleGeneration:{...receipt,status:'SUCCEEDED'}}));assert.deepEqual(shown,['新增完成','新增完成']);
  }
});
test('title regeneration reports only a matching successful receipt; title deletions wait for saved pool changes',()=>{
  const {shown,notices}=setup(),before=state({titlePools:{product:{customTitles:['标题甲','标题乙'],cardTitles:[]}}});
  notices.titlesEdited(before,before,'product','CUSTOM');assert.deepEqual(shown,[]);
  notices.titlesEdited(before,state({revision:2,titlePools:{product:{customTitles:['标题甲'],cardTitles:[]}}}),'product','CUSTOM');
  notices.titleGenerated(state({titleGeneration:{requestId:'regen-title',status:'SENDING',addition:false}}));
  notices.observe(state({titleGeneration:{requestId:'regen-title',status:'SUCCEEDED',addition:false}}));assert.deepEqual(shown,['删除成功','素材生成成功']);
});
test('published plan deletions wait until the material actually disappears; failures are quiet',()=>{
  const {shown,notices}=setup();notices.deleted(state({materials:[material('old')],materialEdit:{status:'SENDING'}}),'old');assert.deepEqual(shown,[]);
  notices.observe(state({materials:[material('old')],materialEdit:{status:'UNCERTAIN'}}));assert.deepEqual(shown,[]);
  notices.observe(state({materialEdit:{status:'SUCCEEDED'}}));notices.observe(state({materialEdit:{status:'SUCCEEDED'}}));assert.deepEqual(shown,['删除成功']);
  notices.deleted(state({revision:3,materials:[material('kept')],materialEdit:{status:'FAILED'}}),'kept');notices.observe(state({revision:3,materials:[material('kept')]}));assert.equal(shown.length,1);
});
test('unfinished jobs resume across editor handoff without replaying historical successes or crossing plans',()=>{
  const {shown,notices}=setup(),job={id:'resume',materialId:'new',status:'IMPORTING'};
  notices.observe(state({generationAdditions:[{...job,status:'SUCCEEDED'}],materials:[material('new')]}));assert.deepEqual(shown,[]);
  notices.observe(state({generationAdditions:[job],materials:[material('new','PROCESSING')]}));
  notices.observe(state({planId:'other',generationAdditions:[{...job,status:'SUCCEEDED'}],materials:[material('new')]}));assert.deepEqual(shown,[]);
  const done=state({generationAdditions:[{...job,status:'SUCCEEDED'}],materials:[material('new')]});notices.observe(done);notices.observe(done);assert.deepEqual(shown,['新增完成']);
});
