<template>
  <AccountModal class="billing-dialog checkout-modal" :title="dialogTitle"
    :description="showPayment && !covered ? '核对购买信息，在此完成付款' : undefined" expanded :busy="blockClose" @close="emit('close')">
    <div class="cashier">
      <section class="cashier-order">
        <p v-if="retired" role="status">该套餐已停售，未付款订单可关闭。</p>
        <div v-else-if="workspace" class="cashier-scope">
          <span aria-hidden="true">✧</span>
          <div><small>本次购买归属</small><strong>{{ workspace }}</strong></div>
          <small class="cashier-tag">个人服务</small>
        </div>
        <h3 v-if="!quote && (!purchase?.rechargePoints || existingId)">{{ title }}</h3>
        <slot v-if="!existingId && (!order || purchase?.rechargePoints)" :locked="busy || agreed || !!order" />
        <CheckoutPlan v-if="quote && !retired" :quote="quote" />
        <template v-if="!purchase?.rechargePoints || !$slots.default">
          <p v-for="line in details" :key="line">{{ line }}</p>
        </template>
        <p v-if="order" class="cashier-order-id">{{ existingId ? '原订单号：' : '订单编号 ' }}{{ order.orderId }}</p>
        <p v-if="rules && !acceptVersion && phase==='waiting'" class="cashier-error">新版付费协议尚未发布，暂不可付款。</p>
        <el-dialog :model-value="!!article" :title="article?.title" append-to-body width="min(760px,94vw)" @close="article=undefined">
          <div v-if="article" :key="article.title" style="max-height:58vh;overflow:auto">
            <LegalDocument v-if="article.body?.startsWith('# ')" :source="article.body" />
            <div v-else style="white-space:pre-wrap">{{ article.body }}</div>
            <div v-if="article.legacyPoints" class="legacy-appendix">{{ article.legacyPoints }}</div>
          </div>
        </el-dialog>
      </section>
      <section ref="paymentArea" class="cashier-payment" aria-label="付款方式" tabindex="-1">
        <h3 v-if="showPayment">{{ covered ? '套餐折抵' : scan ? '支付宝扫码支付' : '支付信息' }}
          <small v-if="purchase || checked">订单信息已核对</small>
        </h3>
        <div class="cashier-due">
          <small>{{ previewOnly ? '套餐报价' : quote?.action==='UPGRADE' ? '本次补差' : existingId ? '原订单金额' : '本次应付' }}</small>
          <p class="cashier-amount">{{ amount }}</p>
          <small v-if="showPayment">{{ amountNote }}</small>
        </div>
        <div v-if="previewOnly" class="cashier-info">
          <p>本次仅查看报价。购买前请先处理待支付的原订单。</p>
          <button type="button" class="link-act" @click="emit('viewPending')">{{ pendingCancellation ? '查看取消进度' : pendingRetired ? '处理停售订单' : '继续支付原订单' }}</button>
        </div>
        <div v-else-if="phase==='paid'" role="status" class="cashier-info cashier-outcome">
          <span class="cashier-icon" aria-hidden="true">✓</span>
          <strong>{{ covered ? '抵扣成功' : credited ? '购买成功' : '支付成功' }}</strong>
          <template v-if="order?.type==='POINT_RECHARGE'">
            <template v-if="credited">
              <p>积分已到账{{ usable ? '，可以继续使用' : '' }}</p>
              <b v-if="purchase?.rechargePoints && purchase.payableFen===order.payableFen">+{{ purchase.rechargePoints.toLocaleString('zh-CN') }} 积分</b>
              <button type="button" class="btn-modal-primary" @click="emit('close')">完成</button>
            </template>
            <template v-else>
              <p>已确认收款，积分到账状态待核对。请勿重复支付。</p>
              <button type="button" class="link-act" :disabled="checkingCredit" @click="verifyCredit(order)">{{ checkingCredit?'正在核对…':'刷新到账状态' }}</button>
            </template>
          </template>
          <p v-else-if="covered">套餐已变更，无需支付现金。</p>
          <p v-else>已确认收款。请查看原单核对权益到账状态。</p>
        </div>
        <div v-else-if="phase==='closed'" role="status">订单已关闭</div>
        <div v-else-if="processing" class="cashier-info" role="status">
          <strong>取消处理中</strong>
          <p>已提交取消，可以关闭窗口。系统将在后台核对，已付款订单不会取消。请勿继续付款。</p>
        </div>
        <div v-else-if="cancelUncertain" class="cashier-info" role="status">
          <strong>取消结果待确认</strong>
          <p>请勿继续付款或重复提交。可以关闭窗口，稍后在账单中查看结果。</p>
        </div>
        <div v-else-if="canceling" class="cashier-info" role="status">
          <template v-if="submittingCancel">正在提交取消请求…</template>
          <template v-else-if="busy">正在核对原订单…</template>
          <template v-else-if="!checked">请先核对原订单状态。</template>
          <template v-else>取消后可重新下单，请勿再使用原付款码或付款链接。</template>
        </div>
        <div v-else-if="phase==='confirming'" class="cashier-info" role="status">渠道正在确认付款，请勿重复支付。</div>
        <div v-else-if="active() && (frameUrl || qr) && !expired" ref="codeArea" class="cashier-code">
          <div v-if="frameUrl" class="alipay-frame">
            <!-- The signed width is the QR itself. The Alipay document also needs room for its margins. -->
            <iframe :src="frameUrl" title="支付宝付款码" width="248" height="248" scrolling="no" referrerpolicy="no-referrer"
              sandbox="allow-scripts allow-forms allow-same-origin" />
          </div>
          <img v-else :src="qr" width="188" height="188" alt="支付宝付款码" />
          <p>请使用支付宝扫码支付<span v-if="countdown" role="timer" class="cashier-countdown" :class="{urgent: countdown.startsWith('00:')}">剩余 <b>{{ countdown }}</b></span></p>
          <a v-if="alipayPage" :href="alipayPage" target="_blank" rel="noopener noreferrer">无法扫码？去支付宝付款</a>
          <a v-if="mobileAlipay" :href="mobileAlipay" target="_blank" rel="noopener noreferrer">在支付宝中打开</a>
        </div>
        <div v-else-if="alipayPage && !expired" class="cashier-info cashier-alipay">
          <small>暂时无法显示付款码，请使用原订单继续付款</small>
          <span v-if="countdown" role="timer" class="cashier-countdown" :class="{urgent: countdown.startsWith('00:')}">剩余 <b>{{ countdown }}</b></span>
          <a class="cashier-link btn-modal-primary" :href="alipayPage" target="_blank" rel="noopener noreferrer">去支付宝付款</a>
        </div>
        <div v-else-if="payment?.mockReady && !expired" class="cashier-info">
          <el-button type="primary" :loading="busy" @click="completeMock">确认演示支付</el-button>
        </div>
        <div v-else-if="expired && agreed && checked" class="cashier-info" role="status">
          <span class="cashier-icon" aria-hidden="true">↻</span>
          <strong>{{ scan ? '付款码已过期' : '付款链接已过期' }}</strong>
          <p>核对原订单后，可重新获取{{ scan ? '付款码' : '付款链接' }}</p>
          <button type="button" class="btn-modal-primary" :disabled="busy" @click="prepare()">{{ scan ? '重新获取付款码' : '重新获取付款链接' }}</button>
        </div>
        <div v-else-if="canAgree && !agreed" class="cashier-info">
          <span class="cashier-icon" aria-hidden="true">▣</span>
          <strong>{{ covered ? '全额折抵，无需现金支付' : scan ? '勾选协议后自动显示付款码' : '确认协议后可继续付款' }}</strong>
          <p>请先核对订单信息<br>并勾选下方协议</p>
        </div>
        <div v-else class="cashier-info" role="status">{{ placeholder }}</div>
        <div v-if="showPayment && phase==='waiting' && !qr && !frameUrl" class="cashier-expiry">
          <small v-if="!expired && expiryLabel">有效至 {{ expiryLabel }}（北京时间）</small>
        </div>
        <label v-if="showPayment && (canAgree || agreed) && pointConfirmation" class="cashier-agreement points-confirm">
          <input type="checkbox" v-model="pointsConfirmed" :disabled="busy || agreed || !canAgree" />
          <span>{{ pointConfirmation }}</span>
        </label>
        <label v-if="showPayment && (canAgree || agreed)" class="cashier-agreement terms-confirm">
          <input type="checkbox" :checked="agreed" :disabled="busy || agreed || !canAgree || !pointsReady" @change="agree" />
          <span v-if="rules?.digest">我已阅读并同意<button v-for="doc in docs" :key="doc.title" type="button" class="link-act" @click.prevent="article=doc">《{{ doc.title }}》</button>，确认本次{{ recharge ? '金额、积分有效期及使用条件' : '套餐、金额及生效时间' }}。</span>
          <span v-else>我已核对金额及权益，并同意<a href="/legal/terms" target="_blank" rel="noopener noreferrer">《付费服务协议》</a>。</span>
        </label>
        <p v-if="showPayment && phase==='waiting' && !expired && (qr || alipayPage)" class="cashier-trust">付款结果自动更新{{ frameUrl || qr ? ' · 无需跳转页面' : '' }}</p>
      </section>
    </div>
    <p v-if="error" class="cashier-error" role="alert">{{ error }}</p>
    <template #footer>
      <button type="button" class="btn-modal-ghost cashier-close" :disabled="blockClose" @click="emit('close')">关闭</button>
      <button v-if="canAgree && !agreed && !canceling && !order" type="button" class="btn-modal-primary jump-payment" @click="focusPayment">核对付款信息 ↓</button>
      <router-link v-if="phase==='paid' && order" class="btn-modal-primary cashier-link" :to="resultLink">查看原单</router-link>
      <button v-else-if="processing || cancelUncertain" type="button" class="btn-modal-primary" :disabled="busy" @click="checkPayment()">核对支付结果</button>
      <template v-else-if="phase!=='closed'">
        <button v-if="pendingOrder && canceling && checked && !retired" type="button" class="btn-modal-ghost" :disabled="busy" @click="toggleCancel">返回付款</button>
        <button v-if="canceling && order && checked" type="button" class="btn-modal-primary" :disabled="busy" @click="cancelOrder">确认取消</button>
        <button v-else-if="pendingOrder && (!checked || payment || phase==='confirming')"
          type="button" class="btn-modal-primary" :disabled="busy" @click="checkPayment()">核对支付结果</button>
        <button v-else-if="agreed && !expired && !payment && !canceling" type="button" class="btn-modal-primary" :disabled="busy" @click="prepare()">{{ covered ? '确认抵扣并生效' : '重试原单支付' }}</button>
        <button v-if="pendingOrder && !canceling" type="button" class="btn-modal-ghost" :disabled="busy" @click="toggleCancel">取消原订单</button>
      </template>
    </template>
  </AccountModal>
