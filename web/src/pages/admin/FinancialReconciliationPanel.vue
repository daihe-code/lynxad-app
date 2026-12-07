<template>
  <section class="reconciliation">
    <FinancialReconciliationRuns />
    <h3 class="cases-title">差异工单</h3>
    <div class="tools">
      <el-select v-model="status" clearable aria-label="工单状态" placeholder="全部状态" @change="search">
        <el-option label="待核对" value="OPEN" /><el-option label="已核对" value="REVIEWED" />
      </el-select>
      <el-select v-model="channel" clearable aria-label="渠道筛选" placeholder="全部渠道" @change="search">
        <el-option v-for="(label, key) in channels" :key="key" :label="label" :value="key" />
      </el-select>
      <el-input v-model="reference" clearable maxlength="64" aria-label="订单或流水编号" placeholder="订单、支付或退款单号" @keyup.enter="search" @clear="search" />
      <el-button @click="search">查询</el-button>
      <el-button type="primary" @click="showImport">导入流水对账</el-button>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-alert v-if="run" type="success" :closable="false" :title="runSummary" />
    <el-table v-loading="loading" :data="rows" row-key="id" empty-text="暂无符合条件的差异工单">
      <el-table-column label="渠道 / 账单日期" min-width="155">
        <template #default="{ row }">{{ channels[row.channel as FinanceChannel] }} · {{ row.kind === 'CAPTURE' ? '收款' : '退款' }}<small>{{ row.statementDay }}</small></template>
      </el-table-column>
      <el-table-column label="差异" min-width="200">
        <template #default="{ row }">{{ labels[row.issue] || row.issue }}<small>{{ row.reference }}</small></template>
      </el-table-column>
      <el-table-column label="最近发现" min-width="165">
        <template #default="{ row }">{{ time(row.lastSeen) }}</template>
      </el-table-column>
      <el-table-column label="状态" min-width="105">
        <template #default="{ row }">
          <el-tag :type="row.status === 'OPEN' ? 'warning' : 'info'">{{ row.status === 'OPEN' ? '待核对' : '已核对' }}</el-tag>
          <small v-if="row.resolution">{{ resolutions[row.resolution as FinanceResolution] }}</small>
        </template>
      </el-table-column>
      <el-table-column label="处理人" min-width="145">
        <template #default="{ row }">{{ handlerName(row.assigneeId) }}</template>
      </el-table-column>
      <el-table-column label="操作" min-width="90">
        <template #default="{ row }"><el-button link type="primary" @click="openCase(row)">查看工单</el-button></template>
      </el-table-column>
    </el-table>
    <el-pagination v-model:current-page="page" background layout="total, prev, pager, next" :total="total" :page-size="20" @current-change="load" />

    <el-dialog v-model="importOpen" title="导入渠道流水" width="min(640px, 94vw)" :close-on-click-modal="false">
      <el-form label-position="top" @submit.prevent="submit">
        <div class="tools">
          <el-form-item label="渠道"><el-select v-model="importChannel" aria-label="账单渠道">
            <el-option v-for="(label, key) in channels" :key="key" :label="label" :value="key" />
          </el-select></el-form-item>
          <el-form-item label="账单日期（北京时间）">
            <el-date-picker v-model="day" value-format="YYYY-MM-DD" :editable="false" aria-label="账单日期" />
          </el-form-item>
        </div>
        <el-form-item label="账单来源" required><el-input v-model.trim="source" maxlength="100" placeholder="渠道账单编号或文件名" /></el-form-item>
        <el-form-item label="标准化流水（JSON 数组）" required>
          <el-input v-model="statementText" type="textarea" :rows="6" :placeholder="example" aria-label="标准化流水" />
        </el-form-item>
        <el-checkbox v-model="completeCaptures">已核实本文件覆盖该渠道当日全部收款</el-checkbox>
        <el-alert v-if="importError" :title="importError" type="error" :closable="false" />
      </el-form>
      <template #footer><el-button :disabled="scanning" @click="importOpen = false">取消</el-button>
        <el-button type="primary" :loading="scanning" :disabled="!day || !source || !statementText.trim()" @click="submit">开始对账</el-button></template>
    </el-dialog>

    <el-dialog :model-value="!!selected" title="差异工单" width="min(650px, 94vw)"
      :close-on-click-modal="!caseBusy" :close-on-press-escape="!caseBusy" :show-close="!caseBusy" @close="selected = undefined">
      <template v-if="selected">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="差异">{{ labels[selected.issue] || selected.issue }}</el-descriptions-item>
          <el-descriptions-item label="账单来源">{{ selected.source }} · {{ selected.statementDay }}</el-descriptions-item>
          <el-descriptions-item label="工作空间 / 原订单">{{ selected.tenantId || '—' }} / {{ selected.orderId || '—' }}</el-descriptions-item>
          <el-descriptions-item label="支付单号">{{ selected.paymentId || '—' }}</el-descriptions-item>
          <el-descriptions-item label="处理人">{{ handlerName(selected.assigneeId) }} <small v-if="selected.assignedAt">{{ time(selected.assignedAt) }}</small></el-descriptions-item>
          <el-descriptions-item label="核对明细">
            <div v-for="(item, i) in evidence" :key="i">
              {{ item.detail }}
              <small>原交易号 {{ item.originalTradeNo || '—' }}<template v-if="item.refundReference"> · 退款流水号 {{ item.refundReference }}</template></small>
              <small v-if="item.statementAmountFen != null">渠道账单金额：{{ (item.statementAmountFen / 100).toFixed(2) }} 元</small>
              <small v-if="item.localStatus">本地状态：{{ item.localStatus }}</small>
              <small v-if="item.localTradeNo && item.localTradeNo !== item.originalTradeNo">本地交易号：{{ item.localTradeNo }}</small>
              <small v-if="item.localRefundReference && item.localRefundReference !== item.refundReference">本地退款流水号：{{ item.localRefundReference }}</small>
              <small v-if="item.comparedAmount1 != null || item.comparedAmount2 != null">
                对比值：{{ item.comparedAmount1 ?? '无记录' }} / {{ item.comparedAmount2 ?? '无记录' }}
                {{ selected.issue.startsWith('POINT') ? '积分' : '分' }}
              </small>
            </div>
          </el-descriptions-item>
          <el-descriptions-item v-if="selected.status === 'REVIEWED'" label="核对结论">
            {{ selected.resolution ? resolutions[selected.resolution] : '历史记录，仅有核对备注' }}
            <small v-if="selected.reviewNote">{{ selected.reviewNote }}</small>
            <small>{{ time(selected.reviewedAt) }}</small>
          </el-descriptions-item>
        </el-descriptions>
        <template v-if="canHandle">
          <el-form-item class="note" label="指派处理人">
            <div class="assignment">
              <el-select v-model="assignee" :loading="handlersLoading" :disabled="!!caseBusy" filterable aria-label="处理人" placeholder="选择平台管理员">
                <el-option v-for="handler in handlers" :key="handler.id" :label="handler.name" :value="handler.id" />
              </el-select>
              <el-button :disabled="!assignee || assignee === selected.assigneeId || !!caseBusy"
                :loading="caseBusy === 'assign'" @click="saveAssignment">保存指派</el-button>
            </div>
            <small v-if="handlersError">{{ handlersError }} <el-button link type="primary" @click="loadHandlers">重试</el-button></small>
          </el-form-item>
          <el-form-item label="核对结论" required>
            <el-select v-model="resolution" :disabled="!!caseBusy" aria-label="核对结论" placeholder="选择核对结论">
              <el-option v-for="(label, key) in resolutions" :key="key" :label="label" :value="key" />
            </el-select>
          </el-form-item>
          <el-form-item label="核对备注" required>
            <el-input v-model="note" type="textarea" maxlength="300" show-word-limit :disabled="!!caseBusy" aria-label="核对备注" />
          </el-form-item>
        </template>
        <el-alert v-if="reviewError" :title="reviewError" type="error" :closable="false" />
      </template>
      <template #footer><el-button :disabled="!!caseBusy" @click="selected = undefined">关闭</el-button>
        <el-button v-if="canHandle" type="primary" :loading="caseBusy === 'review'"
          :disabled="!resolution || note.trim().length < 2 || !!caseBusy" @click="saveReview">记录核对结论</el-button></template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { AdminApiError, adminSession, assignFinanceCase, getFinanceCase, getFinanceCases, getFinanceHandlers, reviewFinanceCase, scanFinanceStatement,
  type FinanceCase, type FinanceCaseStatus, type FinanceChannel, type FinanceHandler, type FinanceResolution, type FinanceRun } from '@/features/admin/adminApi';
