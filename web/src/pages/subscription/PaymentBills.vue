<template>
  <InvoicePanel v-model="view" />
  <section v-show="view==='payment'" class="acct-card subscription-bills" aria-labelledby="subscription-bills-heading">
    <div class="subscription-bills__head">
      <h2 id="subscription-bills-heading" class="acct-card__t">支付账单</h2>
      <div class="bill-actions"><button class="link-act" type="button" :aria-expanded="filtersOpen" aria-controls="payment-bill-filters" @click="filtersOpen=!filtersOpen">{{ filtersOpen?'收起筛选':'筛选' }}</button>
      <button class="obtn subscription-bills__export" type="button" :disabled="exporting || loading || !!failure || dirty || !result?.totals.count" @click="download">
        <AccountIcon name="download" />{{ exporting ? '导出中…' : '导出账单' }}
      </button></div>
    </div>
    <form v-show="filtersOpen" id="payment-bill-filters" class="bill-filters" aria-label="筛选支付账单" @submit.prevent="search">
      <label>项目<select v-model="form.project"><option value="">全部项目</option><option v-for="(name,key) in billProjects" :key="key" :value="key">{{ name }}</option></select></label>
      <label>状态<select v-model="form.status"><option value="">全部状态</option><option v-for="(name,key) in billStatuses" :key="key" :value="key">{{ name }}</option></select></label>
      <label>开始日期<input v-model="form.from" type="date" /></label>
      <label>结束日期<input v-model="form.to" type="date" /></label>
      <label>搜索<input v-model="form.search" type="search" maxlength="100" placeholder="订单号 / 项目" /></label>
      <button class="obtn" type="submit" :disabled="loading">查询</button>
      <button class="obtn" type="button" @click="reset">重置</button>
    </form>
    <p v-if="filterError" class="account-error" role="alert">{{ filterError }}</p>
    <p v-if="loading" class="acct-hint" role="status">正在加载账单…</p>
    <p v-else-if="failure" class="account-error" role="alert">{{ failure }} <button class="link-act" @click="read(page)">重试</button></p>
    <template v-else-if="result">
      <p v-if="filtersOpen || result.totals.refundedFen || result.totals.refundPendingFen" class="acct-hint bill-totals">{{ result.totals.count }} 笔 · 实付 {{ money(result.totals.paidFen) }} · 已退款 {{ money(result.totals.refundedFen) }} · 净支付 {{ money(result.totals.netFen) }}<span v-if="result.totals.refundPendingFen"> · 退款中 {{ money(result.totals.refundPendingFen) }}</span></p>
      <div v-if="result.items.length" class="subscription-bills__table" tabindex="0" role="region" aria-label="账单记录表">
        <table class="btable">
          <thead><tr><th scope="col">日期</th><th scope="col">套餐 / 项目</th><th scope="col">实付金额</th><th scope="col">状态</th><th scope="col">操作</th></tr></thead>
          <tbody><tr v-for="row in result.items" :key="row.id">
            <td class="account-nowrap">{{ billTime(row.at) }}<span v-if="filtersOpen" class="btable__note">{{ row.paymentTime ? '支付' : '创建' }}</span></td>
            <td>{{ row.title }}<span v-if="filtersOpen" class="btable__note">{{ row.id }}</span></td>
            <td>{{ money(row.paidFen) }}<span v-if="row.status==='PENDING_PAY' || row.status==='CANCEL_PENDING'" class="btable__note">应付 {{ money(row.dueFen) }}</span><span v-if="row.refundedFen" class="btable__note">已退款 {{ money(row.refundedFen) }}</span></td>
            <td><span class="bstat" :class="row.status === 'PAID' ? 'bstat--paid' : 'bstat--pending'">{{ billStatuses[row.status] }}</span></td>
            <td><div class="bill-actions">
              <button class="link-act" type="button" @click="emit('detail',row.id)">查看详情</button>
              <button v-if="row.status==='CANCEL_PENDING'" type="button" class="obtn" @click="openCheckout(row,true)">查看取消进度</button>
              <template v-else-if="row.status==='PENDING_PAY'">
                <button type="button" class="obtn" @click="openCheckout(row,false)">继续付款</button>
                <button type="button" class="obtn" @click="openCheckout(row,true)">取消订单</button>
              </template>
            </div></td>
          </tr></tbody>
        </table>
      </div>
      <p v-else class="nodata">没有符合条件的支付账单</p>
      <div v-if="result.totals.count > result.pageSize" class="bill-pages">
        <button class="obtn" :disabled="page <= 1 || dirty" @click="read(page-1)">上一页</button>
        <span>{{ page }} / {{ Math.ceil(result.totals.count / result.pageSize) }}</span>
        <button class="obtn" :disabled="page * result.pageSize >= result.totals.count || dirty" @click="read(page+1)">下一页</button>
      </div>
    </template>
    <UnifiedCheckout v-if="selected" :key="selected.id" :existing-id="selected.id" :existing-title="selected.title"
      :cancel-only="cancelOnly" @close="selected=undefined" @ordered="emit('ordered',$event)" @terminal="orderTerminal" />
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { exportPaymentBills, listPaymentBills, type BillFilters, type BillPage, type BillProject, type BillStatus, type PaymentBill } from '@/features/billing/paymentBillsApi';
import type { OrderView } from '@/features/billing/billingApi';
import { billProjects, billStatuses, billTime, billYuan, defaultBillDates, paymentBillCsv } from '@/features/billing/paymentBillFormat';
import { formatPlanPrice } from '@/features/billing/subscriptionPresentation';
import AccountIcon from '@/pages/accounts/AccountIcon.vue';
import { csvDownload } from '@/pages/accounts/accountFormat';
import UnifiedCheckout from './UnifiedCheckout.vue';

