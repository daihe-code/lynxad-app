<template>
  <section class="rule-summary" :aria-label="title">
    <div class="title"><h3>{{ title }}</h3><span v-if="note">{{ version ? '规则 V' + version + ' · ' : '' }}{{ note }}</span></div>
    <p v-if="description">{{ description }}</p>
    <div class="rules">
      <dl><dt>目标净成交ROI</dt><dd>≥ {{ rules.roiFloor.toFixed(2) }}</dd></dl>
      <dl><dt>当天消耗提醒</dt><dd>{{ money(rules.spendReminder) }}</dd></dl>
      <dl><dt>消耗保护</dt><dd>{{ money(rules.spendProtection) }}</dd></dl>
      <dl><dt>达到保护金额</dt><dd>{{ rules.protectionAction === 'AUTO_PAUSE' ? '允许自动暂停本计划' : '暂停须逐次确认' }}</dd></dl>
      <dl><dt>跑飞拦截</dt><dd>近{{ rules.runawayMinutes }}分钟消耗 ≥ {{ money(rules.runawaySpend) }} 且净成交 ROI 低于目标，{{ rules.runawayAction === 'AUTO_PAUSE' ? '核实后自动暂停本计划' : '暂停须确认' }}</dd></dl>
      <dl><dt>单次追加上限</dt><dd>{{ money(rules.maxAddition) }}</dd></dl>
      <dl><dt>当日累计追加上限</dt><dd>{{ money(rules.dailyAddition) }}</dd></dl>
    </div>
  </section>
</template>
<script setup lang="ts">
import type { OptimizationRules } from '@/features/delivery/optimizationApi';
defineProps<{ rules: OptimizationRules; title: string; version?: number; note?: string; description?: string }>();
const money = (value: number) => '¥' + value.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
</script>
<style scoped>
.rule-summary{background:linear-gradient(110deg,#f8f8ff,#f2f2ff)}
.title{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:6px}
h3{margin:0;font-size:16px}
.title span{color:#5243e9;background:#e9e5ff;font-size:12px;font-weight:600;padding:3px 10px;border-radius:16px}
p{font-size:13px;line-height:1.5;margin:4px 0 0;color:#535c84}
.rules{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));margin-top:9px;gap:1px;border:1px solid #e3e4fa;background:#e3e4fa;overflow:hidden;border-radius:6px}
dl{display:grid;grid-template-columns:42% 1fr;align-items:center;background:white;min-width:0;margin:0;padding:6px 12px;font-size:14px;line-height:1.5}
dt{font-weight:600}dd{margin:0}dl:last-child{grid-column:1/-1;grid-template-columns:calc(21% - 5px) 1fr}
@media(min-width:691px) and (max-height:1000px){
  p{font-size:13px;margin:2px 0}
  .rules{margin-top:5px}
  dl{padding:5px 10px}
}
@media(max-width:610px){.rules{grid-template-columns:1fr}dl:last-child{grid-template-columns:42% 1fr}}
</style>