import FinancialReconciliationRuns from './FinancialReconciliationRuns.vue';

const channels: Record<FinanceChannel, string> = { WECHAT: '微信支付', ALIPAY: '支付宝', MOCK: '模拟支付' };
const labels: Record<string, string> = {
  CAPTURE_NOT_RECORDED: '渠道收款未入账', LOCAL_CAPTURE_NOT_IN_STATEMENT: '本地收款未见于渠道账单',
  PAYMENT_IDENTITY_MISMATCH: '收款或退款单号不匹配', CAPTURE_AMOUNT_MISMATCH: '收款金额不一致',
  ORDER_NOT_FOUND: '原订单缺失', ORDER_NOT_PAID: '原订单未标记付款', ORDER_AMOUNT_MISMATCH: '订单应收与实收不一致',
  REFUND_NOT_RECORDED: '渠道退款未登记', REFUND_NOT_CONFIRMED: '本地退款尚未确认', REFUND_AMOUNT_MISMATCH: '退款金额不一致',
  REFUND_REFERENCE_MISMATCH: '退款流水号不一致', REFUND_WITH_FULFILLMENT: '退款与已履约记录并存',
  REFUND_CHANNEL_UNCONFIRMED: '渠道退款最终结果待确认',
  FULFILLMENT_MISSING: '订单履约缺失', POINTS_NOT_POSTED: '积分未入账',
  POINT_AMOUNT_MISMATCH: '积分入账数量不一致', POINT_BATCH_MISMATCH: '积分批次与流水不一致',
};
const resolutions: Record<FinanceResolution, string> = {
  NOT_A_DIFFERENCE: '差异不成立', CONFIRMED_RECORDED: '差异确认，记录留档', AFTER_SALES_REQUIRED: '需另走售后流程',
};
const example = '[{"kind":"CAPTURE","paymentId":"支付单号","originalTradeNo":"原渠道交易号","amountFen":9900}]';
const time = (v?: string) => v ? new Date(v).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) : '—';
const message = (e: unknown) => e instanceof Error ? e.message : '请求失败，请重试';
const status = ref<FinanceCaseStatus | ''>('OPEN'), channel = ref<FinanceChannel | ''>(), reference = ref('');
const page = ref(1), total = ref(0), rows = ref<FinanceCase[]>([]), loading = ref(false), error = ref('');
const run = ref<FinanceRun>(), importOpen = ref(false), scanning = ref(false), importError = ref('');
const importChannel = ref<FinanceChannel>('WECHAT'), day = ref(''), source = ref(''), statementText = ref(''), completeCaptures = ref(false);
const selected = ref<FinanceCase>(), note = ref(''), reviewError = ref('');
const caseBusy = ref<'assign' | 'review'>(), resolution = ref<FinanceResolution>(), assignee = ref<string>();
const handlers = ref<FinanceHandler[]>([]), handlersLoading = ref(false), handlersError = ref('');
const handlerName = (id?: string | null) => !id ? '未指派' : handlers.value.find(item => item.id === id)?.name ?? '已指派';
const canHandle = computed(() => selected.value?.status === 'OPEN' && !!adminSession.me
  && (!selected.value.assigneeId || selected.value.assigneeId === adminSession.me.id || adminSession.me.canManageAdmins));
