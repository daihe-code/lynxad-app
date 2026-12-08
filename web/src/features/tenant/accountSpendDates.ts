export type SpendPreset = 'today'|'yesterday'|'week'|'month'|'custom';
export interface SpendRange { from: string; to: string }
export const shanghaiDay = (value: Date) => new Intl.DateTimeFormat('sv-SE', {
  timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',
}).format(value);
const shift = (day: string, offset: number) => {
  const date = new Date(day+'T00:00:00Z');
  date.setUTCDate(date.getUTCDate()+offset);
  return date.toISOString().slice(0,10);
};
export function spendRange(preset: Exclude<SpendPreset,'custom'>, now = new Date()): SpendRange {
  const today = shanghaiDay(now);
  if (preset==='yesterday') {const day=shift(today,-1);return {from:day,to:day};}
  return {from:shift(today,preset==='month'?-29:preset==='week'?-6:0),to:today};
}
export function validSpendRange({from,to}: SpendRange, today = shanghaiDay(new Date())) {
  const valid = (day:string) => /^\d{4}-\d{2}-\d{2}$/.test(day) && Number.isFinite(Date.parse(day))
    && new Date(day+'T00:00:00Z').toISOString().slice(0,10)===day;
  return valid(from)&&valid(to)&&from<=to&&to<=today&&Date.parse(to)-Date.parse(from)<180*86_400_000;
}
