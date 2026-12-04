import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {quoteNeedsRefresh,preparePublishQuote} from '../src/features/delivery/creationQuoteReview.ts';
const now=Date.now();
const state=()=>({planId:'p',accountId:'a',awemeId:'w',smartBidType:'CONSERVATIVE',budget:300,revision:5,
  publishStatus:'NONE',packageVersion:2,products:[{qcProductId:'123'}],recommendations:{accountId:'a',awemeId:'w',productIds:['123'],fetchedAt:new Date(now).toISOString(),budget:{estimate_trans_cost_list:[{budget:300,estimate_roi:2}]}}});
const stale=()=>{const s=state();s.recommendations.fetchedAt=new Date(now-300001).toISOString();return s;};
test('仅在使用对应档位的预估时检查绑定与新鲜度，不增加用户预算',()=>{
 const s=state();assert.equal(quoteNeedsRefresh(s,'300',now),false);assert.equal(quoteNeedsRefresh(s,'300.00',now),false);assert.equal(quoteNeedsRefresh(s,'301',now+900000),false);
 for(const mutate of [s=>s.recommendations.accountId='b',s=>s.recommendations.awemeId='other',s=>s.recommendations.productIds=['456'],s=>delete s.recommendations.fetchedAt,s=>s.recommendations.fetchedAt=new Date(now-300001).toISOString(),s=>s.recommendations.fetchedAt=new Date(now+90000).toISOString()]){const s=state();mutate(s);assert.equal(quoteNeedsRefresh(s,'300',now),true);}
 const before=JSON.stringify(s);quoteNeedsRefresh(s,'300',now+900000);assert.equal(JSON.stringify(s),before);
});
test('点击发布时刷新一次，预估值相同或变化都不需要弹窗，仍使用原预算',async()=>{
 for(const expectedRoi of [2,3]){
  const before=stale();const updated=state();updated.revision++;
  updated.recommendations.budget.estimate_trans_cost_list[0].estimate_roi=expectedRoi;
  let refreshes=0;
  const result=await preparePublishQuote(before,async()=>{refreshes++;return updated;});
  assert.equal(refreshes,1);assert.equal(result,updated);assert.equal(result.budget,before.budget);
  assert.equal(before.recommendations.budget.estimate_trans_cost_list[0].estimate_roi,2);
 }
});
test('新鲜预估和手填非报价预算不额外刷新，但平台要求更新时会刷新一次',async()=>{
 const manual=stale();manual.budget=301;
 const controlled=stale();controlled.smartBidType='CUSTOM';
 for(const s of [state(),manual,controlled])assert.equal(await preparePublishQuote(s,()=>assert.fail('unnecessary refresh')),s);
 const retry=state();retry.publishStatus='FAILED';retry.publishRecovery='REFRESH_ESTIMATE';
 const refreshed={...retry,revision:6};assert.equal(await preparePublishQuote(retry,async()=>refreshed),refreshed);
});
test('刷新期间草稿被更改或报价刷新失败时，不继续提交',async()=>{
 for(const patch of [{planId:'other'},{products:[{qcProductId:'456'}]},{budget:301},{roi2Goal:3},
     {accountId:'b'},{packageVersion:3},{publishStatus:'QUEUED'}]){
  await assert.rejects(preparePublishQuote(stale(),async()=>({...state(),...patch})),/投放设置或素材已更新/);
 }
 for(const patch of [{budgetError:'暂不可用'},{budgetFromCache:true},{budgetStatus:'AUTH_REQUIRED'},{budgetCode:429}]){
  const updated=state();Object.assign(updated.recommendations,patch);
  await assert.rejects(preparePublishQuote(stale(),async()=>updated),/平台预估暂未更新/);
 }
 await assert.rejects(preparePublishQuote(stale(),async()=>stale()),/平台预估暂未更新/);
 await assert.rejects(preparePublishQuote(stale(),async()=>{throw Error('平台连接失败');}),/平台连接失败/);
});
test('投放页在一次显式发布中先准备预估再提交，不再弹出预估确认',()=>{
 const source=readFileSync(new URL('../src/pages/campaigns/Create.vue',import.meta.url),'utf8');
 assert.doesNotMatch(source,/核对最新平台预估|已核对，返回素材|reviewedQuote/);
 const publish=source.slice(source.indexOf('async function publish()'),source.indexOf('function cancel()'));
 assert.match(publish,/await preparePublishQuote\b[\s\S]*await api\.creationPublish\(s,key\)/);
 assert.match(publish,/state\.value!==previous[\s\S]*await api\.creationPublish/);
 assert.match(publish,/保存商品与素材修改/);
});
