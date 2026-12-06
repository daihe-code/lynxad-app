<template>
  <AccountModal title="收银台" expanded :busy="busy" @close="emit('close')">
    <div class="cashier">
      <section class="cashier-order">
        <span v-if="workspace" class="cashier-scope">{{ workspace }}</span>
        <h3>{{ title }}</h3>
        <slot v-if="!existingId && !order" />
        <p v-for="line in details" :key="line">{{ line }}</p>
        <small v-if="order">原订单号：{{ order.orderId }}</small>
        <label v-if="canAgree && !canceling" class="cashier-agreement">
          <input type="checkbox" :checked="agreed" :disabled="busy || agreed" @change="agree" />
          <span>我已核对金额及权益，并同意<a href="/legal/terms" target="_blank" rel="noopener noreferrer">《付费服务协议》</a>。</span>
        </label>
      </section>
      <section class="cashier-payment" aria-label="付款方式">
        <div><small>本次应付</small><p class="cashier-amount">{{ amount }}</p></div>
        <div v-if="phase==='paid'" role="status">已确认收款</div>
        <div v-else-if="phase==='closed'" role="status">订单已关闭</div>
        <div v-else-if="canceling && order && checked" class="cashier-info">取消前会再次核对渠道。已收款的订单不会被取消。</div>
        <div v-else-if="phase==='confirming'" class="cashier-info" role="status">渠道正在确认付款，请勿重复支付。</div>
        <div v-else-if="qr && !expired" class="cashier-code">
          <img :src="qr" width="188" height="188" :alt="`${channelName}付款码`" />
          <p>请使用{{ channelName }}扫码支付</p>
          <a v-if="mobileAlipay" :href="mobileAlipay" target="_blank" rel="noopener noreferrer">在支付宝中打开</a>
        </div>
        <div v-else-if="legacyGateway && !expired" class="cashier-info">
          <a :href="legacyGateway" target="_blank" rel="noopener noreferrer">打开原支付宝付款页面</a>
        </div>
        <div v-else-if="payment?.mockReady && !expired" class="cashier-info">
          <el-button type="primary" :loading="busy" @click="completeMock">确认演示支付</el-button>
        </div>
        <div v-else class="cashier-info" role="status">{{ placeholder }}</div>
        <small v-if="order?.paymentExpiresAt && !expired && phase==='waiting'">有效至 {{ expiryLabel }}（北京时间）</small>
      </section>
    </div>
    <p v-if="error" class="cashier-error" role="alert">{{ error }}</p>
    <template #footer>
      <button type="button" class="btn-modal-ghost" :disabled="busy" @click="emit('close')">关闭</button>
      <router-link v-if="phase==='paid' && order" class="btn-modal-primary cashier-link" :to="resultLink">查看原单</router-link>
      <template v-else-if="phase!=='closed'">
        <button v-if="pendingOrder" type="button" class="btn-modal-ghost" :disabled="busy" @click="toggleCancel">{{ canceling ? '返回付款' : '取消原订单' }}</button>
        <button v-if="canceling && order && checked" type="button" class="btn-modal-primary" :disabled="busy" @click="cancelOrder">确认取消</button>
        <button v-else-if="expired && checked && agreed && !canceling" type="button" class="btn-modal-primary" :disabled="busy" @click="prepare">刷新原单付款码</button>
        <button v-else-if="pendingOrder && (!checked || payment || phase==='confirming')"
          type="button" class="btn-modal-primary" :disabled="busy" @click="checkPayment()">核对支付结果</button>
        <button v-else-if="agreed && !payment && !canceling" type="button" class="btn-modal-primary" :disabled="busy" @click="prepare">重试获取付款码</button>
      </template>
    </template>
  </AccountModal>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { listWorkspaces } from '@/features/tenant/workspaceApi';
import { alipayGatewayUrl, checkOrderPayment, closeOrder, closeRecharge, mockComplete, type OrderView, type PaymentView } from '@/features/billing/billingApi';
import { getContractOrder, type ContractQuote } from '@/features/billing/contractApi';
import { prepareCheckout, type CheckoutPurchase } from '@/features/billing/checkoutApi';
import AccountModal from '@/pages/accounts/AccountModal.vue';

