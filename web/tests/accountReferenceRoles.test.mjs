import assert from 'node:assert/strict';
import test from 'node:test';
import { accountNavigationForRole } from '../src/features/tenant/accountNavigation.ts';
import { spendRange,validSpendRange } from '../src/features/tenant/accountSpendDates.ts';

const side=role=>accountNavigationForRole(role).filter(item=>item.sidebar).map(item=>item.key);

test('个人侧栏保留广告账户、订阅、安全与账户概览',()=>{
  assert.deepEqual(side('OWNER'),['workspace','billing','oauth','security']);
  for(const entry of ['recharge','info','logs','workspace-tools']) {
    const routes=accountNavigationForRole('OWNER');
    assert.ok(routes.some(item=>item.key===entry&&!item.sidebar));
  }
  assert.ok(!side('FINANCE').includes('oauth'));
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
