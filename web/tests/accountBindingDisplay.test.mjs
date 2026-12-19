import assert from 'node:assert/strict';
import test from 'node:test';
import { accountPath,canStopAccount,matchingAccounts,serviceState } from '../src/features/tenant/accountBindingDisplay.ts';

const first={status:'ACTIVE',authorization_status:'ACTIVE',account_name:'Store',advertiser_id:'1890000000056235120',account_role:'ADVERTISER'};
const other={...first,advertiser_id:'1890000000056235121',account_name:'潮流鞋店',account_role:'AGENT'};
test('长广告 ID 不按数字比较，账户类型与名称、绑定人可以组合过滤',()=>{
  const rows=[first,other],holder=b=>b===first?'自己':'小张';
  assert.deepEqual(matchingAccounts(rows,other.advertiser_id,'',holder),[other]);
  assert.deepEqual(matchingAccounts(rows,' 小张 ','代理投放',holder),[other]);
  assert.deepEqual(matchingAccounts(rows,'小张','直投',holder),[]);
  assert.deepEqual(matchingAccounts(rows,'store','',holder),[first]);
  assert.equal(accountPath({...first,account_role:null}),'巨量千川');
});
test('停服、过期和交接均不显示服务中',()=>{
  assert.equal(serviceState(first),'服务中');
  for(const change of [{grant_expired:1},{authorization_status:'INVALID'},{status:'MEMBER_SUSPENDED'},{status:'HANDOFF_PENDING'},{status:'RELEASING'}])
    assert.notEqual(serviceState({...first,...change}),'服务中');
});
test('管理员没有对等或向上停服权限',()=>{
  for(const actor of ['MEMBER','ADMIN','OWNER']){
    assert.equal(canStopAccount(actor,'OWNER'),false);
    assert.equal(canStopAccount(actor,'ADMIN'),actor==='OWNER');
    assert.equal(canStopAccount(actor,'MEMBER'),actor!=='MEMBER');
    assert.equal(canStopAccount(actor,undefined),false);
  }
});