const props=defineProps<{ purchase?:CheckoutPurchase; existingId?:string; existingTitle?:string; cancelOnly?:boolean }>();
const emit=defineEmits<{ close:[]; ordered:[order:OrderView]; terminal:[order:OrderView] }>();
const user=useUserStore();
const scope=[user.me?.tenantId,user.me?.userId].join('/');
const lifetime=new AbortController();
const active=()=>!lifetime.signal.aborted&&scope===[user.me?.tenantId,user.me?.userId].join('/');
const order=ref<OrderView>(), contract=ref<ContractQuote>(), payment=ref<PaymentView>();
const workspace=ref(''), agreed=ref(false), busy=ref(false), checked=ref(false), canceling=ref(!!props.cancelOnly);
const error=ref(''), qr=ref(''), expired=ref(false), phase=ref<'waiting'|'confirming'|'paid'|'closed'>('waiting');
let pollTimer:number|undefined, expiryTimer:number|undefined, pollCount=0;
const pendingOrder=computed(()=>!!props.existingId||!!order.value&&order.value.status==='PENDING_PAY');
const canAgree=computed(()=>phase.value==='waiting'&&(order.value?checked.value:!props.existingId&&!!props.purchase));
const title=computed(()=>props.purchase?.title||contract.value?.sku.name||props.existingTitle||'原订单');
const details=computed(()=>{
  if(props.purchase)return props.purchase.details;
  if(contract.value){
    const q=contract.value;
    return [q.term==='YEAR'?'包年 · 积分按月发放':'包月',`每服务月 ${q.sku.monthlyPoints.toLocaleString('zh-CN')} 积分`,
      ...(q.newTeamName?[`开通独立团队「${q.newTeamName}」`]:[])];
  }
  return order.value?.discountLabel?[order.value.discountLabel]:[];
});
const amount=computed(()=>{
  const fen=order.value?.payableFen??props.purchase?.payableFen;
  return fen==null?'—':`¥${(fen/100).toLocaleString('zh-CN',{minimumFractionDigits:2})}`;
});
const expiryLabel=computed(()=>order.value?.paymentExpiresAt?new Intl.DateTimeFormat('zh-CN',{
  timeZone:'Asia/Shanghai',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false,
}).format(new Date(order.value.paymentExpiresAt)):'');
const channelName=computed(()=>payment.value?.channel==='ALIPAY'?'支付宝':'微信');
const legacyGateway=computed(()=>alipayGatewayUrl(payment.value));
const mobileAlipay=computed(()=>{
  if(payment.value?.channel!=='ALIPAY'||!payment.value.codeUrl)return;
  try {
    const url=new URL(payment.value.codeUrl);
    if(url.protocol==='https:'&&!url.username&&!url.password&&['qr.alipay.com','qr.alipaydev.com'].includes(url.hostname))return url.href;
  } catch { /* an unsupported QR payload is not opened as an arbitrary link */ }
});
const placeholder=computed(()=>{
  if(busy.value)return '正在核对原订单…';
  if(expired.value)return '付款码已失效，可刷新原单付款码或取消订单。';
  if(props.existingId&&!checked.value)return '请先核对原订单状态。';
  if(!props.purchase&&!order.value)return '确认商品和报价后可付款。';
  return agreed.value?'暂未取得付款码，请重试原订单。':'勾选协议后在此显示付款码';
});
const resultLink=computed(()=>({name:'payment-result',query:{order:order.value?.orderId,detail:'1'}}));

