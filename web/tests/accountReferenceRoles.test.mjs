import assert from 'node:assert/strict';
import test from 'node:test';
import { accountNavigationForRole,teamMemberActions } from '../src/features/tenant/accountNavigation.ts';
import { spendRange,validSpendRange } from '../src/features/tenant/accountSpendDates.ts';

const side=(role,team=true)=>accountNavigationForRole(role,undefined,team).filter(item=>item.sidebar).map(item=>item.key);

test('个人版和团队三角色采用各自侧栏，且不删除原有充值、企业和日志路由',()=>{
  assert.deepEqual(side('OWNER',false),['workspace','billing','oauth','security']);
  assert.deepEqual(side('OWNER'),['workspace','billing','oauth','team','security']);
  assert.deepEqual(side('ADMIN'),['workspace','benefits','oauth','team','security']);
  assert.deepEqual(side('MEMBER'),['workspace','benefits','oauth','security']);
  assert.equal(accountNavigationForRole('MEMBER').find(item=>item.key==='oauth')?.label,'我的广告账户');
  for(const entry of ['recharge','info','logs','workspace-tools']) {
    const routes=accountNavigationForRole('OWNER');
    assert.ok(routes.some(item=>item.key===entry&&!item.sidebar));
  }
  assert.ok(!side('FINANCE').includes('oauth'));
});

test('成员操作按钮与服务端角色边界一致，管理员不能改角色或操作其他管理员',()=>{
  assert.deepEqual(teamMemberActions('OWNER','ADMIN',false),{manageable:true,changeRole:true,transfer:true});
  assert.deepEqual(teamMemberActions('ADMIN','MEMBER',false),{manageable:true,changeRole:false,transfer:false});
  for(const [viewer,subject,mine] of [['ADMIN','ADMIN',false],['ADMIN','OWNER',false],['OWNER','OWNER',true],['MEMBER','MEMBER',false]]) {
    assert.deepEqual(teamMemberActions(viewer,subject,mine),{manageable:false,changeRole:false,transfer:false});
  }
});

test('消耗预设以北京时间为准，区间包含首尾并拒绝未来或无效日期',()=>{
  const now=new Date('2026-12-07T16:05:00Z');
  assert.deepEqual(spendRange('today',now),{from:'2026-12-08',to:'2026-12-08'});
  assert.deepEqual(spendRange('yesterday',now),{from:'2026-12-07',to:'2026-12-07'});
  assert.deepEqual(spendRange('week',now),{from:'2026-12-02',to:'2026-12-08'});
  assert.deepEqual(spendRange('month',now),{from:'2026-11-09',to:'2026-12-08'});
  assert.equal(validSpendRange({from:'2026-02-30',to:'2026-03-01'},'2026-12-08'),false);
  assert.equal(validSpendRange({from:'2026-12-01',to:'2026-12-09'},'2026-12-08'),false);
  assert.equal(validSpendRange({from:'2026-01-01',to:'2026-12-08'},'2026-12-08'),false);
});
