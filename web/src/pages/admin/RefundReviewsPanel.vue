<template>
  <section class="reviews">
    <div class="tools">
      <el-select v-model="status" clearable aria-label="审批状态" placeholder="全部状态" @change="search">
        <el-option v-for="(label, key) in statuses" :key="key" :label="label" :value="key" />
      </el-select>
      <el-input v-model="orderFilter" clearable maxlength="36" aria-label="按原订单号筛选" placeholder="原订单号" @keyup.enter="search" @clear="search" />
      <el-button @click="search">查询</el-button>
      <el-button type="primary" @click="quoteOpen = true">试算退款</el-button>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-table v-loading="loading" :data="rows" row-key="id" empty-text="暂无退款审批记录">
      <el-table-column label="原订单 / 类型" min-width="245">
        <template #default="{ row }">{{ row.quote.basis.orderId }}<small>{{ row.quote.basis.kind === 'POINT_RECHARGE' ? '充值积分' : '年付提前终止' }}</small></template>
      </el-table-column>
      <el-table-column label="报价" min-width="95">
        <template #default="{ row }">{{ money(row.quote.basis.estimatedRefundFen) }}</template>
      </el-table-column>
      <el-table-column label="状态" min-width="140">
        <template #default="{ row }"><el-tag :type="row.status === 'PENDING' ? 'warning' : 'info'">{{ statuses[row.status as RefundReviewStatus] }}</el-tag></template>
      </el-table-column>
      <el-table-column label="提交时间" min-width="165"><template #default="{ row }">{{ date(row.requestedAt) }}</template></el-table-column>
      <el-table-column label="操作" min-width="96">
        <template #default="{ row }"><el-button link type="primary" @click="openReview(row)">查看审批</el-button></template>
      </el-table-column>
    </el-table>
    <el-pagination v-model:current-page="page" background layout="total, prev, pager, next" :total="total" :page-size="20" @current-change="load" />

    <el-dialog v-model="quoteOpen" title="退款报价" width="min(670px, 94vw)" :close-on-click-modal="false">
      <div class="tools">
        <el-input v-model.trim="order" maxlength="36" aria-label="原订单号" placeholder="填写原订单号" :disabled="submitting" @keyup.enter="lookup" />
        <el-button :loading="quoting" :disabled="submitting || !isOrder(order)" @click="lookup">计算报价</el-button>
      </div>
      <RefundQuoteDetails v-if="quote" class="space" :basis="quote.basis" />
      <el-form-item v-if="quote?.basis.eligibility === 'AVAILABLE'" class="space" label="提交备注">
        <el-input v-model="requestNote" type="textarea" maxlength="300" show-word-limit />
      </el-form-item>
      <el-alert v-if="quoteError" class="space" :title="quoteError" type="error" :closable="false" />
      <template #footer>
        <el-button :disabled="submitting" @click="quoteOpen = false">关闭</el-button>
        <el-button v-if="quote?.basis.eligibility === 'AVAILABLE'" type="primary" :disabled="requestNote.trim().length < 2" :loading="submitting" @click="submit">提交审批</el-button>
      </template>
    </el-dialog>

    <el-dialog :model-value="!!review" title="退款报价审批" width="min(670px, 94vw)" @close="review = undefined">
      <template v-if="review">
        <RefundQuoteDetails :basis="review.quote.basis" />
        <el-descriptions :column="1" border class="space">
          <el-descriptions-item label="审批状态">{{ statuses[review.status] }}</el-descriptions-item>
          <el-descriptions-item label="提交备注">{{ review.requestNote }}</el-descriptions-item>
          <el-descriptions-item v-if="review.decisionNote" label="审批备注">{{ review.decisionNote }} · {{ date(review.decidedAt) }}</el-descriptions-item>
        </el-descriptions>
        <el-form-item v-if="canDecide" class="space" label="审批备注">
          <el-input v-model="decisionNote" type="textarea" maxlength="300" show-word-limit />
        </el-form-item>
        <p v-else-if="review.status === 'PENDING'" class="muted">待另一位平台管理员复核。</p>
        <el-alert v-if="decisionError" :title="decisionError" type="error" :closable="false" />
      </template>
      <template #footer>
        <el-button @click="review = undefined">关闭</el-button>
        <el-button v-if="canDecide" :disabled="deciding || decisionNote.trim().length < 2" @click="decide('REJECT')">驳回</el-button>
        <el-button v-if="canDecide" type="primary" :loading="deciding" :disabled="decisionNote.trim().length < 2" @click="decide('APPROVE')">通过报价（不退款）</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { adminSession, decideRefundReview, getRefundQuote, getRefundReviews, submitRefundReview,
  type RefundQuote, type RefundReview, type RefundReviewStatus } from '@/features/admin/adminApi';