</template>

<script setup lang="ts">
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { paymentAfterSales, alipayFrameUrl, alipayGatewayUrl, checkOrderPayment, closeOrder, closeRecharge, mockComplete, type OrderView, type PaymentView } from '@/features/billing/billingApi';
import { getBillOrder } from '@/features/billing/paymentBillsApi';
import { cancellationReadDelay, recoverCancellation } from '@/features/billing/useCancellationRefresh';
import { getContractOrder, type ContractQuote } from '@/features/billing/contractApi';
import { checkoutRules,type Rules,prepareCheckout, type CheckoutPurchase } from '@/features/billing/checkoutApi';
import AccountModal from '@/pages/accounts/AccountModal.vue';
import LegalDocument from '@/pages/legal/LegalDocument.vue';
import CheckoutPlan from './CheckoutPlan.vue';

const props=defineProps<{ purchase?:CheckoutPurchase; usable?:boolean; existingId?:string; existingTitle?:string; cancelOnly?:boolean; previewOnly?:boolean; pendingRetired?:boolean; pendingCancellation?:boolean }>();
const emit=defineEmits<{ close:[]; viewPending:[]; ordered:[order:OrderView]; terminal:[order:OrderView] }>();
const user=useUserStore();
const scope=[user.me?.tenantId,user.me?.userId].join('/');
const lifetime=new AbortController();
const active=()=>!lifetime.signal.aborted&&scope===[user.me?.tenantId,user.me?.userId].join('/');
const order=ref<OrderView>(), contract=ref<ContractQuote>(), payment=ref<PaymentView>();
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
const codeArea=ref<HTMLElement>();
watch(codeArea, el=>el?.scrollIntoView({block:'nearest'}), {flush:'post'});
function focusPayment(){
  paymentArea.value?.scrollIntoView({block:'start'});
  paymentArea.value?.querySelector('input')?.focus({preventScroll:true});
}
const workspace=ref(''), agreed=ref(false), busy=ref(false), checked=ref(false), canceling=ref(!!props.cancelOnly);
const error=ref(''), qr=ref(''), expired=ref(false), phase=ref<'waiting'|'confirming'|'paid'|'closed'>('waiting');
let pollTimer:number|undefined, expiryTimer:number|undefined, pollCount=0;
const pendingOrder=computed(()=>!!props.existingId||!!order.value&&order.value.status==='PENDING_PAY');
const processing=computed(()=>order.value?.status==='PENDING_PAY' && !!order.value.cancellationRequested);
const submittingCancel=ref(false), cancelUncertain=ref(false);
const recoverOnClose=inject(recoverCancellation,undefined);
const blockClose=computed(()=>busy.value && (!canceling.value || submittingCancel.value));
let readVersion=0;
const rules=ref<Rules>();
const article=ref<{title:string;body?:string;legacyPoints?:string}>();
const docs=computed(()=>[
  // Older orders still include a separate text in their signed version.
  {title:'付费服务协议',body:rules.value?.service,legacyPoints:rules.value?.points},
  {title:'订阅与退款规则',body:rules.value?.refund},
]);
const acceptVersion=computed(()=>rules.value?.digest?rules.value.version+':'+rules.value.digest:rules.value?.version==='cashier-v1'?'cashier-v1':'');
// A newly created order is reported to the parent before its own checkout has finished.
const previewOnly=computed(()=>props.previewOnly && !order.value);
const title=computed(()=>props.purchase?.title||contract.value?.sku.name||props.existingTitle||'原订单');
const quote=computed(()=>props.purchase?.quote ?? contract.value);
const retired=computed(()=>/^E[1-3]$/.test(order.value?.planCode ?? '') || quote.value?.sku.series==='TEAM');
const recharge=computed(()=>!!props.purchase?.rechargePoints || order.value?.type==='POINT_RECHARGE');
const showPayment=computed(()=>!retired.value && !previewOnly.value && !canceling.value && phase.value!=='closed' && !!(props.purchase || order.value));
// Server configuration describes new checkouts. A receipt always overrides that hint.
const issuedChannel=ref<string>();
const channel=computed(()=>issuedChannel.value ?? rules.value?.channel);
const scan=computed(()=>channel.value==='ALIPAY');
const covered=computed(()=>quote.value?.action==='SWITCH' && quote.value.amountFen===0);
const pointsConfirmed=ref(false);
const pointConfirmation=computed(()=>{
  const change=quote.value?.conversion?.points;
  if(!change)return '';
  const shorten=change.balances.some(b=>b.expiresAtMs>change.firstMonthEndMs);
  const tail=change.remainderPoints>0;
  if(!shorten&&!tail)return '';
  return '我确认'+[shorten?'部分原积分的有效期将缩短':'',tail?'不足整月的余款转为 '+change.remainderPoints.toLocaleString('zh-CN')+' 积分':''].filter(Boolean).join('，')+'，在新套餐首个服务月结束时到期。';
});
const pointsReady=computed(()=>!pointConfirmation.value||pointsConfirmed.value);
watch(()=>quote.value?.id,()=>{pointsConfirmed.value=false;});
const canAgree=computed(()=>!retired.value && !previewOnly.value && (covered.value || scan.value || channel.value==='MOCK')
  && !!acceptVersion.value && !!workspace.value && phase.value==='waiting'
  && (order.value ? checked.value : !props.existingId && !!props.purchase));
