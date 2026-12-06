<template>
  <div v-if="loading" class="acct-card nodata" role="status">正在加载订阅信息…</div>
  <div v-else-if="loadError" class="acct-card nodata"><p class="account-error">{{ loadError }}</p><button class="obtn mt-[18px]" @click="reload">重新加载</button></div>
  <template v-else>
    <section class="acct-card">
      <div class="acct-card__hd"><h2 class="acct-card__t">当前订阅</h2><div class="subscription-links"><router-link v-if="canManage" :to="pointRechargePath" class="acct-card__a">积分充值</router-link><button class="acct-card__a" @click="scrollPlans">变更套餐 <AccountIcon name="arrow-right" /></button></div></div>
      <div class="acct-card__b planhero">
        <p class="planhero__en">CURRENT PLAN</p><p class="planhero__t">{{ sub?.planName || '—' }} {{ englishName(sub?.planCode) }}</p>
        <template v-if="sub?.hasPaidSubscription">
          <p class="planhero__p"><span class="planhero__num">{{ money(currentDisplayPrice) }}</span><span class="planhero__unit">/ {{ agreement.current?.term==='YEAR' ? '年' : '月' }}</span><span v-if="!agreement.current" class="planhero__off">{{ sub.discountLabel }}</span></p>
          <div class="planhero__m">
            <div><p class="planhero__k">计费周期</p><p class="planhero__v">{{ date(sub.periodStart) }} ~ {{ date(sub.periodEnd) }}</p></div>
            <div><p class="planhero__k">剩余天数</p><p class="planhero__v">{{ sub.remainingDays }} 天</p></div>
            <div><p class="planhero__k">续订</p><p class="planhero__v">
              <span v-if="agreement.current || sub.payMethod==='ALIPAY'">手动续订</span>
              <button v-else-if="canManage" class="account-renew" :disabled="renewing" @click="toggleRenew">{{ renewing ? '更新中…' : sub.autoRenew ? '自动续费已开启' : '自动续费已关闭' }} <AccountIcon name="caret" /></button>
              <span v-else>{{ sub.autoRenew ? '自动续费已开启' : '自动续费已关闭' }}</span>
            </p></div>
            <div><p class="planhero__k">支付方式</p><p class="planhero__v">{{ payMethod(sub.payMethod) }}</p></div>
          </div>
        </template>
      </div>
      <div v-if="pendingOrder" class="account-pending-order">
        <p>有一笔待支付订单，应付 {{ money(pendingOrder.payableYuan) }}</p>
        <div v-if="canManage">
          <el-button type="primary" :disabled="busy" @click="resumePayment">继续支付</el-button>
          <el-button type="primary" :disabled="busy" @click="viewPaymentResult(pendingOrder.orderId)">查询支付结果</el-button>
          <el-button type="primary" :disabled="busy" @click="openCancel">取消订单</el-button>
        </div>
      </div>
    </section>
    <section ref="plansRef" class="acct-card">
      <h2 class="acct-card__t">选择适合你的服务方案</h2>
      <div v-if="agreement.current || agreement.next || agreement.outstanding" class="mt-3 space-y-1" role="status">
        <p v-if="agreement.current">当前{{ termLabel(agreement.current.term) }} · {{ agreement.current.monthsGranted }} 个月积分已发放<span v-if="agreement.current.nextGrantAt"> · 下次发放 {{ date(agreement.current.nextGrantAt) }}</span></p>
        <p v-if="agreement.next">已支付下期方案：{{ agreement.next.sku.name }} · {{ termLabel(agreement.next.term) }} · {{ agreement.next.status === 'BLOCKED_CAPACITY' ? '容量待调整，尚未开通' : date(agreement.next.startsAt) + ' 生效' }}</p>
        <p v-if="agreement.outstanding && !agreement.next">{{ agreement.outstanding.status === 'PAYMENT_RECORDED' ? '已付款，正在开通' : '已付款，权益待核对' }} · 不要重复支付。
          <button v-if="canManage" class="link-act" :disabled="busy" @click="reconcile">刷新开通状态</button>
        </p>
      </div>
      <div class="my-4 flex flex-wrap items-center justify-between gap-3">
        <el-radio-group v-model="series" aria-label="套餐系列"><el-radio-button value="PERSONAL">个人工作</el-radio-button><el-radio-button value="TEAM">团队协作</el-radio-button></el-radio-group>
        <el-radio-group v-model="term" aria-label="订阅周期"><el-radio-button value="MONTH">包月</el-radio-button><el-radio-button value="YEAR">包年 · 省 5%</el-radio-button></el-radio-group>
      </div>
      <div class="acct-card__b plancards contract-cards">
        <article v-for="p in visiblePlans" :key="p.code" class="plancard" :class="{ 'plancard--cur': p.code === agreement.current?.sku.code }">
          <span v-if="p.code === agreement.current?.sku.code && term === agreement.current.term" class="plancard__tag">当前套餐</span>
          <h3 class="plancard__t">{{ p.name }}</h3>
          <p class="plancard__p"><span class="plancard__num">{{ money(term === 'YEAR' ? p.yearFen / 1200 : p.monthFen / 100) }}</span><span class="plancard__unit">{{ term === 'YEAR' ? ' /月（折合）' : ' /月' }}</span></p>
          <p v-if="term==='YEAR'" class="plancard__d">一次支付 {{ money(p.yearFen/100) }}，积分按月发放</p>
          <ul class="plancard__ul">
            <li class="plancard__li"><AccountIcon name="check" />每服务月 {{ p.monthlyPoints.toLocaleString('zh-CN') }} 积分</li>
            <li class="plancard__li"><AccountIcon name="check" />{{ p.accounts }} 个广告账户</li>
            <li v-if="p.series==='TEAM'" class="plancard__li"><AccountIcon name="check" />{{ p.members }} 位成员（含所有者）· {{ p.spaces }} 个客户空间</li>
            <li class="plancard__li"><AccountIcon name="check" />商品组合推荐（可跳过）</li>
            <li v-if="p.monitoring" class="plancard__li"><AccountIcon name="check" />盯盘和优化</li>
          </ul>
          <button v-if="canManage" class="planbtn planbtn--primary" :disabled="busy || (redirectTeam(p) ? switchingTeam : !!agreement.next || !!agreement.outstanding)" @click="onPlan(p)">{{ actionLabel(p) }}</button>
        </article>
      </div>
      <p class="acct-hint">新订阅及续订发放的积分在对应服务月内有效。旧合同及已购权益保持不变，套餐不含广告投放费用。</p>
    </section>
    <PaymentBills v-if="canManage" :key="user.me?.tenantId || ''" />
  </template>
  <AccountModal v-if="selectedPlan && !payOpen && !cancelOpen" :title="`${selectedPlan.name} · ${termLabel(term)}`" small :busy="busy" @close="closePlan">
    <label v-if="newTeamCheckout" class="flex items-center gap-2">团队名称
      <el-input v-model="teamName" maxlength="128" placeholder="输入新团队名称" :disabled="busy || !!pendingOrder" />
    </label>
    <p v-if="quoting" role="status">正在核对报价…</p>
    <template v-if="offer">
      <p>本次应付 {{ money(offer.amountFen/100) }}。每服务月 {{ offer.sku.monthlyPoints.toLocaleString('zh-CN') }} 积分。</p>
      <p v-if="offer.newTeamName">付款后开通独立团队「{{ offer.newTeamName }}」，套餐与积分归新团队。</p>
      <p v-else-if="offer.action==='UPGRADE'">即时升级补差，本月补发 {{ offer.bonusPoints.toLocaleString('zh-CN') }} 积分。已发积分和原周期不变。</p>
      <p v-else-if="offer.action==='NEXT'">从 {{ date(offer.startsAt) }} 起生效。当前已付合同不变，不提前发放新周期积分。</p>
      <p v-else>付款并开通后开始计期<span v-if="offer.term==='YEAR'">，积分按月发放</span>。</p>
      <label class="mt-3 flex items-start gap-2"><input v-model="accepted" type="checkbox" :disabled="busy" />
        <span>我已核对本次金额、周期和权益，并同意<a href="/legal/terms" class="link-act" target="_blank" rel="noopener noreferrer">服务协议</a>。</span>
      </label>
    </template>
    <p v-if="error" class="account-error" role="alert">{{ error }}</p>
    <template #footer><button class="btn-modal-ghost" :disabled="busy" @click="closePlan">取消</button><button v-if="newTeamCheckout && !offer" class="btn-modal-primary" :disabled="busy || quoting || !teamName.trim() || !!pendingOrder" @click="requestTeamQuote">{{ quoting ? '核对中…' : '查看报价' }}</button><button v-else class="btn-modal-primary" :disabled="busy || quoting || !offer || !accepted" @click="confirmPlan">{{ busy ? '处理中…' : '确认并支付' }}</button></template>
  </AccountModal>
  <AccountModal v-if="payOpen" title="确认支付" :description="payment?.mockReady ? '演示支付，不会产生真实扣款。' : undefined" small :busy="busy" @close="closePayment">
    <p class="account-payment-amount">应付 {{ money(pendingYuan) }}</p>
    <img v-if="paymentQr" :src="paymentQr" width="220" height="220" class="mx-auto" alt="微信支付二维码" />
    <p v-else-if="safePaymentUrl && !payment?.mockReady" class="acct-hint"><a class="link-act" :href="safePaymentUrl" target="_blank" rel="noopener noreferrer">前往支付</a></p>
    <p v-else-if="!payment?.mockReady" class="acct-hint">支付链接不可用，请查询订单状态。</p>
    <p v-if="error" class="account-error" role="alert">{{ error }}</p>
    <template #footer><button class="btn-modal-ghost" :disabled="busy" @click="closePayment">关闭</button><template v-if="payment?.mockReady && payment.mockNonce"><button class="btn-modal-ghost" :disabled="busy" @click="confirmPay(false)">模拟失败</button><button class="btn-modal-primary" :disabled="busy" @click="confirmPay(true)">{{ busy ? '处理中…' : '确认演示支付' }}</button></template><button v-else class="btn-modal-primary" :disabled="busy" @click="checkPayment">刷新支付状态</button></template>
  </AccountModal>
  <AccountModal v-if="cancelOpen && pendingOrder" title="取消待支付订单" description="确定取消这笔订单？取消后可重新选择套餐，已支付的订阅不受影响。" small :busy="busy" @close="cancelOpen = false"><p v-if="cancelError" class="account-error" role="alert">{{ cancelError }}</p><template #footer><button class="btn-modal-ghost" :disabled="busy" @click="cancelOpen = false">返回</button><button class="btn-modal-primary" :disabled="busy" @click="cancelPending">{{ busy ? '处理中…' : '确认取消订单' }}</button></template></AccountModal>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { pointRechargePath } from '@/features/tenant/accountNavigation';
