import { test } from 'node:test';
import assert from 'node:assert/strict';
import { billTime, defaultBillDates, paymentBillCsv } from '../src/features/billing/paymentBillFormat.ts';

test('账单日期和默认查询月使用北京时间，而非浏览器时区', () => {
  const boundary = '2026-04-30T16:00:00Z';
  assert.match(billTime(boundary), /^2026-05-01.*00:00:00/);
  assert.deepEqual(defaultBillDates(new Date(boundary)), { from: '2026-05-01', to: '2026-05-01' });
});

test('账单 CSV 待支付的实付留空，退款中不当成已退款', () => {
  const row = { id:'test', title:'积分充值', project:'POINT_RECHARGE', status:'PENDING_PAY',
    method:null, at:'2026-05-01T04:30:00Z', paymentTime:false, dueFen:1230, paidFen:null, refundedFen:0, refundPendingFen:0 };
  const [,pending,inReview] = paymentBillCsv([row,{ ...row,status:'REFUND_PENDING',paidFen:1230,refundPendingFen:600,paymentTime:true }]);
  assert.deepEqual(pending.slice(5,9), ['12.30','','0.00','0.00']);
  assert.equal(pending[3], '创建时间');
  assert.equal(inReview[3], '支付时间');
  assert.deepEqual(inReview.slice(5,9), ['12.30','12.30','0.00','6.00']);
});