const frameUrl=ref('');
const amountNote=computed(()=>{
  const q=quote.value;
  if(q?.action==='SWITCH')return covered.value?'确认后立即变更':'折抵后应付金额';
  if(q?.action==='UPGRADE')return '仅支付本期升级差额';
  if(q?.term==='TRIAL')return '7天体验一次支付';
  if(q?.term==='YEAR')return '全年一次支付';
  if(q)return '本次支付1个服务月费用';
  const pack=props.purchase?.rechargePoints;
  return pack?'购买 '+pack.toLocaleString('zh-CN')+' 积分':'';
});
const dialogTitle=computed(()=>{
  if(phase.value==='closed' || (phase.value==='paid' && !recharge.value))return '原订单详情';
  if(processing.value)return '取消订单';
  if(canceling.value)return '取消原订单';
  const action=quote.value?.action;
  if(previewOnly.value) {
    const label=action==='NEXT'?'下期报价':action==='UPGRADE'?'升级补差':'套餐报价';
    return title.value+' · '+label;
  }
  if(title.value==='增购积分'||order.value?.type==='POINT_RECHARGE')return '增购积分';
  if(props.existingId)return '原订单详情';
  return action==='SWITCH'?'确认套餐变更':action==='UPGRADE'?'确认本期升级':action==='NEXT'?'确认下期方案':action==='START'?'确认订阅':'确认订单';
});
const details=computed(()=>{
  if(props.purchase)return props.purchase.details;
  return order.value?.discountLabel?[order.value.discountLabel]:[];
});
const amount=computed(()=>{
  const fen=order.value?.payableFen??props.purchase?.payableFen;
  return fen==null?'—':`¥${(fen/100).toLocaleString('zh-CN',{minimumFractionDigits:2})}`;
});
const expiryLabel=computed(()=>{
  const deadline=Date.parse(order.value?.paymentExpiresAt??'');
  if(!Number.isFinite(deadline))return '';
  return new Intl.DateTimeFormat('zh-CN',{
    timeZone:'Asia/Shanghai',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false,
  }).format(deadline);
});
const alipayPage=computed(()=>active() ? alipayGatewayUrl(payment.value) : undefined);
const countdown=ref('');
watch([()=>frameUrl.value || qr.value || alipayPage.value,()=>order.value?.paymentExpiresAt],([code,deadline],_,onCleanup)=>{
  countdown.value='';
  const until=Date.parse(deadline ?? '');
  if(!code || !Number.isFinite(until))return;
  function tick(){
    const seconds=Math.max(0,Math.ceil((until-Date.now())/1000));
    countdown.value=[Math.floor(seconds/60),seconds%60].map(n=>String(n).padStart(2,'0')).join(':');
  }
  tick();
  const timer=window.setInterval(tick,1000);
  onCleanup(()=>window.clearInterval(timer));
});
const mobileAlipay=computed(()=>{
  if(payment.value?.channel!=='ALIPAY'||!payment.value.codeUrl)return;
  try {
    const url=new URL(payment.value.codeUrl);
    if(url.protocol==='https:'&&!url.username&&!url.password&&!url.port&&['qr.alipay.com','qr.alipaydev.com'].includes(url.hostname))return url.href;
  } catch { /* an unsupported QR payload is not opened as an arbitrary link */ }
});
const placeholder=computed(()=>{
  if(busy.value)return '正在核对原订单…';
  if(expired.value)return '付款已超时，请核对原订单后重试或取消。';
  if(props.existingId&&!checked.value)return '请先核对原订单状态。';
  if(covered.value && agreed.value)return '请点击下方「确认抵扣并生效」。';
  if(rules.value && !scan.value && channel.value!=='MOCK')return order.value?'原订单暂不支持支付宝付款，请核对支付结果或取消原订单。':'支付宝暂不可用';
  if(rules.value&&!acceptVersion.value)return '暂不可付款';
  if(!props.purchase&&!order.value)return '确认商品和报价后可付款。';
  return agreed.value?'暂未取得支付信息，请重试原订单。':'确认协议后可继续付款';
});
const resultLink=computed(()=>({name:'payment-result',query:{order:order.value?.orderId,detail:'1'}}));

