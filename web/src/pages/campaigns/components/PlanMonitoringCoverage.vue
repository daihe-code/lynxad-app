<template>
  <div class="coverage">
    <table>
      <caption class="sr-only">实际巡检覆盖范围和数据时间</caption>
      <thead><tr><th scope="col">检查内容</th><th scope="col">最新结果</th><th scope="col">最近成功检查</th></tr></thead>
      <tbody>
        <tr v-for="check in checks" :key="check.code">
          <th scope="row">{{ check.scope }}</th>
          <td>{{ check.result }}
            <small v-if="check.dataAsOf">数据截至 {{ format(check.dataAsOf) }}</small>
            <small v-if="check.fetchedAt">报表读取 {{ format(check.fetchedAt) }}</small>
          </td>
          <td>{{ format(check.lastSuccessAt) }}</td>
        </tr>
      </tbody>
    </table>
  </div>
</template>
<script setup lang="ts">
import type { MonitoringCoverage } from '@/features/delivery/optimizationApi';
defineProps<{ checks: MonitoringCoverage[] }>();
const format = (value?: string | null) => value ? new Date(value).toLocaleString('zh-CN', {
  timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
}) : '—';
</script>
<style scoped>
.coverage{border:1px solid var(--el-border-color-lighter);border-radius:7px;overflow:hidden}
table{width:100%;border-collapse:collapse;text-align:left;font-size:13px;line-height:1.5;overflow-wrap:anywhere}
thead{background:var(--el-fill-color-light)}
th,td{padding:5px 8px;vertical-align:top;border-bottom:1px solid var(--el-border-color-lighter)}
tr:last-child td,tr:last-child th{border-bottom:0}
thead th{border-bottom:1px solid var(--el-border-color-lighter)!important}
th:first-child{width:23%} td:last-child{width:22%;color:var(--el-text-color-secondary)}
small{display:block;color:var(--el-text-color-secondary)}
.sr-only{position:absolute;width:1px;height:1px;clip-path:inset(50%);overflow:hidden}
@media(max-width:550px){th,td{padding:5px;font-size:12px}}
</style>
