<template>
  <section class="payment-result" :class="{'payment-result--embedded':embeddedOrderId}" :aria-labelledby="titleId">
    <component :is="embeddedOrderId?'h3':'h1'" :id="titleId">{{ title }}</component>
    <p v-if="order">{{ recharge ? '积分充值' : '套餐订单' }} · {{ amount }}</p>
    <p v-if="embeddedOrderId && order">订单号：{{ order.orderId }}</p>
    <p v-if="state === 'pending'" role="status">{{ order?.cancellationRequested ? '系统将自动核对，已付款订单不会取消。请勿继续付款。' : '支付结果待确认，可稍后查询此订单。' }}</p>
    <p v-if="contractMessage" role="status">{{ contractMessage }}</p>
    <p v-if="cancellation" role="status">{{ cancellationLabels[cancellation.status] }}</p>
    <p v-if="contract?.fulfilledTeamId">团队「{{ contract.newTeamName }}」已开通，套餐和积分已归入新团队。</p>
    <ul v-if="afterSales?.cases.length" class="case-list" aria-label="售后进度">
      <li v-for="item in afterSales.cases" :key="item.paymentId">
        <span>{{ caseKind(item.kind) }} · {{ yen(item.amountFen) }} · {{ caseStatus(item.status) }}</span>
        <small v-if="item.refundId">退款单号：{{ item.refundId }}</small>
        <el-button v-if="item.canRequestRefund" link type="primary" :disabled="working" @click="requestRefund(item)">申请原路退款</el-button>
      </li>
    </ul>
    <section v-if="reconciliation.length" class="reconciliation" aria-labelledby="order-reconciliation-title">
      <h2 id="order-reconciliation-title">财务核对进度</h2>
      <ul class="case-list">
        <li v-for="ticket in reconciliation" :key="ticket.id">
          {{ reconCategories[ticket.category] }} · {{ ticket.status === 'OPEN' ? '待财务核对' : '已记录核对结果' }}
          <small>{{ ticket.reviewedAt ? '核对于' : '发现于' }} {{ date(ticket.reviewedAt ?? ticket.openedAt) }}</small>
        </li>
      </ul>
    </section>
    <p v-if="reconciliationUnavailable" role="status">暂时无法读取财务核对进度。</p>
    <OrderSupportPanel v-if="detailView && order && order.orderId === orderId"
      :key="order.orderId" :order-id="order.orderId" :paid="order.status === 'PAID'" />
    <p v-if="actionError" role="alert">{{ actionError }}</p>
    <p v-if="state === 'error'" role="alert">暂时无法核对支付结果，请重试。</p>
    <div class="payment-actions">
      <el-button v-if="contract?.fulfilledTeamId" type="primary" :loading="working" @click="enterTeam">进入新团队</el-button>
      <el-button v-if="state !== 'invalid'" type="primary"
        :loading="state === 'checking' || working" @click="checkOriginal">核对原订单</el-button>
      <router-link v-if="!embeddedOrderId" :to="returnPath">
        {{ recharge ? '返回积分充值' : '返回套餐页面' }}
      </router-link>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessageBox } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { checkOrderPayment, isBillingOrderId, paymentAfterSales, reconcileOriginalPayment, requestOriginalRefund,
  type OrderView, type PaymentAfterSales, type PaymentCase } from '@/features/billing/billingApi';
import { getBillOrder, getOrderReconciliation, type ReconciliationTicket } from '@/features/billing/paymentBillsApi';
import { getContractOrder,getScheduledCancellation,refreshContracts,type ContractQuote,type ScheduledCancellation } from '@/features/billing/contractApi';
import { date } from '@/pages/accounts/accountFormat';
import { pointRechargePath } from '@/features/tenant/accountNavigation';
import { switchWorkspace } from '@/features/tenant/workspaceApi';
import { useUserStore } from '@/stores/user';
import OrderSupportPanel from './OrderSupportPanel.vue';