function clearCredential() {
  payment.value=undefined;
  frameUrl.value='';
  qr.value='';
}
function finish(next:OrderView, issued=false) {
  const wasProcessing=processing.value;
  const cancelled=next.status==='CLOSED' && (submittingCancel.value || cancelUncertain.value);
  if(next.status!=='PENDING_PAY' || next.cancellationRequested)cancelUncertain.value=false;
  order.value=next;
  checked.value=true;
  window.clearTimeout(expiryTimer);
  window.clearTimeout(pollTimer);
  if(next.status==='PAID'||next.status==='CLOSED') {
    clearCredential();expired.value=false;
    phase.value=next.status==='PAID'?'paid':'closed';
    emit('terminal',next);
    if(cancelled)emit('close');
    void verifyCredit(next);
    return;
  }
  if(processing.value){
    clearCredential();
    canceling.value=true;
    expired.value=false;error.value='';
    if(!wasProcessing){pollCount=0;emit('ordered',next);}
    return;
  }
  // A status read cannot revive a credential. Older servers returned their current
  // time on each closed-attempt check, which may still be ahead of the browser.
  const expiry=Date.parse(next.paymentExpiresAt??'');
  expired.value=next.paymentExpired===true || (expired.value && !issued) || expiry<=Date.now();
  if(expired.value){clearCredential();return;}
  if(Number.isFinite(expiry))expiryTimer=window.setTimeout(()=>{
    window.clearTimeout(pollTimer);
    expired.value=true;clearCredential();
    // Hide the link immediately. Its signed deadline is rounded down to seconds;
    // the subscription quote can still be valid for the rest of that second.
    expiryTimer=window.setTimeout(()=>void checkPayment(),next.type==='POINT_RECHARGE'?0:1000);
  },Math.min(expiry-Date.now()+30,2_147_483_647));
}
function schedulePoll() {
  window.clearTimeout(pollTimer);
  if(!active()||phase.value==='paid'||phase.value==='closed'||pollCount>=185)return;
  const followingCancellation=processing.value||cancelUncertain.value;
  if(!followingCancellation && (canceling.value||expired.value||!(qr.value||alipayPage.value||phase.value==='confirming')))return;
  const delay=followingCancellation ? cancellationReadDelay(pollCount) : Math.min(10_000,2000+pollCount*2000);
  pollTimer=window.setTimeout(()=>{pollCount++;void checkPayment(false);},delay);
}
async function checkPayment(showError=true, savedOnly=false) {
  const id=order.value?.orderId??props.existingId;
  if(!id||busy.value||!active())return;
  window.clearTimeout(pollTimer);
  const version=++readVersion;
  busy.value=showError;
  if(showError)error.value='';
  try {
    // Confirmation needs the saved order, not another synchronous channel query.
    const local=savedOnly || (!showError && (processing.value || cancelUncertain.value));
    const latest=await (local ? getBillOrder(id,lifetime.signal) : checkOrderPayment(id,lifetime.signal));
    if(!active() || version!==readVersion)return;
    if(latest?.orderId!==id)throw new Error('订单信息不一致，请核对原订单。');
    if(latest.status==='PENDING_PAY' && !latest.cancellationRequested) {
      if(processing.value || (cancelUncertain.value && local))return;
      // Only an explicit channel check may allow the owner to retry a lost cancellation.
      cancelUncertain.value=false;
    }
    finish(latest);
    if(showError && !quote.value && latest.type!=='POINT_RECHARGE') {
      const details=getContractOrder(id,lifetime.signal).then(snapshot=>{
        if(active() && snapshot?.id===id)contract.value=snapshot;
      }).catch(()=>{ /* Pricing details may be unavailable on legacy orders. */ });
      if(!canceling.value)await details;
    }
  } catch(failure) {
    if(showError&&active()&&version===readVersion) {
      if(canceling.value)checked.value=false;
      error.value=requestFailure(failure).message;
    }
  } finally { if(version===readVersion){busy.value=false;schedulePoll();} }
}
function agree() { if(!agreed.value&&canAgree.value&&pointsReady.value){agreed.value=true;if(!covered.value)void prepare();} }
async function prepare() {
  if(retired.value||previewOnly.value||!agreed.value||!pointsReady.value||busy.value||canceling.value||!active())return;
  ++readVersion;
  busy.value=true;error.value='';
  try {
    let original=order.value;
    if(!original) {
      if(!props.purchase)return;
      original=await props.purchase.createOrder();
      if(!active())return;
      order.value=original;
      if(retired.value)return;
      emit('ordered',original);
    }
    const latest=await checkOrderPayment(original.orderId,lifetime.signal);
    if(!active())return;
    if(latest.orderId!==original.orderId || latest.payableFen!==original.payableFen) {
      clearCredential();error.value='支付信息与原订单不一致，请核对原订单。';return;
    }
    finish(latest);
    if(latest.status!=='PENDING_PAY'||processing.value)return;
    const result=await prepareCheckout(latest.orderId,lifetime.signal,acceptVersion.value);
    if(!active())return;
    if(result.order.orderId!==original.orderId || result.order.payableFen!==original.payableFen) {
      clearCredential();error.value='支付信息与原订单不一致，请核对原订单。';return;
    }
    if(result.payment)issuedChannel.value=result.payment.channel;
    finish(result.order,!!result.payment && !result.confirming);
    if(result.order.status!=='PENDING_PAY'||processing.value)return;
    phase.value=result.confirming?'confirming':'waiting';
    clearCredential();pollCount=0;
    if(result.confirming||expired.value)return;
    payment.value=result.payment??undefined;
    frameUrl.value=alipayFrameUrl(payment.value,result.alipayQrUrl,result.order.payableFen) ?? '';
    const raw=mobileAlipay.value;
    if(raw&&!expired.value) {
      const data=await (await import('qrcode')).toDataURL(raw,{width:256,margin:1});
      if(active()&&!expired.value)qr.value=data;
    }
    if(payment.value&&!payment.value.mockReady&&!qr.value&&!alipayPage.value&&!expired.value){
      payment.value=undefined;
      error.value='原订单支付信息暂不可用，请重新核对。';
    }
  } catch(failure) {
    if(active()){clearCredential();error.value=requestFailure(failure).message;}
  }
  finally { busy.value=false;schedulePoll(); }
}
function toggleCancel() {
  ++readVersion;
  window.clearTimeout(pollTimer);
  canceling.value=!canceling.value;
  error.value='';
  if(canceling.value) {
    if(!order.value || !checked.value)void checkPayment(true,true);
  } else if(props.cancelOnly && !payment.value) {
    checked.value=false;
    void checkPayment();
  } else schedulePoll();
}
async function cancelOrder() {
  if(!order.value||!canceling.value||!checked.value||processing.value||cancelUncertain.value||busy.value||!active())return;
  ++readVersion;
  window.clearTimeout(expiryTimer);
  window.clearTimeout(pollTimer);
  clearCredential();
  busy.value=true;submittingCancel.value=true;error.value='';
  try {
    const current=order.value;
    const result=await (current.type==='POINT_RECHARGE'?closeRecharge(current.orderId):closeOrder(current.orderId));
    if(!active())return;
    if(result?.orderId!==current.orderId || result.payableFen!==current.payableFen ||
        !(result.status==='PAID'||result.status==='CLOSED'||result.status==='PENDING_PAY' && result.cancellationRequested)){
      cancelUncertain.value=true;
    } else finish(result);
  } catch(failure) {
    if(active()) {
      checked.value=false;
      const problem=requestFailure(failure);
      if(problem.kind==='UNCERTAIN')cancelUncertain.value=true;
      else error.value=problem.message;
    }
  }
  finally {
    busy.value=false;submittingCancel.value=false;
    if(cancelUncertain.value)pollCount=0;
    schedulePoll();
  }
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
  if(user.me?.memberRole==='OWNER' && user.me.tenantId) workspace.value=user.me.tenantName||'个人账户';
  if(props.existingId)void checkPayment(true,!!props.cancelOnly);
});
onBeforeUnmount(()=>{
  if(active() && cancelUncertain.value && order.value)recoverOnClose?.(order.value);
  lifetime.abort();
  window.clearTimeout(pollTimer);
  window.clearTimeout(expiryTimer);
});
</script>

