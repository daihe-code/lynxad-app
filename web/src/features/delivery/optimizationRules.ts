import type { OptimizationRules } from './optimizationApi';

const lifecycleHolds = new Set(['AUTHORIZATION_REQUIRED', 'SERVICE_EXPIRED', 'WRITE_REVIEW_REQUIRED', 'REVISION_REQUIRED', 'PLAN_ENDED', 'TRANSFER_REVIEW', 'TRANSFER_INACTIVE']);
export const isOptimizationConfigHold = (reason?: string | null) => !!reason && !lifecycleHolds.has(reason);

export function activeOptimizationRuleSection(sectionTops: readonly (number | undefined)[], scrollTop: number, scrollHeight: number, clientHeight: number) {
  // A short last section may never cross the usual activation line, even at the bottom.
  const atBottom = scrollHeight > clientHeight && scrollTop > 0 && scrollHeight - clientHeight - scrollTop <= 2;
  let active = 0;
  sectionTops.forEach((top, index) => {
    if (top !== undefined && (atBottom || top <= 65)) active = index;
  });
  return active;
}
export function optimizationRuleScrollTarget(sectionTop: number, areaTop: number, scrollTop: number, scrollHeight: number, clientHeight: number) {
  return Math.max(0, Math.min(sectionTop - areaTop + scrollTop - 8, scrollHeight - clientHeight));
}

export const defaultOptimizationRules = (roi?: number | null, budget?: number | null): OptimizationRules => ({
  roiFloor: roi && roi > 0 ? roi : 4,
  spendReminder: budget && budget > 0 ? budget : 400,
  spendProtection: budget && budget > 0 ? Math.round(budget * 120) / 100 : 480,
  protectionAction: 'CONFIRM', runawayMinutes: 5, runawaySpend: 100, runawayAction: 'CONFIRM', maxAddition: 100, dailyAddition: 200,
});
export function validateOptimizationRules(rules: OptimizationRules) {
  const errors: Partial<Record<keyof OptimizationRules, string>> = {};
  for (const key of ['roiFloor', 'spendReminder', 'spendProtection', 'maxAddition', 'dailyAddition'] as const) {
    const value = rules[key], max = key === 'roiFloor' ? 100 : 999999999.99;
    if (value == null || !Number.isFinite(Number(value)) || Number(value) < .01 || Number(value) > max || !/^\d+(\.\d{1,2})?$/.test(String(value)))
      errors[key] = key === 'roiFloor' ? '请输入0.01–100，最多两位小数' : '请输入0.01–999,999,999.99，最多两位小数';
  }
  const cents = (value: number) => {
    const [integer, fraction = ''] = String(value).split('.');
    return Number(integer + fraction.padEnd(2, '0'));
  };
  if (!errors.spendProtection && !errors.spendReminder && cents(rules.spendProtection) < cents(rules.spendReminder)) errors.spendProtection = '保护金额不能低于提醒金额';
  if (!errors.dailyAddition && !errors.maxAddition && cents(rules.dailyAddition) < cents(rules.maxAddition)) errors.dailyAddition = '每日累计金额不能低于单次金额';
  const minutes = String(rules.runawayMinutes ?? '');
  if (!minutes.trim()) errors.runawayMinutes = '请输入观察时长';
  else if (!Number.isInteger(Number(minutes)) || Number(minutes) < 1 || Number(minutes) > 60) errors.runawayMinutes = '请输入 1–60 的整数';
  const spend = String(rules.runawaySpend ?? '');
  if (!spend.trim()) errors.runawaySpend = '请输入消耗金额';
  else if (!/^\d+(\.\d{1,2})?$/.test(spend)) errors.runawaySpend = '请输入有效金额，最多两位小数';
  else if (Number(spend) < .01 || Number(spend) > 999999999.99) errors.runawaySpend = '金额须在 0.01–999,999,999.99 元之间';
  if (!['CONFIRM', 'AUTO_PAUSE'].includes(rules.protectionAction)) errors.protectionAction = '请选择处理方式';
  if (!['CONFIRM', 'AUTO_PAUSE'].includes(rules.runawayAction)) errors.runawayAction = '请选择跑飞处理方式';
  return errors;
}
export const numericOptimizationRules = (rules: OptimizationRules): OptimizationRules => ({
  roiFloor: Number(rules.roiFloor), spendReminder: Number(rules.spendReminder), spendProtection: Number(rules.spendProtection),
  protectionAction: rules.protectionAction, runawayMinutes: Number(rules.runawayMinutes), runawaySpend: Number(rules.runawaySpend),
  runawayAction: rules.runawayAction ?? 'CONFIRM',
  maxAddition: Number(rules.maxAddition), dailyAddition: Number(rules.dailyAddition),
});
