import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pointTasksCsv } from '../src/features/billing/pointTaskReportFormat.ts';

test('积分导出分别保留北京时间的提交和入账日期，不用其他时间替代', () => {
  const row={taskKey:'test',name:'测试任务',actor:'本人',types:['VIDEO','CAROUSEL'],status:'COMPLETED',basis:'POSTED',
    submittedAt:'2026-04-30T15:59:00Z',postedAt:'2026-04-30T16:01:00Z',reportAt:'2026-04-30T16:01:00Z',used:'65.125',held:'0',returned:'0'};
  const [,data,unknown]=pointTasksCsv([row,{...row,basis:'UNKNOWN',reportAt:undefined,postedAt:undefined}]);
  assert.equal(data[7],'视频、图文');
  assert.equal(data[9],'入账时间');
  assert.match(data[11],/^2026-04-30.*23:59:00/);
  assert.match(data[12],/^2026-05-01.*00:01:00/);
  assert.equal(data[13],'65.125');
  assert.equal(unknown[9],'时间未记录');
  assert.equal(unknown[10],'');
  assert.equal(unknown[12],'');
});