const props=defineProps<{refreshKey?:number}>();
const emit=defineEmits<{ordered:[order:OrderView];terminal:[order:OrderView];detail:[orderId:string]}>();
import InvoicePanel from './InvoicePanel.vue';
const view=ref('payment');
const filtersOpen=ref(true);
const selected=ref<PaymentBill>(),cancelOnly=ref(false);
const user=useUserStore();
const defaults=() => ({ project: '' as BillProject | '', status: '' as BillStatus | '', search: '', ...defaultBillDates() });
const form=reactive(defaults());
const draft=(): BillFilters => ({ project: form.project || undefined, status: form.status || undefined, from: form.from || undefined,
  to: form.to || undefined, search: form.search.trim() || undefined });
const applied=ref(draft());
const dirty=computed(() => JSON.stringify(applied.value)!==JSON.stringify(draft()));
const result=ref<BillPage>(),page=ref(1),loading=ref(true),exporting=ref(false),failure=ref(''),filterError=ref('');
const principal=() => [user.me?.tenantId,user.me?.userId,user.me?.memberRole].join('/');
let request: AbortController | undefined;
const lifetime=new AbortController();
const money=(fen?: number | null) => fen != null && billYuan(fen) ? formatPlanPrice(fen) : '—';

async function read(next: number) {
  request?.abort();
  const current=new AbortController();request=current;
  const scope=principal();
  loading.value=true;failure.value='';page.value=next;
  try {
    const response=await listPaymentBills(applied.value,next,current.signal);
    if(!current.signal.aborted&&scope===principal())result.value=response;
  } catch (error) {
    if(!current.signal.aborted&&scope===principal()){result.value=undefined;failure.value=requestFailure(error).message;}
  } finally {
    if(request===current)loading.value=false;
  }
}
function search() {
  filterError.value='';
  if(form.from&&form.to&&form.from>form.to){filterError.value='开始日期不能晚于结束日期';return;}
  applied.value=draft();void read(1);
}
function reset(){Object.assign(form,defaults());search();}
function openCheckout(row:PaymentBill,cancel:boolean){cancelOnly.value=cancel;selected.value=row;}
function orderTerminal(order:OrderView){emit('terminal',order);}
async function download() {
  if(dirty.value||exporting.value||!result.value?.totals.count)return;
  const filters=applied.value,scope=principal();
  exporting.value=true;
  try {
    const rows=await exportPaymentBills(filters,lifetime.signal);
    if(lifetime.signal.aborted||scope!==principal()||filters!==applied.value||dirty.value)return;
    if(rows.length)csvDownload('支付账单.csv',paymentBillCsv(rows));
    else ElMessage.info('没有可导出的支付账单');
  } catch(error) {
    if(!lifetime.signal.aborted&&scope===principal())ElMessage.error(requestFailure(error).message);
  } finally {exporting.value=false;}
}
onMounted(()=>{void read(1);});
watch(()=>props.refreshKey,()=>{void read(page.value);});
onBeforeUnmount(()=>{request?.abort();lifetime.abort();});
</script>

<style scoped>
.subscription-bills__head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 9px; margin-bottom: 18px; }
.subscription-bills__head h2 { font-size: 16px; }
.subscription-bills__export { display: inline-flex; align-items: center; gap: 4px; }
.subscription-bills__export svg { width: 13px; height: 13px; }
.subscription-bills__table { overflow-x: auto; }
.subscription-bills__table .btable { min-width: 560px; color: var(--av4-muted); }
.subscription-bills__table .btable :is(th,td) { padding: 11px 10px; border-bottom: 1px solid var(--av4-line); font-size: 11px; }
.subscription-bills__table .btable th { background: var(--av4-soft); color: var(--av4-muted); }
.subscription-bills__table .btable .bstat--paid { color: var(--av4-ok); background: transparent; padding: 0; }
.bill-filters,.bill-pages {display:flex;flex-wrap:wrap;align-items:end;gap:12px;margin:12px 0}
.bill-filters label {display:grid;gap:4px}
.bill-filters input,.bill-filters select {min-height:34px;padding:4px 8px;border:1px solid var(--el-border-color);border-radius:6px;background:var(--el-bg-color);color:var(--el-text-color-primary)}
.bill-pages {justify-content:end;align-items:center}
.bill-totals {margin:12px 0}
.bill-actions {display:flex;flex-wrap:wrap;gap:6px}
</style>