const route = useRoute(), router = useRouter(), user = useUserStore();
const props=defineProps<{embeddedOrderId?:string}>();
const titleId=useId();
const orderId=computed(()=>props.embeddedOrderId ?? route.query.order);
const detailView=computed(()=>!!props.embeddedOrderId || route.query.detail==='1');
const order = ref<OrderView>();
const afterSales = ref<PaymentAfterSales>();
const reconciliation = ref<ReconciliationTicket[]>([]);
const reconciliationUnavailable = ref(false);
const reconCategories: Record<ReconciliationTicket['category'],string> = {
  PAYMENT: '收款核对', REFUND: '退款核对', FULFILLMENT: '权益开通核对', POINTS: '积分入账核对',
};
const working = ref(false);
const actionError = ref('');
const contract=ref<ContractQuote>();
const cancellation=ref<ScheduledCancellation>();
const cancellationLabels: Record<ScheduledCancellation['status'],string> = {
  PENDING:'下期方案已停止开通，原单退款待审批。',
  APPROVED:'原单退款已通过审批，待平台另行发起。',
  REJECTED:'原单退款申请未通过，原预约未恢复开通；如有疑问请联系平台。',
  STALE:'原单退款依据需重新核对，原预约未恢复开通。',
  REFUND_PROCESSING:'已进入原路退款流程，等待渠道结果。',
  REFUND_REVIEW:'原退款单结果待核对，请勿重复提交。',
  REFUNDED:'下期方案已撤销，退款已原路退回。',
};
const contractMessage=computed(()=>{
  if (afterSales.value?.cases.length) return '';
  switch(contract.value?.status){
    case 'PAYMENT_RECORDED':return '款项已确认，权益正在开通，请勿重复付款。';
    case 'REVIEW_REQUIRED':return '款项已确认，原订单待核对，请勿重复付款。';
    case 'BLOCKED_CAPACITY':return '现有资源超过目标方案容量，调整后再开通。';
    case 'SCHEDULED':return `下期方案已预约，${date(contract.value.startsAt)}生效，当前权益不变。`;
    default:return '';
  }
});
const state = ref<'checking' | 'pending' | 'paid' | 'closed' | 'error' | 'invalid'>('checking');
const retryToken = ref(0);
const retry = () => retryToken.value++;
const recharge = computed(() => order.value ? order.value.type === 'POINT_RECHARGE' : route.query.kind === 'recharge');
const returnPath = computed(() => recharge.value ? pointRechargePath : '/subscription');
const amount = computed(() => order.value ? `¥${order.value.payableYuan.toLocaleString('zh-CN', { minimumFractionDigits: 2 })}` : '');
const title = computed(() => state.value === 'paid' && afterSales.value?.fulfillment === 'REFUNDED' ? '已原路退款' :
  state.value === 'paid' && afterSales.value?.fulfillment === 'CANCEL_REQUESTED' ? '下期方案停止开通' :
  state.value === 'paid' && afterSales.value?.fulfillment.startsWith('REFUND_') ? '原订单退款中' :
  state.value === 'paid' && ['RECORDED','REVIEW'].includes(afterSales.value?.fulfillment || '') ? '已付款，权益待处理' : ({
  checking: '正在核对支付结果…', pending: order.value?.cancellationRequested ? '取消处理中' : '等待支付确认', paid: recharge.value ? '充值成功' : '支付成功',
  closed: '订单已关闭', error: '支付结果待查询', invalid: '未找到要查询的订单',
}[state.value]));
const yen = (fen: number) => `¥${(fen / 100).toLocaleString('zh-CN', { minimumFractionDigits: 2 })}`;
const caseKinds: Record<string, string> = { DUPLICATE: '重复付款', LATE_CLOSED: '关单后收到付款',
  UNFULFILLED: '付款后履约', HISTORICAL_REVIEW: '历史支付待人工核对' };
const caseStatuses: Record<string, string> = { RECORDED: '已收款，正在补履约', REVIEW: '待核对，请勿重复付款',
  FULFILLED: '已履约', SCHEDULED: '已预约生效', REFUND_QUEUED: '已申请，等待退款',
  REFUND_PROCESSING: '等待渠道确认退款', REFUNDED: '已原路退款', REFUND_REVIEW: '退款待人工核对',
  CANCEL_REQUESTED:'下期方案停止开通'
};
const caseKind = (kind: string) => caseKinds[kind] || '支付售后';
const caseStatus = (status: string) => caseStatuses[status] || '处理中';

async function enterTeam() {
  const team=contract.value?.fulfilledTeamId;
  if(!team||working.value)return;
  working.value=true;actionError.value='';
  try {
    const session=await switchWorkspace(team);
    localStorage.setItem('lynx.token',session.token);
    window.location.assign('/subscription');
  } catch(error) {
    actionError.value=requestFailure(error).message;
    working.value=false;
  }
}

async function checkOriginal() {
  const id = orderId.value;
  if (!isBillingOrderId(id) || working.value) return;
  working.value = true;
  actionError.value = '';
  try {
    if (detailView.value && order.value?.status !== 'PAID') await checkOrderPayment(id);
    if (orderId.value !== id) return;
    const result = await reconcileOriginalPayment(id);
    if (orderId.value === id) { afterSales.value = result; retry(); }
  } catch (error) {
    if (orderId.value === id) actionError.value = requestFailure(error).message;
  } finally { working.value = false; }
}