import RefundQuoteDetails from './RefundQuoteDetails.vue';
const statuses = { PENDING: '待审批', APPROVED: '已通过报价，未退款', REJECTED: '已驳回', STALE: '需重新报价' };
const money = (fen: number) => `¥${(fen / 100).toFixed(2)}`;
const date = (v?: string) => v ? new Date(v).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) : '—';
const message = (e: unknown) => e instanceof Error ? e.message : '请求失败，请重试';
const isOrder = (id: string) => /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(id);
const orderFilter = ref(''), status = ref<RefundReviewStatus | ''>('');
const page = ref(1), total = ref(0), rows = ref<RefundReview[]>([]), loading = ref(false), error = ref('');
const quoteOpen = ref(false), quote = ref<RefundQuote>(), order = ref(''), quoteError = ref(''), quoting = ref(false);
const submitting = ref(false), requestNote = ref(''), requestId = ref('');
const review = ref<RefundReview>(), decisionNote = ref(''), decisionError = ref(''), deciding = ref(false);
const canDecide = computed(() => review.value?.status === 'PENDING' && !!adminSession.me && review.value.requestedBy !== adminSession.me.id);
let listRequest = 0;
async function load() {
  const n = ++listRequest;
  error.value = '';
  const id = orderFilter.value.trim();
  if (id && !isOrder(id)) { rows.value = []; total.value = 0; loading.value = false; error.value = '请填写完整的原订单号'; return; }
  loading.value = true;
  try {
    const result = await getRefundReviews({ status: status.value || undefined, orderId: id || undefined, pageNum: page.value });
    if (n === listRequest) { rows.value = result.records; total.value = result.total; }
  } catch (e) { if (n === listRequest) error.value = message(e); }
  finally { if (n === listRequest) loading.value = false; }
}
function search() { page.value = 1; void load(); }
watch(order, () => { quote.value = undefined; quoteError.value = ''; requestId.value = ''; requestNote.value = ''; });
async function lookup() {
  if (quoting.value || submitting.value || !isOrder(order.value)) return;
  const id = order.value;
  quoteError.value = '';
  quoting.value = true;
  try {
    const found = await getRefundQuote(id);
    if (id === order.value) {
      if (quote.value?.fingerprint !== found.fingerprint) requestId.value = crypto.randomUUID();
      quote.value = found;
    }
  } catch (e) { if (id === order.value) { quote.value = undefined; quoteError.value = message(e); } }
  finally { quoting.value = false; }
}
async function submit() {
  const q = quote.value;
  if (!q || quoting.value || submitting.value || !requestId.value || q.basis.eligibility !== 'AVAILABLE') return;
  submitting.value = true;
  quoteError.value = '';
  try {
    const item = await submitRefundReview({ requestId: requestId.value, orderId: q.basis.orderId, fingerprint: q.fingerprint, note: requestNote.value.trim() });
    quoteOpen.value = false;
    quote.value = undefined;
    order.value = '';
    search();
    openReview(item);
  } catch (e) { quoteError.value = message(e); }
  finally { submitting.value = false; }
}
function openReview(item: RefundReview) { review.value = item; decisionNote.value = ''; decisionError.value = ''; }
async function decide(result: 'APPROVE' | 'REJECT') {
  if (!review.value || !canDecide.value || deciding.value) return;
  const id = review.value.id;
  deciding.value = true;
  decisionError.value = '';
  try {
    const updated = await decideRefundReview(id, result, decisionNote.value.trim());
    if (review.value?.id === id) review.value = updated;
    search();
  } catch (e) { if (review.value?.id === id) decisionError.value = message(e); }
  finally { deciding.value = false; }
}
onMounted(load);
</script>

<style scoped>
.reviews { display: grid; gap: 12px; }
.tools { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.tools > .el-select { width: 160px; }
.tools > .el-input { width: min(290px, 100%); }
.space { margin-top: 14px; }
small, .muted { display: block; color: var(--el-text-color-secondary); }
</style>
