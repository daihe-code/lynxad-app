<template>
  <section class="rule-summary" aria-label="盯盘规则摘要">
    <div v-if="!hideHeading" class="title"><h3>{{ title }}<template v-if="version"> · v{{ version }}</template></h3><span v-if="note">{{ note }}</span></div>
    <div class="rules">
      <dl><dt>目标ROI保护</dt><dd>净成交ROI ≥ {{ number(rules.roiFloor) }}</dd></dl>
      <dl><dt>消耗保护</dt><dd>提醒 {{ money(rules.spendReminder) }}，保护 {{ money(rules.spendProtection) }}；{{ rules.protectionAction === 'AUTO_PAUSE' ? '允许暂停本计划' : '暂停须逐次确认' }}。跑飞提醒：最近 {{ rules.runawayMinutes }} 分钟消耗 {{ money(rules.runawaySpend) }}，暂停须确认。</dd></dl>
      <dl><dt>增长机会洞察</dt><dd>单次最多 {{ money(rules.maxAddition) }}，当日累计最多 {{ money(rules.dailyAddition) }}。</dd></dl>
    </div>
    <small>盯盘规则不修改千川日预算或ROI目标。</small>
  </section>
</template>
<script setup lang="ts">
import type { OptimizationRules } from '@/features/delivery/optimizationApi';
defineProps<{ rules: OptimizationRules; title: string; version?: number; note?: string; hideHeading?: boolean }>();
const number = (value: number) => value.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
const money = (value: number) => `¥${number(value)}`;
</script>
<style scoped>
.title{display:flex;flex-wrap:wrap;gap:5px 10px;align-items:baseline}
h3{margin:0 0 6px;font-size:14px}
.title span{background:var(--el-fill-color-light);color:var(--el-text-color-secondary);font-size:11px;padding:2px 6px;border-radius:4px}
.rules{display:grid;grid-template-columns:1fr 2.3fr 1.3fr;gap:6px}
dl{min-width:0;margin:0;border:1px solid var(--el-border-color-lighter);background:var(--el-fill-color-lighter);padding:6px 8px;border-radius:5px;font-size:12px;line-height:1.45}
dt{font-weight:600}dd{margin:2px 0 0}
small{display:block;margin-top:5px;color:var(--el-text-color-secondary)}
@media(max-width:550px){.rules{grid-template-columns:1fr}}
</style>
