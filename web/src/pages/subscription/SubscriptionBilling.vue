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
          <el-button type="primary" :disabled="busy" @click="openPending(false)">继续支付</el-button>
          <el-button type="primary" :disabled="busy" @click="viewPaymentResult(pendingOrder.orderId)">查询支付结果</el-button>
          <el-button type="primary" :disabled="busy" @click="openPending(true)">取消订单</el-button>
        </div>
      </div>
    </section>
    <section ref="plansRef" class="acct-card">
      <h2 class="acct-card__t">选择适合你的服务方案</h2>
      <div v-if="agreement.current || agreement.next || agreement.outstanding" class="mt-3 space-y-1" role="status">
        <p v-if="agreement.current">当前{{ termLabel(agreement.current.term) }} · {{ agreement.current.monthsGranted }} 个月积分已发放<span v-if="agreement.current.nextGrantAt"> · 下次发放 {{ date(agreement.current.nextGrantAt) }}</span></p>
        <p v-if="agreement.next">已支付下期方案：{{ agreement.next.sku.name }} · {{ termLabel(agreement.next.term) }} · {{ agreement.next.status === 'BLOCKED_CAPACITY' ? '容量待调整，尚未开通' : date(agreement.next.startsAt) + ' 生效' }}</p>
        <div v-if="canManage && agreement.next?.scheduledChange" class="subscription-links">
          <button class="link-act" :disabled="!!manageBusy" @click="editScheduledRetention">调整保留名单</button>
          <button v-if="agreement.next.status === 'BLOCKED_CAPACITY' || Date.parse(agreement.next.startsAt) > Date.now()"
            class="link-act" :disabled="!!manageBusy" @click="requestCancellation">申请撤销下期方案</button>
        </div>
        <p v-if="agreement.outstanding?.status === 'CANCEL_REQUESTED'">下期方案已停止开通，退款按原订单审核。
          <button v-if="canManage" class="link-act" @click="viewPaymentResult(agreement.outstanding.id, true)">查看撤销进度</button>
        </p>
        <p v-else-if="agreement.outstanding && !agreement.next">{{ agreement.outstanding.status === 'PAYMENT_RECORDED' ? '已付款，正在开通' : '已付款，权益待核对' }} · 不要重复支付。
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
    <PaymentBills v-if="canManage" :key="user.me?.tenantId || ''" :refresh-key="billRefresh" @terminal="orderTerminal" />
  </template>
  <UnifiedCheckout v-if="checkoutOrder || selectedPlan" :key="checkoutOrder || selectedPlan?.code"
    :existing-id="checkoutOrder" :cancel-only="checkoutCancel" :purchase="checkoutOrder ? undefined : purchase"
    @close="closeCheckout" @ordered="rememberOrder" @terminal="orderTerminal">
    <template v-if="!checkoutOrder">
      <label v-if="newTeamCheckout" class="flex items-center gap-2">团队名称
        <el-input v-model="teamName" maxlength="128" placeholder="输入新团队名称" :disabled="!!pendingOrder || quoting" />
      </label>
      <button v-if="newTeamCheckout && !offer" type="button" class="obtn"
        :disabled="quoting || !teamName.trim() || !!pendingOrder" @click="requestTeamQuote">查看报价</button>
      <template v-if="downgrade && draftOptions && !offer">
        <RetentionPicker v-model="draftRetention" :options="draftOptions" :disabled="quoting" />
        <button type="button" class="obtn" :disabled="quoting" @click="requestDowngradeQuote">核对保留名单并报价</button>
      </template>
      <p v-if="quoting" role="status">正在核对报价…</p>
      <p v-if="error" class="account-error" role="alert">{{ error }}</p>
      <p v-if="pendingOrder && !offer">请先处理已有的待支付订单。</p>
    </template>
  </UnifiedCheckout>
  <el-dialog v-model="manageOpen" title="下期保留名单" width="min(620px, 94vw)" :close-on-click-modal="false">
    <RetentionPicker v-if="manageOptions" v-model="scheduledRetention" :options="manageOptions" :disabled="!!manageBusy" />
    <p v-if="manageBusy === 'load'" role="status">正在读取当前资源…</p>
    <p v-if="manageError" class="account-error" role="alert">{{ manageError }}</p>
    <template #footer>
      <el-button :disabled="!!manageBusy" @click="manageOpen = false">关闭</el-button>
      <el-button v-if="manageOptions" type="primary" :loading="manageBusy === 'save'" :disabled="!!manageBusy"
        @click="saveRetention">保存保留名单</el-button>
    </template>
  </el-dialog>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { pointRechargePath } from '@/features/tenant/accountNavigation';