import { switchWorkspace } from '@/features/tenant/workspaceApi';
import { alipayCheckoutUrl, checkOrderPayment, createPayment, getSubscription, mockComplete, patchAutoRenew, getPendingOrder, closeOrder, type OrderView, type SubscriptionView, type PaymentView } from '@/features/billing/billingApi';
import { listContractSkus,getContracts,quoteContract,checkoutContract,refreshContracts,
  getContractOrder,type ContractSku,type ContractSeries,type ContractTerm,type ContractQuote,type ContractState } from '@/features/billing/contractApi';
import AccountIcon from '@/pages/accounts/AccountIcon.vue';
import AccountModal from '@/pages/accounts/AccountModal.vue';
import { date } from '@/pages/accounts/accountFormat';
import PaymentBills from './PaymentBills.vue';
const user = useUserStore(), route = useRoute(), router = useRouter();
const sub = ref<SubscriptionView | null>(null), plans = ref<ContractSku[]>([]), plansRef = ref<HTMLElement>();
const series=ref<ContractSeries>('PERSONAL'),term=ref<ContractTerm>('MONTH'),agreement=ref<ContractState>({});
const currentDisplayPrice=computed(()=>agreement.value.current
    ? (agreement.value.current.term==='YEAR'?agreement.value.current.sku.yearFen:agreement.value.current.sku.monthFen)/100
    : sub.value?.listPriceYuan);
