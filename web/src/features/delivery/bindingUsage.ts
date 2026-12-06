import type { BindingStatisticsPeriod } from './deliveryApi';

export function bindingUsageLabel(cost: number | null | undefined, period: BindingStatisticsPeriod | undefined,
  start: string, end: string, incomplete = false): string {
  if (cost == null) return '未同步';
  if (incomplete) return '仅已同步部分';
  if (!period) return '已同步';
  const from = Date.parse(`${start}T00:00:00+08:00`), until = Date.parse(`${end}T00:00:00+08:00`) + 86400000;
  if (!period.known || !period.live ||
    (period.startedAt && Date.parse(period.startedAt) > from) ||
    (period.endedAt && Date.parse(period.endedAt) < until)) return '仅已同步部分';
  return '已同步';
}

const beijingTime = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit',
  day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' });
export function attributionTime(value: string | null | undefined): string {
  const timestamp = Date.parse(value ?? '');
  return Number.isFinite(timestamp) ? beijingTime.format(timestamp) : '';
}

export function bindingPeriodFingerprint(periods: Record<string, BindingStatisticsPeriod> = {}): string {
  return JSON.stringify(Object.keys(periods).sort().map(id => {
    const p = periods[id]!;
    return [id, p.startedAt, p.endedAt, p.live, p.known];
  }));
}