import { switchWorkspace } from '@/features/tenant/workspaceApi';
import { getSubscription, patchAutoRenew, getPendingOrder, type OrderView, type SubscriptionView } from '@/features/billing/billingApi';
import { listContractSkus,getContracts,quoteContract,checkoutContract,refreshContracts,
  getRetentionOptions,getScheduledRetention,saveScheduledRetention,cancelScheduledContract,
  type ContractSku,type ContractSeries,type ContractTerm,type ContractQuote,type ContractState,
  type RetentionChoice,type RetentionOptions } from '@/features/billing/contractApi';
import type { CheckoutPurchase } from '@/features/billing/checkoutApi';
import AccountIcon from '@/pages/accounts/AccountIcon.vue';
import { date } from '@/pages/accounts/accountFormat';
import PaymentBills from './PaymentBills.vue';
import UnifiedCheckout from './UnifiedCheckout.vue';
import RetentionPicker from './RetentionPicker.vue';

const user=useUserStore(),route=useRoute(),router=useRouter();
const sub=ref<SubscriptionView|null>(null), plans=ref<ContractSku[]>([]), plansRef=ref<HTMLElement>();
const series=ref<ContractSeries>('PERSONAL'),term=ref<ContractTerm>('MONTH'),agreement=ref<ContractState>({});
const currentDisplayPrice=computed(()=>agreement.value.current
  ? (agreement.value.current.term==='YEAR'?agreement.value.current.sku.yearFen:agreement.value.current.sku.monthFen)/100
  : sub.value?.listPriceYuan);
