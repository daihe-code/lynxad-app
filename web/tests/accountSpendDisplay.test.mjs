import assert from 'node:assert/strict';
import test from 'node:test';
import { formatAccountSpend } from '../src/pages/accounts/accountFormat.ts';

test('广告消耗为空时与明确的零一致，按人民币显示',()=>{
  for(const amount of [null,undefined,0,NaN]) assert.equal(formatAccountSpend(amount),'¥0.00');
});

test('广告消耗已有实际数值时保留金额与小数格式',()=>{
  assert.equal(formatAccountSpend(1286.3),'¥1,286.30');
  assert.equal(formatAccountSpend(0.01),'¥0.01');
});