async function requestRefund(item: PaymentCase) {
  const id = orderId.value;
  if (!isBillingOrderId(id) || working.value || !item.canRequestRefund) return;
  working.value = true;
  actionError.value = '';
  try {
    await ElMessageBox.confirm(`将 ${yen(item.amountFen)} 原路退回。确认后，该笔付款不再补开权益。`,
      '申请原路退款', { confirmButtonText: '申请退款', cancelButtonText: '取消' });
    if (orderId.value !== id) return;
    const result = await requestOriginalRefund(id,item.paymentId);
    if (orderId.value === id) { afterSales.value = result; retry(); }
  } catch (error) {
    if (error !== 'cancel' && error !== 'close' && orderId.value === id) actionError.value = requestFailure(error).message;
  } finally { working.value = false; }
}

watch([orderId, detailView, retryToken], ([id, detail], previous, onCleanup) => {
  if (id !== previous?.[0]) order.value = undefined;
  if (id !== previous?.[0]) contract.value=undefined;
  if (id !== previous?.[0]) cancellation.value=undefined;
  if (id !== previous?.[0] || detail !== previous?.[1]) {
    reconciliation.value=[]; reconciliationUnavailable.value=false;
  }
  if (id !== previous?.[0]) { afterSales.value=undefined; actionError.value=''; }
  if (!isBillingOrderId(id)) {
    state.value = 'invalid';
    return;
  }
  const controller = new AbortController();
  const { signal } = controller;
  let timer: ReturnType<typeof setTimeout> | undefined;
  onCleanup(() => { controller.abort(); clearTimeout(timer); });
  state.value = 'checking';

  if (detail) {
    void getOrderReconciliation(id,signal).then(tickets => {
      if (!signal.aborted) { reconciliation.value=tickets; reconciliationUnavailable.value=false; }
    }).catch(() => { if (!signal.aborted) reconciliationUnavailable.value=true; });
  }

  async function refresh(orderId: string, attempts: number) {
    try {
      const result = await (detail ? getBillOrder(orderId, signal) : checkOrderPayment(orderId, signal));
      const cases = await paymentAfterSales(orderId, signal);
      if (signal.aborted) return;
      order.value = result;
      afterSales.value = cases;
      if (result.status === 'PAID') {
        if(!recharge.value&&/^(?:P[0-3]|E[1-3])$/.test(result.planCode)){
          if(!detail&&!cases.cases.length)await refreshContracts().catch(()=>{});
          if(signal.aborted)return;
          if(contract.value?.status==='CANCEL_REQUESTED'||contract.value?.status==='REFUNDED'){
            const progress=await getScheduledCancellation(orderId,signal).catch(()=>null);
            if(signal.aborted)return;
            cancellation.value=progress??undefined;
          }
          contract.value=await getContractOrder(orderId,signal).then(v=>v??undefined).catch(()=>undefined);
          if(signal.aborted)return;
        }
        if (detail || cases.cases.length) {
          state.value = 'paid';
          if (attempts > 1 && cases.cases.some(item => ['RECORDED','REFUND_QUEUED','REFUND_PROCESSING'].includes(item.status))) {
            timer = setTimeout(() => void refresh(orderId, attempts - 1), 4000);
          }
          return;
        }
        if(!recharge.value&&/^(?:P[0-3]|E[1-3])$/.test(result.planCode)
            && (!contract.value||contract.value.newTeamName||contract.value.status!=='FULFILLED')){state.value='paid';return;}
        const failure = await router.replace(returnPath.value);
        if (!failure || signal.aborted) return;
        state.value = 'paid';
        void user.loadMe().catch(() => {});
      } else if (result.status === 'CLOSED') {
        state.value = 'closed';
      } else if (!detail && attempts > 1) {
        timer = setTimeout(() => void refresh(orderId, attempts - 1), 3000);
      } else {
        state.value = 'pending';
      }
    } catch {
      if (!signal.aborted) state.value = 'error';
    }
  }

  void refresh(id, 6);
}, { immediate: true });
</script>

<style scoped>
.payment-result { max-width: 530px; margin: 48px auto; padding: 32px; border: 1px solid #e2e3f3; border-radius: 18px; background: #fff; }
.payment-result h1 { margin: 0 0 14px; font-size: 22px; }
.payment-result--embedded { max-width: none; margin: 0; padding: 0; border: 0; background: transparent; overflow-wrap: anywhere; }
.payment-result p { margin: 8px 0; color: #595f79; }
.payment-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 16px; margin-top: 22px; }
.payment-actions a { color: #4f45d6; }
.case-list { margin: 16px 0; padding-left: 18px; color: #595f79; }
.case-list li { margin: 8px 0; }
.case-list small { display: block; overflow-wrap: anywhere; }
.reconciliation { margin-top: 18px; }
.reconciliation h2 { margin: 0; font-size: 15px; }
.reconciliation .case-list { margin: 8px 0 0; }
</style>