const offer=ref<ContractQuote>(),quoting=ref(false),teamName=ref(''),switchingTeam=ref(false);
const busy=ref(false),renewing=ref(false),loading=ref(true),loadError=ref(''),error=ref('');
const canManage=computed(()=>user.me?.memberRole==='OWNER');
const pendingOrder=ref<OrderView|null>(null),checkoutOrder=ref<string>(),checkoutCancel=ref(false),billRefresh=ref(0);
const aliases:Record<string,string>={basic:'P1',pro:'P2',flagship:'P3'};
const visiblePlans=computed(()=>plans.value.filter(p=>p.series===series.value));
const selectedPlan=computed(()=>canManage.value?plans.value.find(p=>p.code===(aliases[String(route.query.plan)]||route.query.plan)):undefined);
const newTeamCheckout=computed(()=>selectedPlan.value?.series==='TEAM'&&agreement.value.workspaceSeries==='PERSONAL');
const downgrade=computed(()=>{
  const target=selectedPlan.value, current=agreement.value.current;
  return !!target&&!!current&&target.series===current.sku.series&&target.rank<current.sku.rank;
});
const emptyRetention=():RetentionChoice=>({ accounts:[],members:[],spaces:[] });
const draftOptions=ref<RetentionOptions>(), draftRetention=ref<RetentionChoice>(emptyRetention());
const manageOpen=ref(false), manageOptions=ref<RetentionOptions>(), scheduledRetention=ref<RetentionChoice>(emptyRetention());
const manageOrder=ref<string>(), manageError=ref(''),manageBusy=ref<'load'|'save'|'cancel'>();
function initialRetention(value:RetentionOptions):RetentionChoice{
  const choose=(key:keyof RetentionChoice)=>value[key].filter(x=>x.required
    ||(value.saved ? value.saved[key].includes(x.id) : value[key].length<=value.target[key])).map(x=>x.id);
  return { accounts:choose('accounts'),members:choose('members'),spaces:choose('spaces') };
}
const purchase=computed<CheckoutPurchase|undefined>(()=>{
  const q=offer.value;
  if(!q||q.sku.code!==selectedPlan.value?.code||(newTeamCheckout.value&&q.newTeamName!==teamName.value.trim()))return;
  const details=[q.term==='YEAR'?'包年 · 积分按月发放':'包月',`每服务月 ${q.sku.monthlyPoints.toLocaleString('zh-CN')} 积分`,
    `${q.sku.accounts} 个广告账户${q.sku.series==='TEAM'?' · '+q.sku.members+' 位成员':''}`];
  if(q.newTeamName)details.push(`付款后开通独立团队「${q.newTeamName}」，套餐与积分归新团队。`);
  else if(q.action==='UPGRADE')details.push(`即时升级补差，本月补发 ${q.bonusPoints.toLocaleString('zh-CN')} 积分。原周期不变。`);
  else if(q.action==='NEXT')details.push(`从 ${date(q.startsAt)} 起生效，当前合同不变。`);
  else details.push('付款开通后开始计期。');
  if(downgrade.value)details.push('生效前须完成保留名单内的容量调整，未完成则暂不启用下期权益。');
  return {key:q.id,title:q.sku.name,payableFen:q.amountFen,details,createOrder:()=>checkoutContract(q)};
});
function money(value?:number){return value==null?'—':`¥${value.toLocaleString('zh-CN',{maximumFractionDigits:2})}`;}
function englishName(code?:string){return ({BASIC:'Basic',PROFESSIONAL:'Pro',FLAGSHIP:'Flagship'} as Record<string,string>)[code||'']||'';}
function payMethod(raw?:string|null){
  const labels:Record<string,string>={ALIPAY:'支付宝',WECHAT:'微信支付',WX:'微信支付',MOCK:'演示支付',ADMIN:'后台调整'};
  return raw?labels[raw]??raw:'—';
}
function termLabel(value:ContractTerm){return value==='YEAR'?'包年':'包月';}
function redirectTeam(p:ContractSku){return p.series==='TEAM'&&agreement.value.workspaceSeries==='PERSONAL'?agreement.value.ownedTeamId:null;}
function actionLabel(p:ContractSku){
  if(redirectTeam(p))return '进入已有团队';
  if(p.series==='TEAM'&&agreement.value.workspaceSeries==='PERSONAL')return '开通独立团队';
  const current=agreement.value.current;
  if(current?.sku.code===p.code&&current.term===term.value)return '预约续订';
  if(current?.sku.series===p.series&&current.term===term.value&&current.sku.rank<p.rank)return '查看升级补差';
  return sub.value?.hasPaidSubscription?'查看下期报价':'查看订阅报价';
}
async function reload(){
  loading.value=true;loadError.value='';
  try {
    const [s,p,c,o]=await Promise.all([getSubscription(),listContractSkus(),getContracts(),canManage.value?getPendingOrder():Promise.resolve(null)]);
    sub.value=s;
    if(!plans.value.length){series.value=c.workspaceSeries||c.current?.sku.series||'PERSONAL';if(c.current)term.value=c.current.term;}
    plans.value=p;agreement.value=c;pendingOrder.value=o;
    await user.loadMe();
  } catch { loadError.value='订阅与账单加载失败，请重试'; }
  finally { loading.value=false; }
}
function scrollPlans(){plansRef.value?.scrollIntoView({behavior:'smooth',block:'start'});}
async function onPlan(p:ContractSku){
  error.value='';
  const team=redirectTeam(p);
  if(!team){
    if(pendingOrder.value){openPending(false);return;}
    teamName.value='';void router.push({query:{...route.query,plan:p.code}});return;
  }
  switchingTeam.value=true;
  try {
    const session=await switchWorkspace(team);
    localStorage.setItem('lynx.token',session.token);
    window.location.assign('/subscription');
  } catch(failure){ElMessage.error(requestFailure(failure).message);switchingTeam.value=false;}
}
function closeCheckout(){
  checkoutOrder.value=undefined;checkoutCancel.value=false;
  if(route.query.plan)void router.replace({query:{...route.query,plan:undefined}});
}
function openPending(cancel:boolean){
  if(!pendingOrder.value)return;
  checkoutCancel.value=cancel;checkoutOrder.value=pendingOrder.value.orderId;
}
function rememberOrder(order:OrderView){if(order.status==='PENDING_PAY')pendingOrder.value=order;}
function viewPaymentResult(orderId:string,detail=false){void router.push({name:'payment-result',query:{order:orderId,detail:detail?'1':undefined}});}
async function editScheduledRetention(){
  const id=agreement.value.next?.id;
  if(!id||manageBusy.value)return;
  manageOpen.value=true;manageOrder.value=id;manageOptions.value=undefined;manageError.value='';manageBusy.value='load';
  try {
    const result=await getScheduledRetention(id);
    manageOptions.value=result;scheduledRetention.value=initialRetention(result);
  } catch(failure){manageError.value=requestFailure(failure).message;}
  finally {manageBusy.value=undefined;}
}
async function saveRetention(){
  const id=manageOrder.value;
  if(!id||manageBusy.value)return;
  manageBusy.value='save';manageError.value='';
  try {
    agreement.value=await saveScheduledRetention(id,scheduledRetention.value);
    manageOpen.value=false;
  } catch(failure){manageError.value=requestFailure(failure).message;}
  finally {manageBusy.value=undefined;}
}
async function requestCancellation(){
  const id=agreement.value.next?.id;
  if(!id||manageBusy.value)return;
  manageBusy.value='cancel';
  try {
    try { await ElMessageBox.confirm('下期方案将停止开通，本期权益不变。退款由平台核对原订单后另行处理。','撤销已付款的下期方案',
      { confirmButtonText:'提交撤销',cancelButtonText:'返回',type:'warning' }); }
    catch { return; }
    if(agreement.value.next?.id!==id)return;
    await cancelScheduledContract(id);
    await reload();
    ElMessage.success('已提交撤销，退款待核对');
  } catch(failure){ElMessage.error(requestFailure(failure).message);}
  finally {manageBusy.value=undefined;}
}
async function orderTerminal(order:OrderView){
  if(pendingOrder.value?.orderId===order.orderId)pendingOrder.value=null;
  billRefresh.value++;
  if(order.status==='PAID'&&order.type!=='POINT_RECHARGE') {
    try {
      agreement.value=await refreshContracts();
      sub.value=await getSubscription();
      await user.loadMe();
    } catch { /* Payment is confirmed; the original order retains fulfillment status. */ }
  }
}
async function toggleRenew(){
  if(!sub.value?.hasPaidSubscription||renewing.value)return;
  renewing.value=true;
  try {
    await patchAutoRenew(!sub.value.autoRenew);sub.value=await getSubscription();await user.loadMe();
    ElMessage.success(sub.value.autoRenew?'已开启自动续费':'已关闭自动续费');
  } catch { /* API reports failure. */ } finally { renewing.value=false; }
}
let teamQuoteRequest:AbortController|undefined;
watch([selectedPlan,term,newTeamCheckout,teamName,downgrade],([plan,cycle,isNewTeam,_name,isDowngrade],_previous,onCleanup)=>{
  teamQuoteRequest?.abort();
  offer.value=undefined;draftOptions.value=undefined;quoting.value=false;error.value='';
  if(!plan||pendingOrder.value||isNewTeam)return;
  const request=new AbortController();
  onCleanup(()=>request.abort());
  quoting.value=true;
  if(isDowngrade){
    void getRetentionOptions(plan.code,request.signal)
      .then(value=>{if(!request.signal.aborted){draftOptions.value=value;draftRetention.value=initialRetention(value);}})
      .catch(failure=>{if(!request.signal.aborted)error.value=requestFailure(failure).message;})
      .finally(()=>{if(!request.signal.aborted)quoting.value=false;});
    return;
  }
  void quoteContract(plan.code,cycle,request.signal).then(value=>{if(!request.signal.aborted)offer.value=value;})
    .catch(failure=>{if(!request.signal.aborted)error.value=requestFailure(failure).message;})
    .finally(()=>{if(!request.signal.aborted)quoting.value=false;});
});
async function requestDowngradeQuote(){
  const plan=selectedPlan.value;
  if(!plan||!downgrade.value||!draftOptions.value||quoting.value)return;
  const request=new AbortController();
  teamQuoteRequest=request;quoting.value=true;error.value='';
  try{
    const q=await quoteContract(plan.code,term.value,request.signal,undefined,draftRetention.value);
    if(!request.signal.aborted)offer.value=q;
  }catch(failure){if(!request.signal.aborted)error.value=requestFailure(failure).message;}
  finally{if(!request.signal.aborted)quoting.value=false;}
}
async function requestTeamQuote(){
  const plan=selectedPlan.value,name=teamName.value.trim();
  if(!plan||!newTeamCheckout.value||!name||quoting.value||pendingOrder.value)return;
  const request=new AbortController();
  teamQuoteRequest=request;
  quoting.value=true;error.value='';
  try {
    const q=await quoteContract(plan.code,term.value,request.signal,name);
    if(!request.signal.aborted)offer.value=q;
  } catch(failure){if(!request.signal.aborted)error.value=requestFailure(failure).message;}
  finally{if(!request.signal.aborted)quoting.value=false;}
}
async function reconcile(){
  if(busy.value)return;busy.value=true;
  try{await refreshContracts();await reload();}catch{ElMessage.error('暂时无法核对开通状态');}
  finally{busy.value=false;}
}
onMounted(reload);
onBeforeUnmount(()=>teamQuoteRequest?.abort());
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
