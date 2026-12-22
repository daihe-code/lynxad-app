<template>
  <AccountModal title="投放计划 · 只读查看" expanded :description="(account.account_name || '广告账户') + ' · ID ' + account.advertiser_id" @close="emit('close')">
    <p class="av4-muted">绑定成员：{{ bindingName }} · {{ fetchedAt ? '最近同步 '+time(fetchedAt) : '暂无今日同步记录' }}</p>
    <p class="av4-callout">仅展示已同步的业务信息。发布、调预算、启停和生成付费素材由绑定本人操作。</p>
    <p v-if="error" role="alert" class="av4-error">{{ error }} <button class="av4-link" @click="load">重试</button></p>
    <div v-else class="av4-table-scroll" :aria-busy="loading">
      <table class="av4-table">
        <thead><tr><th>计划名称 / ID</th><th>状态</th><th>日预算</th><th>今日消耗</th><th>创建时间</th></tr></thead>
        <tbody>
          <tr v-for="plan in plans" :key="plan.planId">
            <td>{{ plan.name }}<br><span class="av4-muted">{{ plan.qcPlanId || plan.planId }}</span></td>
            <td>{{ planStatusLabel(plan.status,plan.qcStatus) }}</td>
            <td>{{ amount(plan.budget) }}</td>
            <td>{{ amount(plan.todayCost) }}</td>
            <td>{{ plan.createdAt ? time(plan.createdAt) : '—' }}</td>
          </tr>
          <tr v-if="!plans.length"><td colspan="5" class="av4-empty">{{ loading ? '正在读取…' : '该账户暂无可查看的计划' }}</td></tr>
        </tbody>
      </table>
    </div>
    <template #footer>
      <el-pagination v-if="total>size" small :disabled="loading" :total="total" :page-size="size" v-model:current-page="page" layout="prev, pager, next" :pager-count="5" />
      <button class="btn-modal-ghost" @click="emit('close')">关闭</button>
    </template>
  </AccountModal>
</template>
<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';
import { accountPlans, type AccountPlan, type AccountBinding } from '@/features/tenant/workspaceApi';
import { requestFailure } from '@/api/apiErrors';
import { planStatusLabel } from '@/utils/labels';
import AccountModal from './AccountModal.vue';
import { time } from './accountFormat';

const props = defineProps<{ account: AccountBinding; bindingName: string }>();
const fetchedAt = ref<string | null>();
const yuan = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' });
const amount = (v?: number | null) => v == null ? '—' : yuan.format(v);
const emit = defineEmits<{ close: [] }>();
const page = ref(1), size = 20, total = ref(0);
const plans = ref<AccountPlan[]>([]), error = ref(''), loading = ref(false);
let controller: AbortController | undefined;
async function load() {
  controller?.abort();
  controller = new AbortController();
  const { signal } = controller;
  const accountId = props.account.id;
  loading.value = true;
  error.value = '';
  plans.value = [];
  fetchedAt.value = null;
  try {
    const result = await accountPlans(accountId, page.value, signal);
    if (signal.aborted) return;
    plans.value = result.records;
    fetchedAt.value = result.fetchedAt;
    total.value = result.total;
  } catch (e) {
    if (!signal.aborted) error.value = requestFailure(e).message;
  } finally {
    if (!signal.aborted) loading.value = false;
  }
}
watch(page, load, { immediate: true });
onUnmounted(() => controller?.abort());
</script>
<style scoped>
td:first-child { white-space: normal; overflow-wrap: anywhere; min-width: 160px; }
</style>