<style scoped>
.cashier { display:grid; grid-template-columns:minmax(0,1fr) 350px; min-height:590px; }
.cashier-order { background:linear-gradient(135deg,color-mix(in srgb,var(--av4-selected) 24%,var(--av4-card)),var(--av4-soft)); padding:25px 30px; min-width:0; overflow-wrap:anywhere; }
.cashier-order > h3 { font-size:21px; font-weight:650; margin:16px 0; }
.cashier-order > p { margin-top:10px; }
.cashier-scope { display:flex; align-items:center; gap:11px; padding-bottom:18px; border-bottom:1px solid var(--av4-line); }
.cashier-scope > span { flex:none; display:grid; place-items:center; width:40px; height:40px; font-size:26px; background:var(--av4-selected); border-radius:12px; color:var(--av4-brand); }
.cashier-scope strong { display:block; font-size:14px; margin-top:4px; }
.cashier-scope small,.cashier-payment small { color:var(--dialog-muted); font-size:11px; }
.cashier-order :deep(.cashier-tag) { flex:none; margin-left:auto; font-size:10px; color:var(--dialog-muted); background:color-mix(in srgb,var(--av4-selected) 42%,transparent); border-radius:5px; padding:2px 7px; }
.cashier-order :deep(.cashier-facts) { display:grid; grid-template-columns:auto 1fr; gap:14px; margin-top:18px; font-size:12px; color:var(--dialog-muted); }
.cashier-order :deep(.cashier-facts dd) { text-align:right; margin:0; font-weight:600; color:var(--dialog-value); }
.cashier-order :deep(.cashier-notice) { font-size:11px; border-top:1px solid var(--av4-line); padding-top:12px; margin-top:18px; color:var(--dialog-muted); line-height:1.85; }
.cashier-order :deep(.cashier-notice h4) { font-weight:600; font-size:12px; color:var(--dialog-value); }
.cashier-order :deep(.cashier-notice dl) { display:grid; grid-template-columns:84px 1fr; gap:6px 9px; margin-top:9px; }
.cashier-order :deep(.cashier-notice dt) { font-weight:600; }
.cashier-order :deep(.cashier-notice dd) { margin:0; }
.cashier-order-id,.cashier-trust { color:var(--dialog-muted); font-size:10px; }
.cashier-payment { padding:25px 26px 19px; text-align:center; border-left:1px solid var(--av4-line); min-width:0; }
.cashier-payment h3 { display:flex; align-items:center; justify-content:space-between; font-size:14px; font-weight:600; }
.cashier-payment h3 small,.cashier-due small:last-child { font-size:10px; font-weight:400; }
.cashier-due { margin:23px 0 18px; }
.cashier-due small { display:block; }
.cashier-amount { font-size:clamp(25px,4vw,37px); letter-spacing:-.8px; line-height:1.5; color:var(--av4-brand); font-weight:650; overflow-wrap:anywhere; }
.cashier-info { display:flex; flex-direction:column; align-items:center; justify-content:center; gap:11px; min-height:240px; color:var(--dialog-muted); border:1px solid var(--av4-line); border-radius:13px; background:color-mix(in srgb,var(--av4-soft) 55%,var(--av4-card)); padding:12px; }
.cashier-info strong { font-size:14px; font-weight:600; }
.cashier-info p { line-height:1.8; font-size:11px; }
.cashier-info b { font-size:15px; }
.cashier-icon { display:grid; place-items:center; font-size:29px; width:55px; height:55px; border-radius:14px; background:var(--av4-selected); color:var(--av4-brand); }
.cashier-outcome .cashier-icon { background:var(--av4-ok-bg); color:var(--av4-ok); border-radius:50%; }
.cashier-agreement { text-align:left; line-height:1.85; color:var(--dialog-muted); font-size:10px; display:flex; align-items:flex-start; gap:8px; margin-top:18px; }
.cashier-agreement input { margin-top:4px; accent-color:var(--av4-brand); flex:none; width:14px; height:14px; }
.points-confirm { color:var(--dialog-value); background:var(--av4-selected); border-radius:8px; padding:10px; font-size:12px; font-weight:600; }
.points-confirm + .terms-confirm { margin-top:9px; }
.cashier-agreement .link-act { display:inline; font-size:inherit; line-height:inherit; padding:0; }
.cashier a:not(.btn-modal-primary) { color:var(--av4-brand); }
.cashier-trust { margin-top:12px; }
/* Reserve the same space for the prompt + deadline as for the QR + scan links. */
.cashier-payment { --code-area:306px; --deadline-row:30px; }
.cashier-info:has(+ .cashier-expiry) { min-height:calc(var(--code-area) - var(--deadline-row)); }
.cashier-expiry { min-height:var(--deadline-row); display:grid; place-items:center; }
.cashier-code { min-height:var(--code-area); scroll-margin-top:clamp(0px,100dvh - 560px,128px); }
.cashier-code img { display:block; margin:0 auto 6px; width:216px; max-width:100%; height:auto; border-radius:13px; border:1px solid var(--av4-line); padding:16px; background:white; }
.alipay-frame { display:grid; place-items:center; margin:auto; width:min(252px,100%); padding:1px; background:white; border:1px solid var(--av4-line); border-radius:13px; }
.alipay-frame iframe { display:block; max-width:100%; border:0; }
.cashier-code a { font-size:11px; }
.cashier-code p { margin:9px 0 4px; font-size:11px; color:var(--dialog-muted); }
.cashier-countdown { display:inline-flex; align-items:center; gap:5px; margin-left:8px; padding:3px 9px; font-size:12px; line-height:20px; border-radius:8px; background:var(--av4-selected); color:var(--av4-brand); }
.cashier-countdown b { font-size:16px; font-variant-numeric:tabular-nums; }
.cashier-countdown.urgent { color:var(--av4-danger); background:color-mix(in srgb,var(--av4-danger) 9%,var(--av4-card)); }
.cashier-error { margin:12px 20px; color:var(--av4-danger); }
.cashier-link { display:inline-flex; align-items:center; justify-content:center; text-decoration:none; }
.cashier-close { margin-inline-end:auto; }
.legacy-appendix { white-space:pre-wrap; margin-top:24px; padding-top:20px; border-top:1px solid var(--el-border-color); }
.jump-payment { display:none; }
@media(min-width:901px) and (max-height:800px) {
  .cashier-payment { padding:10px 20px; }
  .cashier-due { margin:4px 0; }
  .cashier-amount { font-size:30px; line-height:1.25; }
  .cashier-agreement,.cashier-trust { margin-top:8px; }
}
@media(max-width:900px){
  .checkout-modal .jump-payment { display:inline-flex; align-items:center; }
  .cashier { grid-template-columns:1fr; }
  .cashier-order,.cashier-payment { padding:18px 16px; border-left:none; }
  .cashier-order :deep(.cashier-notice dl) { grid-template-columns:72px 1fr; }
  .cashier-payment h3 { margin-bottom:10px; }
  .cashier-agreement,.cashier-agreement .link-act,.cashier-trust { font-size:12px; }
  .cashier-due { margin:12px 0; }
  .cashier-info { min-height:175px; }
}
</style>
