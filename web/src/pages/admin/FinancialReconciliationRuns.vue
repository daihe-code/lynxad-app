<template>
  <section class="run-panel" aria-labelledby="finance-runs-title">
    <header class="run-header">
      <h3 id="finance-runs-title">每日渠道对账 <small>近 7 天及最近补拉 · 北京时间</small></h3>
      <div class="run-actions">
        <el-tag v-if="overview && !overview.enabled" type="info">自动拉取未启用</el-tag>
        <el-button :loading="loading" @click="load">刷新记录</el-button>
      </div>
    </header>
    <el-form v-if="overview?.enabled" inline class="run-actions" @submit.prevent="pull">
      <el-form-item label="渠道"><el-select v-model="channel" aria-label="补拉渠道" style="width:125px">
        <el-option label="微信支付" value="WECHAT" /><el-option label="支付宝" value="ALIPAY" />
      </el-select></el-form-item>
      <el-form-item label="账单日"><el-date-picker v-model="day" type="date" value-format="YYYY-MM-DD" aria-label="账单日期" /></el-form-item>
      <el-form-item><el-button native-type="submit" :disabled="!day" :loading="pulling">补拉账单</el-button></el-form-item>
      <small v-if="requestStatus" role="status">{{ requestStatus }}</small>
    </el-form>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-table v-loading="loading" :data="[...(overview?.historical ?? []),...(overview?.rows ?? [])]" :row-key="rowKey" max-height="348"
      :empty-text="error ? '无法读取运行记录' : '暂无运行记录'">
      <el-table-column label="账单日期" prop="day" min-width="116" />
      <el-table-column label="渠道" min-width="92">
        <template #default="{ row }">{{ row.channel === 'WECHAT' ? '微信支付' : '支付宝' }}</template>
      </el-table-column>
      <el-table-column label="运行状态" min-width="153">
        <template #default="{ row }">
          <el-tag :type="tag(row)">{{ statusLabel(row) }}</el-tag>
          <small v-if="row.attempts">{{ row.attempts }} 次尝试</small>
        </template>
      </el-table-column>
      <el-table-column label="核对结果 / 失败原因" min-width="225">
        <template #default="{ row }">
          <template v-if="row.status === 'CHECKED'">
            收款 {{ row.captures ?? '—' }} · 退款 {{ row.refunds ?? '—' }}
            <small>发现差异 {{ row.issues ?? '—' }} · 新增工单 {{ row.newCases ?? '—' }}</small>
          </template>
          <template v-else-if="row.status === 'RETRY_PENDING' || row.status === 'UNAVAILABLE'">
            {{ row.failureReason ? failures[row.failureReason as FinanceRunFailure] : '未记录具体原因' }}
          </template>
          <template v-else>—</template>
        </template>
      </el-table-column>
      <el-table-column label="最近更新 / 下次尝试" min-width="205">
        <template #default="{ row }">
          {{ time(row.updatedAt) }}
          <small v-if="row.nextAttemptAt">{{ row.status === 'WAITING' ? '预计开始' : '重试不早于' }} {{ time(row.nextAttemptAt) }}</small>
          <small v-else-if="row.status === 'RETRY_PENDING'">等待任务调度</small>
        </template>
      </el-table-column>
    </el-table>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { getFinanceRuns, pullFinanceStatement, type FinanceChannelRun, type FinanceRunFailure, type FinanceRunOverview } from '@/features/admin/adminApi';

const overview = ref<FinanceRunOverview>();
const loading = ref(false), error = ref('');
const channel=ref<FinanceChannelRun['channel']>('WECHAT'),day=ref(''),pulling=ref(false),requestStatus=ref('');
const labels = {
  WAITING: '未到拉取时间', NOT_STARTED: '未开始', DISABLED: '未启用', REQUESTED: '补拉排队中', RUNNING: '核对中',
  RETRY_PENDING: '待重试', UNAVAILABLE: '未完成', CHECKED: '已对账',
};
const failures: Record<FinanceRunFailure, string> = {
  BILL_NOT_READY: '渠道暂未提供账单', CHANNEL_ACCESS: '渠道配置或权限不可用', CHANNEL_UNAVAILABLE: '渠道返回不可用',
  DOWNLOAD_FAILED: '账单下载失败', INVALID_STATEMENT: '账单格式或完整性无法核实', CHECK_FAILED: '对账未能完成',
};
const statusLabel = (row: FinanceChannelRun) => row.status === 'CHECKED' && row.issues != null
  ? row.issues === 0 ? '已对账 · 无差异' : '已对账 · 发现差异' : labels[row.status];
const tag = (row: FinanceChannelRun) => row.status === 'CHECKED'
  ? row.issues === 0 ? 'success' : 'warning' : row.status === 'UNAVAILABLE' ? 'danger' : row.status === 'RETRY_PENDING' ? 'warning' : 'info';
const rowKey = (row: FinanceChannelRun) => row.day + row.channel;
const time = (value?: string | null) => value ? new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) : '—';
async function load() {
  if (loading.value) return;
  loading.value = true; error.value = '';
  try { overview.value = await getFinanceRuns(); }
  catch (failure) { error.value = failure instanceof Error ? failure.message : '无法读取运行记录，请重试'; }
  finally { loading.value = false; }
}
async function pull(){
  if(!day.value||pulling.value)return;
  pulling.value=true;error.value='';requestStatus.value='';
  try{
    const result=await pullFinanceStatement(channel.value,day.value);
    requestStatus.value=`${result.day} · ${labels[result.status]}`;
    await load();
  }catch(failure){error.value=failure instanceof Error?failure.message:'暂无法提交补拉';}
  finally{pulling.value=false;}
}
onMounted(load);
</script>

<style scoped>
.run-panel { display: grid; gap: 8px; }
.run-header, .run-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.run-header { justify-content: space-between; }
.run-header h3 { margin: 0; font-size: 16px; }
.run-header h3 small { display: inline; margin-left: 6px; font-weight: 400; }
small { display: block; color: var(--el-text-color-secondary); }
</style>
