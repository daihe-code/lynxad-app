<template>
  <el-descriptions :column="1" border>
    <el-descriptions-item label="订单 / 工作空间">{{ basis.orderId }} / {{ basis.tenantId }}</el-descriptions-item>
    <el-descriptions-item label="原支付单">{{ basis.paymentId || '—' }}</el-descriptions-item>
    <el-descriptions-item label="原单实付 / 已退款">{{ money(basis.originalPaidFen) }} / {{ money(basis.locallyRefundedFen) }}</el-descriptions-item>
    <el-descriptions-item v-if="basis.contract" label="合同 / 原月付成交价">
      {{ basis.contract.planCode }} · {{ basis.contract.termsVersion }} · {{ money(basis.contract.lockedMonthFen) }}
    </el-descriptions-item>
    <el-descriptions-item v-if="basis.contract" label="服务月份与费用">
      已开始 {{ basis.contract.startedMonths }} 个月，按原合同计 {{ money(basis.contract.startedServiceFen) }}<br>
      当前服务月结束：{{ localTime(basis.contract.currentServiceMonthEndsAt) }}
    </el-descriptions-item>
    <el-descriptions-item v-if="basis.batch" label="原积分批次">{{ basis.batch.batchId }}</el-descriptions-item>
    <el-descriptions-item v-if="basis.batch" label="原发放 / 可退款 / 暂占">
      {{ basis.batch.issuedPoints }} / {{ basis.batch.eligiblePoints }} / {{ basis.batch.heldPoints }} 积分
    </el-descriptions-item>
    <el-descriptions-item label="预计可退">
      <strong v-if="basis.eligibility !== 'MANUAL_REVIEW'">{{ money(basis.estimatedRefundFen) }}</strong>
      <span v-if="basis.reason" :class="{ reason: basis.eligibility !== 'MANUAL_REVIEW' }">{{ basis.reason }}</span>
    </el-descriptions-item>
  </el-descriptions>
</template>

<script setup lang="ts">
import type { RefundQuote } from '@/features/admin/adminApi';
defineProps<{ basis: RefundQuote['basis'] }>();
const money = (fen?: number) => fen == null ? '—' : `¥${(fen / 100).toFixed(2)}`;
const localTime = (date: string) => new Date(date).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false });
</script>

<style scoped>.reason { margin-left: 8px; color: var(--el-text-color-secondary); }</style>