const runSummary = computed(() => {
  const r = run.value;
  if (!r) return '';
  return `已核对收款 ${r.captures} 笔、退款 ${r.refunds} 笔；发现差异 ${r.issues} 项，新增工单 ${r.newCases} 条`
    + (r.limitedLegacyChecks ? `；${r.limitedLegacyChecks} 笔历史单仅核对可追溯记录` : '');
});
interface Evidence {
  detail: string; originalTradeNo?: string; refundReference?: string; localStatus?: string; localTradeNo?: string;
  localRefundReference?: string; statementAmountFen?: number; comparedAmount1?: number; comparedAmount2?: number;
}
const evidence = computed<Evidence[]>(() => {
  try { return selected.value ? JSON.parse(selected.value.evidence) : []; } catch { return []; }
});
let loadId = 0;
async function load() {
  const id = ++loadId;
  loading.value = true;
  error.value = '';
  try {
    const out = await getFinanceCases({ status: status.value || undefined,
      channel: channel.value || undefined, reference: reference.value.trim() || undefined, pageNum: page.value });
    if (id === loadId) { rows.value = out.records; total.value = out.total; }
  } catch (e) { if (id === loadId) error.value = message(e); }
  finally { if (id === loadId) loading.value = false; }
}
function search() { page.value = 1; void load(); }
function showImport() { importError.value = ''; importOpen.value = true; }
async function submit() {
  if (scanning.value || !day.value || !source.value) return;
  importError.value = '';
  let data: unknown;
  try { data = JSON.parse(statementText.value); } catch { importError.value = '流水必须是有效的 JSON 数组'; return; }
  if (!Array.isArray(data)) { importError.value = '流水必须是 JSON 数组'; return; }
  scanning.value = true;
  try {
    run.value = await scanFinanceStatement({ channel: importChannel.value, day: day.value, source: source.value,
      completeCaptures: completeCaptures.value, lines: data });
    importOpen.value = false;
    search();
  } catch (e) { importError.value = message(e); }
  finally { scanning.value = false; }
}
async function loadHandlers() {
  if (handlersLoading.value) return;
  handlersLoading.value = true; handlersError.value = '';
  try { handlers.value = await getFinanceHandlers(); }
  catch (e) { handlersError.value = message(e); }
  finally { handlersLoading.value = false; }
}
function openCase(item: FinanceCase) {
  selected.value = item; note.value = ''; resolution.value = undefined;
  assignee.value = item.assigneeId ?? undefined; reviewError.value = '';
}
async function mutateCase(action: 'assign' | 'review') {
  if (!selected.value || !canHandle.value || caseBusy.value) return;
  const item = selected.value;
  const handler = assignee.value, decision = resolution.value;
  if ((action === 'assign' && (!handler || handler === item.assigneeId))
    || (action === 'review' && (!decision || note.value.trim().length < 2))) return;
  caseBusy.value = action;
  reviewError.value = '';
  try {
    const updated = action === 'assign' && handler ? await assignFinanceCase(item, handler)
      : decision ? await reviewFinanceCase(item, decision, note.value.trim()) : item;
    if (selected.value?.id === item.id) {
      selected.value = updated;
      assignee.value = updated.assigneeId ?? undefined;
    }
    search();
  } catch (e) {
    reviewError.value = message(e);
    if (e instanceof AdminApiError && e.code === 409) {
      try {
        const latest = await getFinanceCase(item.id);
        if (selected.value?.id === item.id) {
          selected.value = latest; assignee.value = latest.assigneeId ?? undefined;
          if (latest.version !== item.version) resolution.value = undefined;
        }
        search();
      } catch { /* Keep the original conflict visible. */ }
      void loadHandlers();
    }
  } finally { caseBusy.value = undefined; }
}
const saveAssignment = () => mutateCase('assign');
const saveReview = () => mutateCase('review');
onMounted(() => { void load(); void loadHandlers(); });
</script>

<style scoped>
.reconciliation { display: grid; gap: 12px; }
.cases-title { margin: 12px 0 0; font-size: 16px; }
.tools { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.tools > .el-select { width: 145px; }
.tools > .el-input { width: min(240px, 100%); }
small { display: block; color: var(--el-text-color-secondary); overflow-wrap: anywhere; }
.note { margin-top: 16px; }
.assignment { display: flex; flex-wrap: wrap; gap: 8px; width: 100%; }
.assignment .el-select { width: min(250px, 100%); }
</style>