function finish(next:OrderView) {
  order.value=next;
  checked.value=true;
  window.clearTimeout(expiryTimer);
  window.clearTimeout(pollTimer);
  if(next.status==='PAID'||next.status==='CLOSED') {
    payment.value=undefined;qr.value='';expired.value=false;
    phase.value=next.status==='PAID'?'paid':'closed';
    emit('terminal',next);
    return;
  }
  const expiry=Date.parse(next.paymentExpiresAt??'');
  expired.value=Number.isFinite(expiry)&&expiry<=Date.now();
  if(Number.isFinite(expiry)&&!expired.value)expiryTimer=window.setTimeout(()=>{
    expired.value=true;qr.value='';payment.value=undefined;
    void checkPayment();
  },Math.min(expiry-Date.now()+30,2_147_483_647));
}
function schedulePoll() {
  window.clearTimeout(pollTimer);
  if(!active()||canceling.value||expired.value||phase.value==='paid'||phase.value==='closed'
      ||!(qr.value||legacyGateway.value||phase.value==='confirming')||pollCount>=12)return;
  const delay=Math.min(30_000,4000+pollCount*2500);
  pollTimer=window.setTimeout(()=>{pollCount++;void checkPayment(false);},delay);
}
async function checkPayment(showError=true) {
  const id=order.value?.orderId??props.existingId;
  if(!id||busy.value||!active())return;
  busy.value=true;
  if(showError)error.value='';
  try {
    const latest=await checkOrderPayment(id,lifetime.signal);
    if(!active())return;
    finish(latest);
    if(!contract.value&&latest.type!=='POINT_RECHARGE') {
      const snapshot=await getContractOrder(id,lifetime.signal).catch(()=>null);
      if(active()&&snapshot)contract.value=snapshot;
    }
  } catch(failure) {
    if(showError&&active())error.value=requestFailure(failure).message;
  } finally { busy.value=false;schedulePoll(); }
}
function agree() { if(!agreed.value&&canAgree.value){agreed.value=true;void prepare();} }
async function prepare() {
  if(!agreed.value||busy.value||canceling.value||!active())return;
  busy.value=true;error.value='';
  try {
    let original=order.value;
    if(!original) {
      if(!props.purchase)return;
      original=await props.purchase.createOrder();
      if(!active())return;
      order.value=original;
      emit('ordered',original);
    }
    const latest=await checkOrderPayment(original.orderId,lifetime.signal);
    if(!active())return;
    finish(latest);
    if(latest.status!=='PENDING_PAY')return;
    const result=await prepareCheckout(latest.orderId,lifetime.signal);
    if(!active())return;
    finish(result.order);
    if(result.order.status!=='PENDING_PAY')return;
    phase.value=result.confirming?'confirming':'waiting';
    payment.value=result.payment??undefined;qr.value='';pollCount=0;
    const raw=payment.value?.channel==='WECHAT'&&payment.value.codeUrl?.startsWith('weixin://wxpay/')
      ? payment.value.codeUrl : mobileAlipay.value;
    if(raw&&!expired.value) {
      const data=await (await import('qrcode')).toDataURL(raw,{width:256,margin:1});
      if(active()&&!expired.value)qr.value=data;
    }
    if(payment.value?.codeUrl&&!qr.value&&!legacyGateway.value&&!expired.value){
      payment.value=undefined;
      error.value='原订单付款码格式暂不可用，请重新核对。';
    }
  } catch(failure) {
    if(active()){payment.value=undefined;qr.value='';error.value=requestFailure(failure).message;}
  }
  finally { busy.value=false;schedulePoll(); }
}
function toggleCancel() { canceling.value=!canceling.value;error.value='';schedulePoll(); }
async function cancelOrder() {
  if(!order.value||busy.value||!active())return;
  busy.value=true;error.value='';
  try {
    const fresh=await checkOrderPayment(order.value.orderId,lifetime.signal);
    if(!active())return;
    if(fresh.status!=='PENDING_PAY'){finish(fresh);return;}
    const closed=await (fresh.type==='POINT_RECHARGE'?closeRecharge(fresh.orderId):closeOrder(fresh.orderId));
    if(active())finish(closed);
  } catch(failure) { if(active())error.value=requestFailure(failure).message; }
  finally { busy.value=false; }
}
async function completeMock() {
  const current=payment.value;
  if(!current?.mockNonce||busy.value||!active())return;
  busy.value=true;error.value='';
  try { await mockComplete(current.paymentId,true,current.mockNonce); }
  catch(failure) { if(active())error.value=requestFailure(failure).message; }
  finally { busy.value=false; }
  await checkPayment();
}
watch(()=>props.purchase?.key,()=>{ if(!order.value){agreed.value=false;error.value='';} });
onMounted(()=>{
  void listWorkspaces().then(items=>{if(active())workspace.value=items.find(item=>item.tenantId===user.me?.tenantId)?.name??'';}).catch(()=>{});
  if(props.existingId)void checkPayment();
});
onBeforeUnmount(()=>{
  lifetime.abort();
  window.clearTimeout(pollTimer);
  window.clearTimeout(expiryTimer);
});
</script>

<style scoped>
.cashier{display:grid;grid-template-columns:minmax(0,1fr) minmax(220px,.85fr);gap:24px}
.cashier-order h3{font-size:18px;font-weight:650;margin:2px 0 12px}
.cashier-order p{margin:6px 0}.cashier-order small{overflow-wrap:anywhere}
.cashier-scope,.cashier-order small,.cashier-payment small{color:var(--el-text-color-secondary)}
.cashier-agreement{display:flex;align-items:flex-start;gap:8px;margin-top:16px}
.cashier-agreement input{margin-top:4px;accent-color:var(--el-color-primary)}
.cashier a{color:var(--el-color-primary)}
.cashier-payment{padding:16px;text-align:center;border:1px solid var(--el-border-color);border-radius:12px}
.cashier-amount{font-size:26px;font-weight:700;margin:2px 0 10px}
.cashier-info{display:grid;place-items:center;min-height:96px;color:var(--el-text-color-secondary)}
.cashier-code img{display:block;margin:0 auto 6px;background:white}
.cashier-code p{margin:0 0 4px}.cashier-error{margin-top:12px;color:var(--el-color-danger)}
.cashier-link{display:inline-flex;align-items:center;justify-content:center}
@media(max-width:620px){.cashier{grid-template-columns:1fr;gap:16px}}
</style>
