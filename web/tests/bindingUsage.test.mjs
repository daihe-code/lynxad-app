import { test } from 'node:test';
import assert from 'node:assert/strict';
import { attributionTime, bindingPeriodFingerprint, bindingUsageLabel } from '../src/features/delivery/bindingUsage.ts';

const current = { bindingId: 'next', startedAt: '2026-12-02T02:30:00Z', endedAt: null, live: true, known: true };
const historic = { bindingId: 'previous', startedAt: '2026-11-01T00:00:00Z', endedAt: '2026-12-01T02:30:00Z', live: false, known: true };

test('导出区分未同步和真实零，交接当天只标记已同步部分', () => {
  assert.equal(bindingUsageLabel(null, current, '2026-12-02', '2026-12-03'), '未同步');
  assert.equal(bindingUsageLabel(0, current, '2026-12-03', '2026-12-03'), '已同步');
  assert.equal(bindingUsageLabel(0, current, '2026-12-02', '2026-12-02'), '仅已同步部分');
  assert.equal(bindingUsageLabel(120, historic, '2026-11-30', '2026-12-03'), '仅已同步部分');
  assert.match(attributionTime(current.startedAt), /10:30:00/);
});

test('导出分页期间绑定归属变化时不混合快照', () => {
  assert.equal(bindingPeriodFingerprint({ next: current, previous: historic }), bindingPeriodFingerprint({ previous: historic, next: current }));
  assert.notEqual(bindingPeriodFingerprint({ next: current }), bindingPeriodFingerprint({ next: { ...current, endedAt: '2026-12-03T12:05:00Z' } }));
});
