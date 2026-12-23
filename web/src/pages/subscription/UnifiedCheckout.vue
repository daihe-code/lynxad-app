<template>
  <AccountModal class="checkout-modal" :title="dialogTitle" :description="purchase && !previewOnly && phase==='waiting' && !canceling?'核对购买信息，在此完成付款':undefined" expanded :busy="busy" @close="emit('close')">
    <div class="cashier">
      <section class="cashier-order">
        <div v-if="workspace" class="cashier-scope">
          <span aria-hidden="true">✧</span>
          <div><small>{{ quote?.newTeamName?'本次开通团队':'本次购买归属' }}</small><strong>{{ quote?.newTeamName || workspace }}</strong></div>
          <small>{{ (quote ? quote.sku.series==='TEAM' : user.me?.teamWorkspace) ? '团队协作' : '个人工作' }}</small>
        </div>
        <h3 v-if="!purchase?.rechargePoints || existingId">{{ title }}</h3>
        <slot v-if="!existingId && (!order || purchase?.rechargePoints)" :locked="busy || agreed || !!order" />
        <div v-if="quote" class="cashier-benefits">
          <div><small>广告账户</small><strong>{{ quote.sku.accounts }} 个</strong></div>
          <div><small>使用人数（含所有者）</small><strong>{{ quote.sku.members }} 人</strong></div>
          <div><small>{{ quote.term==='TRIAL'?'体验积分':'每服务月积分' }}</small><strong>{{ quote.sku.monthlyPoints.toLocaleString('zh-CN') }}</strong></div>
        </div>
        <div v-if="quote && quote.action!=='UPGRADE'" class="cashier-reference">
          <span>标准版 720p 纯输出 20 秒参考量</span>
          <b>约 {{ Math.floor(quote.sku.monthlyPoints/2400) }} 条，全部积分用于视频时</b>
        </div>
        <template v-if="!purchase?.rechargePoints || existingId">
          <p v-for="line in details" :key="line">{{ line }}</p>
        </template>
        <small v-if="order">原订单号：{{ order.orderId }}</small>
        <div v-if="purchase && quote && phase==='waiting'" class="cashier-notice">
          <b>购买须知</b>
          <dl>
            <dt>服务周期</dt><dd>{{ quote.term==='TRIAL'?'7 天体验，体验积分到期不结转。':'套餐积分按服务月发放，当月有效，到期不结转。' }}</dd>
            <dt>素材使用范围</dt><dd>生成素材可在产品支持的范围内使用和投放，不支持下载。自行上传的原始素材可下载。</dd>
            <dt>广告费用</dt><dd>套餐不包含广告投放费用，由广告平台另行收取。</dd>
            <dt>退款规则</dt><dd>{{ quote.term==='TRIAL'?'体验版不支持普通退订退款。':'已使用当月不作普通退订退款；未开始的服务月按实付分摊退款。' }}法定及平台未履约例外保留。</dd>
          </dl>
        </div>
        <p v-if="rules && !acceptVersion && phase==='waiting'" class="cashier-error">新版付费协议尚未发布，暂不可付款。</p>
        <el-dialog :model-value="!!article" :title="article?.title" append-to-body width="min(640px,94vw)" @close="article=undefined">
          <div style="white-space:pre-wrap;max-height:58vh;overflow:auto">{{ article?.body }}</div>
        </el-dialog>
      </section>
      <section ref="paymentArea" class="cashier-payment" aria-label="付款方式" tabindex="-1">
        <h3 v-if="!previewOnly && !canceling && phase==='waiting'">{{ qr ? '扫码支付' : '支付宝电脑网站支付' }}</h3>
        <div><small>{{ previewOnly ? '套餐报价' : existingId ? '原订单金额' : '本次应付' }}</small><p class="cashier-amount">{{ amount }}</p>
          <small v-if="purchase?.rechargePoints && phase==='waiting'">购买 {{ purchase.rechargePoints.toLocaleString('zh-CN') }} 积分</small></div>
        <div v-if="previewOnly" class="cashier-info">
          <p>本次仅查看报价。购买前请先处理待支付的原订单。</p>
          <button type="button" class="link-act" @click="emit('viewPending')">{{ pendingCancellation ? '查看取消进度' : '继续支付原订单' }}</button>
        </div>
        <div v-else-if="phase==='paid'" role="status" class="cashier-outcome">
          <strong>支付成功</strong>
          <template v-if="order?.type==='POINT_RECHARGE'">
            <p v-if="credited">积分已到账<span v-if="purchase?.rechargePoints && purchase.payableFen===order.payableFen"> · +{{ purchase.rechargePoints.toLocaleString('zh-CN') }} 积分</span></p>
            <template v-else>
              <p>已确认收款，积分到账状态待核对。请勿重复支付。</p>
              <button type="button" class="link-act" :disabled="checkingCredit" @click="verifyCredit(order)">{{ checkingCredit?'正在核对…':'刷新到账状态' }}</button>
            </template>
          </template>
          <p v-else>已确认收款。请查看原单核对权益到账状态。</p>
        </div>
        <div v-else-if="phase==='closed'" role="status">订单已关闭</div>
        <div v-else-if="processing" class="cashier-info" role="status">
          <strong>取消处理中</strong>
          <p>请勿继续付款。系统会自动核对，确认未付款后关闭订单，已付款订单不会取消。</p>
        </div>
        <div v-else-if="canceling" class="cashier-info" role="status">
          <template v-if="busy">正在核对原订单…</template>
          <template v-else-if="!checked">请先核对原订单状态。</template>
          <template v-else>{{ order?.cancellationNotice ? '原付款凭证仍待核对。确认取消后，系统会持续核对并自动关单，已付款订单不会取消。' : '取消前会再次核对渠道。已收款的订单不会被取消。' }}</template>
        </div>
        <div v-else-if="phase==='confirming'" class="cashier-info" role="status">渠道正在确认付款，请勿重复支付。</div>
        <div v-else-if="qr && !expired" class="cashier-code">
          <img :src="qr" width="188" height="188" :alt="`${channelName}付款码`" />
          <p>请使用{{ channelName }}扫码支付</p>
          <a v-if="mobileAlipay" :href="mobileAlipay" target="_blank" rel="noopener noreferrer">在支付宝中打开</a>
        </div>
        <div v-else-if="(pagePayReady || alipayPage) && !expired" class="cashier-info cashier-alipay">
          <button v-if="pagePayReady" type="button" class="cashier-link btn-modal-primary" :disabled="busy" @click="payByPage">去支付宝付款</button>
          <a v-else class="cashier-link btn-modal-primary" :href="alipayPage" target="_blank" rel="noopener noreferrer">去支付宝付款</a>
          <small>将在新窗口打开支付宝收银台</small>
        </div>
        <div v-else-if="payment?.mockReady && !expired" class="cashier-info">
          <el-button type="primary" :loading="busy" @click="completeMock">确认演示支付</el-button>
        </div>
        <div v-else class="cashier-info" role="status">{{ placeholder }}</div>
        <small v-if="order?.paymentExpiresAt && !expired && phase==='waiting' && !processing">有效至 {{ expiryLabel }}（北京时间）</small>
        <label v-if="canAgree && !canceling" class="cashier-agreement">
          <input type="checkbox" :checked="agreed" :disabled="busy || agreed" @change="agree" />
          <span v-if="rules?.digest">我已核对金额及权益，并同意
            <button v-for="doc in docs" :key="doc.title" type="button" class="link-act" @click.prevent="article=doc">《{{ doc.title }}》</button>
          </span>
          <span v-else>我已核对金额及权益，并同意<a href="/legal/terms" target="_blank" rel="noopener noreferrer">《付费服务协议》</a>。</span>
        </label>
      </section>
    </div>
    <p v-if="error" class="cashier-error" role="alert">{{ error }}</p>
    <template #footer>
      <button type="button" class="btn-modal-ghost" :disabled="busy" @click="emit('close')">关闭</button>
      <button v-if="canAgree && !agreed && !canceling && !order" type="button" class="btn-modal-primary jump-payment" @click="focusPayment">核对付款信息 ↓</button>
      <router-link v-if="phase==='paid' && order" class="btn-modal-primary cashier-link" :to="resultLink">查看原单</router-link>
      <button v-else-if="processing" type="button" class="btn-modal-primary" :disabled="busy" @click="checkPayment()">核对支付结果</button>
      <template v-else-if="phase!=='closed'">
        <button v-if="pendingOrder && (!canceling || checked)" type="button" class="btn-modal-ghost" :disabled="busy" @click="toggleCancel">{{ canceling ? '返回付款' : '取消原订单' }}</button>
        <button v-if="canceling && order && checked" type="button" class="btn-modal-primary" :disabled="busy" @click="cancelOrder">确认取消</button>
        <button v-else-if="expired && checked && agreed && !canceling" type="button" class="btn-modal-primary" :disabled="busy" @click="prepare()">刷新原单支付信息</button>
        <button v-else-if="pendingOrder && (!checked || payment || pagePayReady || phase==='confirming')"
          type="button" class="btn-modal-primary" :disabled="busy" @click="checkPayment()">核对支付结果</button>
        <button v-else-if="agreed && !payment && !pagePayReady && !canceling" type="button" class="btn-modal-primary" :disabled="busy" @click="prepare()">重试原单支付</button>
      </template>
    </template>
  </AccountModal>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { listWorkspaces } from '@/features/tenant/workspaceApi';