const offer=ref<ContractQuote>(),accepted=ref(false),quoting=ref(false);
const teamName=ref(''),switchingTeam=ref(false);
const payOpen = ref(false), busy = ref(false), renewing = ref(false), loading = ref(true), loadError = ref(''), error = ref(''), pendingYuan = ref(0), payment = ref<PaymentView>();
const canManage = computed(() => user.me?.memberRole === 'OWNER');
const paymentQr = ref('');
const pendingOrder = ref<OrderView | null>(null), cancelOpen = ref(false), cancelError = ref('');
const paymentChecks = new AbortController();
let paymentStatusTimer: number | undefined;
const aliases: Record<string, string> = { basic: 'P1', pro: 'P2', flagship: 'P3' };
const visiblePlans=computed(()=>plans.value.filter(p=>p.series===series.value));
const selectedPlan = computed(() => canManage.value ? plans.value.find(p => p.code === (aliases[String(route.query.plan)] || route.query.plan)) : undefined);
const newTeamCheckout = computed(() => selectedPlan.value?.series==='TEAM' && agreement.value.workspaceSeries==='PERSONAL');
const safePaymentUrl = computed(() => {
    try {
        const url = new URL(payment.value?.codeUrl || '');
        return ['http:', 'https:'].includes(url.protocol) ? url.href : undefined;
    } catch {
        return undefined;
    }
});
function money(value?: number) { return value == null ? '—' : `¥${value.toLocaleString('zh-CN', { maximumFractionDigits: 2 })}`; }
function englishName(code?: string) { return ({ BASIC: 'Basic', PROFESSIONAL: 'Pro', FLAGSHIP: 'Flagship' } as Record<string, string>)[code || ''] || ''; }
function payMethod(raw?: string | null) {
    const labels: Record<string, string> = { ALIPAY: '支付宝', WECHAT: '微信支付', WX: '微信支付', MOCK: '演示支付', ADMIN: '后台调整' };
    return raw ? labels[raw] ?? raw : '—';
}
function termLabel(value: ContractTerm){return value==='YEAR'?'包年':'包月';}
function redirectTeam(p: ContractSku) { return p.series==='TEAM' && agreement.value.workspaceSeries==='PERSONAL' ? agreement.value.ownedTeamId : null; }
function actionLabel(p: ContractSku) {
    if(redirectTeam(p))return '进入已有团队';
    if(p.series==='TEAM' && agreement.value.workspaceSeries==='PERSONAL')return '开通独立团队';
    const current=agreement.value.current;
    if(current?.sku.code===p.code&&current.term===term.value)return '预约续订';
    if(current?.sku.series===p.series&&current.term===term.value&&current.sku.rank<p.rank)return '查看升级补差';
    return sub.value?.hasPaidSubscription ? '查看下期报价' : '查看订阅报价';
}
async function reload() { loading.value = true; loadError.value = ''; try {
    const owner=canManage.value;
    const [s,p,c,o] = await Promise.all([getSubscription(),listContractSkus(),getContracts(),owner?getPendingOrder():Promise.resolve(null)]);
    sub.value = s;
    if(plans.value.length===0){series.value=c.workspaceSeries||c.current?.sku.series||'PERSONAL';if(c.current)term.value=c.current.term;}
    plans.value = p;
    agreement.value=c;
    pendingOrder.value = o;
    await user.loadMe();
    if (o && canManage.value) void refreshPendingOrder();
}
catch {
    loadError.value = '订阅与账单加载失败，请重试';
}
finally {
    loading.value = false;
} }
function scrollPlans() { plansRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }); }
async function onPlan(p: ContractSku) {
    error.value = '';
    const team=redirectTeam(p);
    if(!team) { teamName.value='';void router.push({ query: { ...route.query, plan: p.code } });return; }
    switchingTeam.value=true;
    try {
        const session=await switchWorkspace(team);
        localStorage.setItem('lynx.token',session.token);
        window.location.assign('/subscription');
    } catch(failure) {
        ElMessage.error(requestFailure(failure).message);
        switchingTeam.value=false;
    }
}
function closePlan() { if (!busy.value)
    void router.push({ query: { ...route.query, plan: undefined } }); }
