import assert from 'node:assert/strict';
import test from 'node:test';
import { formatAccountSpend } from '../src/pages/accounts/accountFormat.ts';

test('only a confirmed zero is displayed as zero spend', () => {
  for (const amount of [null,undefined,NaN,Infinity]) assert.equal(formatAccountSpend(amount),'—');
  assert.equal(formatAccountSpend(0),'¥0.00');
});

test('广告消耗已有实际数值时保留金额与小数格式',()=>{
  assert.equal(formatAccountSpend(1286.3),'¥1,286.30');
  assert.equal(formatAccountSpend(0.01),'¥0.01');
});