import { paymentAfterSales, alipayGatewayUrl, checkOrderPayment, closeOrder, closeRecharge, mockComplete, type OrderView, type PaymentView } from '@/features/billing/billingApi';
import { getBillOrder } from '@/features/billing/paymentBillsApi';
import { getContractOrder, type ContractQuote } from '@/features/billing/contractApi';
import { checkoutRules,type Rules,prepareCheckout, type CheckoutPurchase } from '@/features/billing/checkoutApi';
import AccountModal from '@/pages/accounts/AccountModal.vue';

const props=defineProps<{ purchase?:CheckoutPurchase; existingId?:string; existingTitle?:string; cancelOnly?:boolean; previewOnly?:boolean; pendingCancellation?:boolean }>();
const emit=defineEmits<{ close:[]; viewPending:[]; ordered:[order:OrderView]; terminal:[order:OrderView] }>();
const user=useUserStore();
const scope=[user.me?.tenantId,user.me?.userId].join('/');
const lifetime=new AbortController();
const active=()=>!lifetime.signal.aborted&&scope===[user.me?.tenantId,user.me?.userId].join('/');
const order=ref<OrderView>(), contract=ref<ContractQuote>(), payment=ref<PaymentView>();
const pagePayReady=ref(false);
const credited=ref(false), checkingCredit=ref(false);
async function verifyCredit(paid:OrderView){
  if(checkingCredit.value || paid.type!=='POINT_RECHARGE' || paid.status!=='PAID')return;
  checkingCredit.value=true;
  try {
    const receipt=await paymentAfterSales(paid.orderId,lifetime.signal);
    if(active() && receipt.orderId===order.value?.orderId && receipt.orderId===paid.orderId)
      credited.value=receipt.fulfillment==='FULFILLED';
  } catch { /* 收款回执不能代替积分入账凭证。 */ }
  finally {checkingCredit.value=false;}
}
const paymentArea=ref<HTMLElement>();
function focusPayment(){
  paymentArea.value?.scrollIntoView({block:'start'});
  paymentArea.value?.querySelector('input')?.focus({preventScroll:true});
}
const workspace=ref(''), agreed=ref(false), busy=ref(false), checked=ref(false), canceling=ref(!!props.cancelOnly);
const error=ref(''), qr=ref(''), expired=ref(false), phase=ref<'waiting'|'confirming'|'paid'|'closed'>('waiting');
let pollTimer:number|undefined, expiryTimer:number|undefined, pollCount=0;
const pendingOrder=computed(()=>!!props.existingId||!!order.value&&order.value.status==='PENDING_PAY');
const processing=computed(()=>order.value?.status==='PENDING_PAY' && !!order.value.cancellationRequested);
const rules=ref<Rules>();
const article=ref<{title:string;body?:string}>();
const docs=computed(()=>[{title:'付费服务协议',body:rules.value?.service},{title:'订阅与退款规则',body:rules.value?.refund},{title:'积分使用规则',body:rules.value?.points}]);
const acceptVersion=computed(()=>rules.value?.digest?rules.value.version+':'+rules.value.digest:rules.value?.version==='cashier-v1'?'cashier-v1':'');
// A newly created order is reported to the parent before its own checkout has finished.
const previewOnly=computed(()=>props.previewOnly && !order.value);
const canAgree=computed(()=>!previewOnly.value && !!acceptVersion.value && !!workspace.value && phase.value==='waiting'&&(order.value?checked.value:!props.existingId&&!!props.purchase));
const title=computed(()=>props.purchase?.title||contract.value?.sku.name||props.existingTitle||'原订单');
const quote=computed(()=>props.purchase?.quote ?? contract.value);
const dialogTitle=computed(()=>{
  if(phase.value==='closed'||phase.value==='paid')return '原订单详情';
  if(processing.value)return '取消订单';
  if(canceling.value)return '取消原订单';
  const action=quote.value?.action;
  if(previewOnly.value) {
    const label=action==='NEXT'?'下期报价':action==='UPGRADE'?'升级补差':'套餐报价';
    return title.value+' · '+label;
  }
  if(title.value==='增购积分'||order.value?.type==='POINT_RECHARGE')return '增购积分';
  if(props.existingId)return '原订单详情';
  return action==='UPGRADE'?'确认升级':action==='NEXT'?'确认下期方案':action==='START'?'确认订阅':'确认订单';
});
const details=computed(()=>{
  if(props.purchase)return props.purchase.details;
  if(contract.value){
    const q=contract.value;
    return [q.term==='TRIAL'?'7天体验，到期不结转':q.term==='YEAR'?'包年 · 积分按月发放':'包月',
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
const alipayPage=computed(()=>active() ? alipayGatewayUrl(payment.value) : undefined);
const mobileAlipay=computed(()=>{
  if(payment.value?.channel!=='ALIPAY'||!payment.value.codeUrl)return;
  try {
    const url=new URL(payment.value.codeUrl);
    if(url.protocol==='https:'&&!url.username&&!url.password&&['qr.alipay.com','qr.alipaydev.com'].includes(url.hostname))return url.href;
  } catch { /* an unsupported QR payload is not opened as an arbitrary link */ }
});
const placeholder=computed(()=>{
  if(busy.value)return '正在核对原订单…';
  if(expired.value)return '付款已超时，请核对原订单后重试或取消。';
  if(props.existingId&&!checked.value)return '请先核对原订单状态。';
  if(rules.value&&!acceptVersion.value)return '暂不可付款';
  if(!props.purchase&&!order.value)return '确认商品和报价后可付款。';
  return agreed.value?'暂未取得支付信息，请重试原订单。':'确认协议后可继续付款';
});
const resultLink=computed(()=>({name:'payment-result',query:{order:order.value?.orderId,detail:'1'}}));

function finish(next:OrderView) {
  const wasProcessing=processing.value;
  order.value=next;
  checked.value=true;
  window.clearTimeout(expiryTimer);
  window.clearTimeout(pollTimer);
  if(next.status==='PAID'||next.status==='CLOSED') {
    pagePayReady.value=false;
    payment.value=undefined;qr.value='';expired.value=false;
    phase.value=next.status==='PAID'?'paid':'closed';
    emit('terminal',next);
    void verifyCredit(next);
    return;
  }
  if(processing.value){
    pagePayReady.value=false;
    canceling.value=true;
    payment.value=undefined;qr.value='';expired.value=false;error.value='';
    if(!wasProcessing){pollCount=0;emit('ordered',next);}
    return;
  }
  const expiry=Date.parse(next.paymentExpiresAt??'');
  expired.value=Number.isFinite(expiry)&&expiry<=Date.now();
  if(Number.isFinite(expiry)&&!expired.value)expiryTimer=window.setTimeout(()=>{
    expired.value=true;qr.value='';payment.value=undefined;pagePayReady.value=false;
    // Hide the link immediately. Its signed deadline is rounded down to seconds;
    // the subscription quote can still be valid for the rest of that second.
    expiryTimer=window.setTimeout(()=>void checkPayment(),next.type==='POINT_RECHARGE'?0:1000);
  },Math.min(expiry-Date.now()+30,2_147_483_647));
}
function schedulePoll() {
  window.clearTimeout(pollTimer);
  if(!active()||phase.value==='paid'||phase.value==='closed'||pollCount>=185)return;
  // Resumed orders can still be paid from a different tab, even before reopening Alipay here.
  const resumedPage=props.existingId&&pagePayReady.value;
  if(!processing.value && (canceling.value||expired.value||!(qr.value||alipayPage.value||resumedPage||phase.value==='confirming')))return;
  const delay=Math.min(10_000,2000+pollCount*2000);
  pollTimer=window.setTimeout(()=>{pollCount++;void checkPayment(false);},delay);
}
async function checkPayment(showError=true) {
  const id=order.value?.orderId??props.existingId;
  if(!id||busy.value||!active())return;
  busy.value=true;
  if(showError)error.value='';
  try {
    const latest=await checkOrderPayment(id,lifetime.signal).catch(async failure=>{
      // A channel timeout must not hide the owner's cancellation action. Only the server can close the order.
      if(!active() || !canceling.value || requestFailure(failure).code!==1610)throw failure;
      const saved=await getBillOrder(id,lifetime.signal);
      if(saved?.orderId!==id)throw failure;
      return saved;
    });
    if(!active())return;
    finish(latest);
    if(!contract.value&&latest.type!=='POINT_RECHARGE') {
      const snapshot=await getContractOrder(id,lifetime.signal).catch(()=>null);
      if(active()&&snapshot)contract.value=snapshot;
    }
  } catch(failure) {
    if(showError&&active()) {
      if(canceling.value)checked.value=false;
      error.value=requestFailure(failure).message;
    }
  } finally { busy.value=false;schedulePoll(); }
}
function agree() { if(!agreed.value&&canAgree.value){agreed.value=true;void prepare();} }
async function payByPage() {
  if(!pagePayReady.value||!order.value||expired.value||busy.value||canceling.value||!active())return;
  // Open synchronously within the user gesture. Do not sign if the popup was blocked.
  const tab=window.open('about:blank','_blank');
  if(!tab){error.value='请允许浏览器打开支付宝付款窗口后重试。';return;}
  tab.opener=null;
  try {
    await prepare(true);
    if(!tab.closed&&active()&&!canceling.value&&!expired.value&&alipayPage.value){
      tab.location.replace(alipayPage.value);
      return;
    }
  } catch { /* The validated link remains available for a manual retry. */ }
  tab.close();
}
async function prepare(issuePage=false) {
  if(previewOnly.value||!agreed.value||busy.value||canceling.value||!active())return;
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
    const latest=issuePage?original:await checkOrderPayment(original.orderId,lifetime.signal);
    if(!active())return;
    finish(latest);
    if(latest.status!=='PENDING_PAY'||processing.value)return;
    const result=await prepareCheckout(latest.orderId,lifetime.signal,acceptVersion.value,!issuePage);
    if(!active())return;
    finish(result.order);
    if(result.order.status!=='PENDING_PAY'||processing.value)return;
    phase.value=result.confirming?'confirming':'waiting';
    pagePayReady.value=!!result.pagePayReady&&!result.confirming&&!result.payment&&!expired.value;
    payment.value=result.payment??undefined;qr.value='';pollCount=0;
    const raw=payment.value?.channel==='WECHAT'&&payment.value.codeUrl?.startsWith('weixin://wxpay/')
      ? payment.value.codeUrl : mobileAlipay.value;
    if(raw&&!expired.value) {
      const data=await (await import('qrcode')).toDataURL(raw,{width:256,margin:1});
      if(active()&&!expired.value)qr.value=data;
    }
    if(payment.value&&!payment.value.mockReady&&!qr.value&&!alipayPage.value&&!expired.value){
      payment.value=undefined;
      error.value='原订单支付信息暂不可用，请重新核对。';
    }
  } catch(failure) {
    if(active()){payment.value=undefined;qr.value='';error.value=requestFailure(failure).message;}
  }
  finally { busy.value=false;schedulePoll(); }
}
function toggleCancel() {
  canceling.value=!canceling.value;
  error.value='';
  if(canceling.value) {
    // Confirm against the original order under the server lock. A page still awaiting
    // the pay click doesn't need a second round trip just to show this confirmation.
    if(pagePayReady.value&&checked.value&&order.value)return;
    checked.value=false;
    void checkPayment();
  } else schedulePoll();
}
async function cancelOrder() {
  if(!order.value||!canceling.value||!checked.value||processing.value||busy.value||!active())return;
  busy.value=true;error.value='';
  try {
    const current=order.value;
    const result=await (current.type==='POINT_RECHARGE'?closeRecharge(current.orderId):closeOrder(current.orderId));
    if(active())finish(result);
  } catch(failure) {
    if(active()) {
      checked.value=false;
      error.value=requestFailure(failure).message;
    }
  }
  finally { busy.value=false;schedulePoll(); }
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
  void checkoutRules(props.existingId,lifetime.signal).then(r=>{if(active())rules.value=r;}).catch(()=>{error.value='协议读取失败，请重新打开收银台。';});
  void listWorkspaces().then(items=>{if(active())workspace.value=items.find(item=>item.tenantId===user.me?.tenantId)?.name??user.me?.tenantName??'';}).catch(()=>{error.value='服务归属核对失败，请重试。';});
  if(props.existingId)void checkPayment();
});
onBeforeUnmount(()=>{
  lifetime.abort();
  window.clearTimeout(pollTimer);
  window.clearTimeout(expiryTimer);
});
</script>

<style scoped>
.cashier-outcome {text-align:center;line-height:1.6}
.cashier-outcome strong {font-size:18px;color:#18825a}
.cashier-outcome p {margin-top:8px}
.checkout-modal :deep(.modal__box--detail) { width:min(1020px,95vw); max-width:95vw; padding:24px 30px; }
.checkout-modal :deep(.modal__title) { font-size:22px; }
.checkout-modal :deep(.modal__desc) { margin-top:8px; font-size:13px; }
.cashier { display:grid; grid-template-columns:minmax(0,1.9fr) minmax(260px,1fr); border-block:1px solid var(--av4-line); font-size:13px; }
.cashier-order { background:linear-gradient(135deg,var(--av4-soft),var(--av4-card)); padding:24px; min-width:0; line-height:1.65; }
.cashier-notice { font-size:12px; border-top:1px solid var(--av4-line); padding-top:14px; margin-top:16px; }
.cashier-notice dl { display:grid; grid-template-columns:auto 1fr; gap:8px 20px; margin-top:10px; }
.cashier-notice dd { margin:0; color:var(--av4-muted); }
.cashier-order h3 { font-size:21px; font-weight:650; margin:16px 0; }
.cashier-order p { margin:6px 0; }
.cashier-order small { overflow-wrap:anywhere; }
.cashier-scope { display:flex; align-items:center; gap:12px; padding-bottom:16px; border-bottom:1px solid var(--av4-line); }
.cashier-scope span { padding:0 10px; font-size:26px; background:var(--av4-selected); border-radius:10px; color:var(--av4-brand); }
.cashier-scope div { flex:1; overflow-wrap:anywhere; }
.cashier-scope strong { display:block; font-size:15px; }
.cashier-order small,.cashier-payment small { color:var(--av4-muted); }
.cashier-benefits { display:grid; grid-template-columns:1fr 1fr 1.2fr; gap:8px; border-bottom:1px solid var(--av4-line); padding:8px 0 18px; margin-bottom:14px; }
.cashier-benefits strong { display:block; font-size:21px; }
.cashier-benefits small { font-size:12px; }
.cashier-benefits>div+div { border-left:1px solid var(--av4-line); padding-left:12px; }
.cashier-reference { display:flex; justify-content:space-between; gap:10px; margin-bottom:10px; font-size:12px; }
.cashier-payment h3 { text-align:left; font-size:15px; margin-bottom:22px; }
.cashier-agreement{text-align:left;line-height:1.6;font-size:13px;display:flex;align-items:flex-start;gap:8px;margin-top:16px}
.cashier-agreement input{margin-top:4px;accent-color:var(--el-color-primary)}
.cashier a:not(.btn-modal-primary){color:var(--el-color-primary)}
.cashier-alipay{align-content:center;gap:10px}
.cashier-alipay .cashier-link{color:#fff;text-decoration:none;min-width:152px;padding:10px 18px;background:var(--el-color-primary);border-radius:8px}
.cashier-alipay .cashier-link:hover{background:var(--el-color-primary-dark-2)}
.cashier-payment{padding:24px 16px;text-align:center;border-left:1px solid var(--av4-line);min-width:0}
.cashier-amount{font-size:clamp(24px,3vw,36px);overflow-wrap:anywhere;color:var(--el-color-primary);font-weight:700;margin:2px 0 10px}
.cashier-info{display:grid;place-items:center;min-height:96px;color:var(--el-text-color-secondary)}
.cashier-code img{display:block;margin:0 auto 6px;background:white}
.cashier-code p{margin:0 0 4px}.cashier-error{margin-top:12px;color:var(--el-color-danger)}
.cashier-link{display:inline-flex;align-items:center;justify-content:center}
.jump-payment { display:none; }
@media(max-width:800px){
  .checkout-modal .jump-payment { display:inline-flex; align-items:center; }
  .checkout-modal :deep(.modal__box--detail){ padding:16px; }
  .cashier { grid-template-columns:1fr; }
  .cashier-order,.cashier-payment { padding:14px 10px; border-left:none; }
  .cashier-benefits strong { font-size:16px; }
  .cashier-benefits small { font-size:11px; }
  .cashier-payment h3 { margin-bottom:10px; }
}
</style>