function resetPayment() {
    payOpen.value = false;
    payment.value = undefined;
    paymentQr.value = '';
}
function closePayment() {
    if (busy.value) return;
    if (route.query.plan) {
        closePlan();
        return;
    }
    resetPayment();
}
async function toggleRenew() { if (!sub.value?.hasPaidSubscription || renewing.value)
    return; renewing.value = true; try {
    await patchAutoRenew(!sub.value.autoRenew);
    const fresh = await getSubscription();
    sub.value = fresh;
    await user.loadMe();
    ElMessage.success(fresh.autoRenew ? '已开启自动续费' : '已关闭自动续费');
}
catch { /* API interceptor reports the failure. */ }
finally {
    renewing.value = false;
} }
async function confirmPlan() {
    const ready=offer.value;
    if (!ready || !accepted.value || busy.value || ready.sku.code!==selectedPlan.value?.code
            || (newTeamCheckout.value && ready.newTeamName!==teamName.value.trim())) return;
    const from = route.fullPath;
    busy.value = true;
    error.value = '';
    try {
        if (pendingOrder.value && pendingOrder.value.orderId !== ready.id) {
            error.value = '请先继续支付或取消已有待支付订单';
            return;
        }
        const order = pendingOrder.value || await checkoutContract(ready);
        pendingOrder.value = order;
        if (route.fullPath === from) await preparePayment(order);
    } catch (failure) {
        error.value = requestFailure(failure).message;
    } finally {
        busy.value = false;
    }
}
async function confirmPay(success: boolean) { const pay = payment.value; if (!pay?.mockReady || !pay.mockNonce || busy.value)
    return; busy.value = true; error.value = ''; try {
    await mockComplete(pay.paymentId, success, pay.mockNonce);
    if(success&&pendingOrder.value&&await showTeamPurchase(pendingOrder.value))return;
    if(success)await refreshContracts().catch(()=>{});
    await reload();
    busy.value = false;
    closePayment();
    ElMessage[success ? 'success' : 'info'](success ? '演示支付成功' : '支付未完成，订单仍待支付');
}
catch {
    error.value = '支付确认失败，请重试';
}
finally {
    busy.value = false;
} }
function viewPaymentResult(orderId: string) {
    void router.push({ name: 'payment-result', query: { order: orderId } });
}
async function preparePayment(order: OrderView) {
    const from = route.fullPath;
    const next = await createPayment(order.orderId);
    if (route.fullPath !== from) return;
    if (next.channel === 'ALIPAY') {
        const checkout = alipayCheckoutUrl(next);
        if (!checkout) {
            await router.replace({ name: 'payment-result', query: { order: order.orderId } });
            return;
        }
        if (route.query.plan) {
            const failure = await router.replace({ query: { ...route.query, plan: undefined } });
            if (failure) return;
        }
        window.location.assign(checkout);
        return;
    }
    paymentQr.value = next.codeUrl?.startsWith('weixin://wxpay/')
        ? await (await import('qrcode')).toDataURL(next.codeUrl, { width: 256 })
        : '';
    pendingYuan.value = order.payableYuan;
    payment.value = next;
    payOpen.value = true;
}
async function resumePayment() { if (!pendingOrder.value || busy.value)
    return; busy.value = true; error.value = ''; try {
    await preparePayment(pendingOrder.value);
}
catch {
    ElMessage.error('支付创建失败，请重试');
}
finally {
    busy.value = false;
} }
function openCancel() {
    cancelError.value = '';
    cancelOpen.value = true;
}
function schedulePaymentCheck(expiresAt?: string | null) {
    window.clearTimeout(paymentStatusTimer);
    const delay = Date.parse(expiresAt ?? '') - Date.now();
    if (delay > 0) paymentStatusTimer = window.setTimeout(checkAfterExpiry, delay + 1_000);
}
function checkAfterExpiry() {
    if (paymentChecks.signal.aborted || !pendingOrder.value) return;
    if (busy.value) {
        paymentStatusTimer = window.setTimeout(checkAfterExpiry, 1_000);
        return;
    }
    void refreshPendingOrder();
}
async function refreshPendingOrder() {
    const id = pendingOrder.value?.orderId;
    if (!id || busy.value || paymentChecks.signal.aborted) return;
    busy.value = true;
    try {
        const result = await checkOrderPayment(id, paymentChecks.signal);
        if (paymentChecks.signal.aborted || pendingOrder.value?.orderId !== id) return;
        if (result.status === 'PENDING_PAY') {
            pendingOrder.value = result;
            schedulePaymentCheck(result.paymentExpiresAt);
        } else {
            if(result.status==='PAID')await refreshContracts().catch(()=>{});
            pendingOrder.value = null;
            cancelOpen.value = false;
            resetPayment();
            await reload();
        }
    } catch { /* The order can still be queried manually. */ }
    finally { busy.value = false; }
}
async function cancelPending() { if (!pendingOrder.value || busy.value)
    return; busy.value = true; cancelError.value = ''; try {
    const result = await closeOrder(pendingOrder.value.orderId);
    if (paymentChecks.signal.aborted) return;
    window.clearTimeout(paymentStatusTimer);
    pendingOrder.value = null;
    cancelOpen.value = false;
    resetPayment();
    await reload();
    if (!paymentChecks.signal.aborted) ElMessage.success(result.status === 'PAID' ? '订单已支付' : '订单已取消');
}
catch (failure) {
    if (!paymentChecks.signal.aborted) cancelError.value = requestFailure(failure).message;
}
finally {
    busy.value = false;
} }
async function checkPayment() {
    if (!pendingOrder.value || busy.value) return;
    busy.value = true;
    error.value = '';
    try {
    const checked = await checkOrderPayment(pendingOrder.value.orderId);
    if(checked.status==='PAID'&&await showTeamPurchase(checked))return;
    if(checked.status==='PAID')await refreshContracts().catch(()=>{});
    await reload();
    if (checked.status !== 'PENDING_PAY') {
        busy.value = false;
        closePayment();
    }
    if (checked.status === 'PAID') ElMessage.success('支付成功');
    else ElMessage.info(checked.status === 'CLOSED' ? '订单已关闭' : '尚未收到支付结果');
}
catch {
    error.value = '暂时无法核对支付结果，请重试';
}
finally {
    busy.value = false;
} }
async function showTeamPurchase(order: OrderView) {
    if(!/^E[1-3]$/.test(order.planCode))return false;
    const quote=await getContractOrder(order.orderId).catch(()=>null);
    if(!quote?.newTeamName)return false;
    resetPayment();
    await router.push({path:'/subscription/payment-result',query:{order:order.orderId,detail:'1'}});
    return true;
}
watch(() => route.query.plan, plan => {
    error.value = '';
    if (!plan && !busy.value) resetPayment();
});
let teamQuoteRequest: AbortController | undefined;
watch([selectedPlan,term,newTeamCheckout,teamName],([plan,cycle,isNewTeam],_previous,onCleanup)=>{
    teamQuoteRequest?.abort();
    offer.value=undefined;accepted.value=false;quoting.value=false;
    if(!plan||pendingOrder.value||isNewTeam)return;
    const request=new AbortController();
    onCleanup(()=>request.abort());
    quoting.value=true;error.value='';
    void quoteContract(plan.code,cycle,request.signal).then(value=>{if(!request.signal.aborted)offer.value=value;})
        .catch(failure=>{if(!request.signal.aborted)error.value=requestFailure(failure).message;})
        .finally(()=>{if(!request.signal.aborted)quoting.value=false;});
});
async function requestTeamQuote() {
    const plan=selectedPlan.value,name=teamName.value.trim();
    if(!plan||!newTeamCheckout.value||!name||busy.value||quoting.value)return;
    const request=new AbortController();
    teamQuoteRequest=request;
    quoting.value=true;error.value='';
    try {
        const q=await quoteContract(plan.code,term.value,request.signal,name);
        if(!request.signal.aborted)offer.value=q;
    } catch(failure) {
        if(!request.signal.aborted)error.value=requestFailure(failure).message;
    } finally {
        if(!request.signal.aborted)quoting.value=false;
    }
}
async function reconcile(){
    if(busy.value)return;busy.value=true;
    try{await refreshContracts();await reload();}catch{ElMessage.error('暂时无法核对开通状态');}
    finally{busy.value=false;}
}
onMounted(reload);
onBeforeUnmount(() => {
    paymentChecks.abort();
    teamQuoteRequest?.abort();
    window.clearTimeout(paymentStatusTimer);
});
</script>

<style scoped>
.subscription-links { display: flex; align-items: center; flex-wrap: wrap; gap: 14px; }
.contract-cards { grid-template-columns: repeat(auto-fit, minmax(min(100%, 210px), 1fr)); }
.account-pending-order .el-button {
    height: 36px;
    padding-inline: 14px;
    border-radius: 8px;
    font-size: 13px;
    font-weight: 600;
    line-height: 1.25;
}
.account-pending-order .el-button:not(:disabled) {
    background-color: var(--el-button-bg-color);
    color: var(--el-button-text-color);
}
.account-pending-order .el-button:not(:disabled):hover { background-color: var(--el-button-hover-bg-color); }
.account-pending-order .el-button + .el-button { margin-left: 0; }
@media (max-width: 639px) {
    .account-pending-order .el-button {
        height: 40px;
        padding-inline: 12px;
    }
}
</style>
