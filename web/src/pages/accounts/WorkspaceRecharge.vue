<template>
  <template v-if="embedded">
    <UnifiedCheckout v-if="checkoutMode" :purchase="checkoutMode==='new'?purchase:undefined"
      :usable="balance!=null && balance>0" :existing-id="checkoutId" existing-title="增购积分" :cancel-only="checkoutMode==='cancel'"
      @close="emit('close')" @ordered="rememberOrder" @terminal="orderTerminal">
      <template #default="{ locked }">
        <div class="pack-context"><span>当前套餐：{{ planName }}</span><span>可用 {{ balance == null ? '—' : number(balance) }} 积分</span></div>
        <h4>选择积分包</h4>
        <el-radio-group v-model="selected" class="options pack-options" aria-label="增购档位" :disabled="locked || !!order" @change="openNew">
          <el-radio v-for="option in options" :key="option.code" :value="option.code" border>
            <span class="option-points">{{ number(option.points) }}<small> 积分</small></span>
            <span class="option-amount">¥{{ (option.priceFen/100).toLocaleString('zh-CN',{minimumFractionDigits:2}) }}</span>
            <small>约{{ Math.floor(option.points/2400) }}条基础20秒视频</small>
          </el-radio>
        </el-radio-group>
        <template v-if="selectedOption">
          <dl class="cashier-facts">
            <dt>本次增加</dt><dd>{{ number(selectedOption.points) }} 积分</dd>
            <template v-if="balance!=null && balance<0">
              <dt>优先抵扣欠分</dt><dd>{{ number(Math.min(-balance,selectedOption.points)) }} 积分</dd>
              <dt>预计抵扣后余额</dt><dd>{{ number(balance+selectedOption.points) }} 积分</dd>
            </template>
            <dt>积分有效期</dt><dd>购买成功到账起{{ selectedOption.validityMonths }}个自然月</dd>
            <dt>基础视频参考量</dt><dd>{{ Math.floor(selectedOption.points/2400) }}条20秒720p视频（标准版纯输出）</dd>
          </dl>
          <div class="cashier-notice">
            <h4>购买须知</h4>
            <dl>
              <dt>{{ selectedOption.validityMonths }}个月有效</dt><dd>到账起{{ selectedOption.validityMonths }}个自然月；停订不暂停有效期。</dd>
              <dt>需有效订阅</dt><dd>停订期间不能使用；充值先抵欠分，实际以到账后可用积分为准。</dd>
              <dt>仅增加积分</dt><dd>不增加广告账户和成员，不延长订阅期限。</dd>
            </dl>
          </div>
        </template>
      </template>
    </UnifiedCheckout>
    <AccountModal v-else title="增购积分" @close="emit('close')">
      <p v-if="loading">正在核对套餐和余额…</p>
      <p v-else-if="loadError" role="alert">{{ loadError }} <button class="link-act" @click="load">重试</button></p>
      <p v-else>当前无法增购。仅在有效正式订阅期内可购买和使用增购积分。</p>
    </AccountModal>
  </template>
  <div v-else class="recharge-page" v-loading="loading">
    <section v-if="balance != null" class="acct-card recharge-balance" aria-label="工作空间积分余额">
      <span>可用积分</span>
      <strong>{{ number(balance) }}</strong>
      <span v-if="balance < 0" class="amount-error">欠 {{ number(-balance) }} 积分，充值将优先抵扣</span>
    </section>
    <section v-if="loadError" class="acct-card recharge-state">
      <p class="amount-error" role="alert">{{ loadError }}</p>
      <el-button @click="load">重新加载</el-button>
    </section>
    <section v-if="!loading && !loadError && order" class="acct-card checkout">
      <h2 class="acct-card__t">{{ order.cancellationRequested ? '充值订单取消处理中' : '待支付充值订单' }}</h2>
      <p>应付 ¥{{ number(order.payableYuan) }}</p>
      <p v-if="order.discountLabel">{{ order.discountLabel }}</p>
      <div class="recharge-actions">
        <el-button class="recharge-primary" type="primary" @click="openPending(false)">{{ order.cancellationRequested ? '查看取消进度' : '继续付款' }}</el-button>
        <el-button v-if="!order.cancellationRequested" @click="openPending(true)">取消订单</el-button>
      </div>
    </section>
    <section v-if="!loadError && options.length" class="acct-card" aria-labelledby="recharge-amount">
      <h2 id="recharge-amount" class="acct-card__t">充值套餐</h2>
      <div class="recharge-grid">
        <div class="recharge-options">
          <el-radio-group v-model="selected" class="options" aria-labelledby="recharge-amount">
            <el-radio v-for="option in options" :key="option.code" :value="option.code" border>
              <span class="option-amount">¥{{ number(option.priceFen / 100) }}</span>
              <span class="option-points">{{ number(option.points) }} 积分</span>
            </el-radio>
          </el-radio-group>
        </div>
        <div class="recharge-summary">
          <h3>订单预览</h3>
          <dl aria-live="polite">
            <div><dt>应付金额</dt><dd>{{ selectedOption ? `¥${number(selectedOption.priceFen / 100)}` : '—' }}</dd></div>
            <div><dt>充值积分</dt><dd class="summary-points">{{ selectedOption ? number(selectedOption.points) : '—' }}</dd></div>
            <div><dt>有效期</dt><dd>{{ selectedOption ? `到账起 ${selectedOption.validityMonths} 个自然月` : '—' }}</dd></div>
          </dl>
          <div class="summary-action">
            <p v-if="order" class="payment-note">请先处理上方的待支付订单。</p>
            <p v-else-if="availability === 'PAID_SUBSCRIPTION_REQUIRED'" class="payment-note">开通正式套餐后可充值。</p>
            <el-button class="recharge-primary" type="primary" :disabled="!selectedOption || !!order || availability !== 'AVAILABLE'"
              @click="openNew">去支付</el-button>
          </div>
        </div>
      </div>
    </section>
    <section v-else-if="!loading && !loadError && !order && availability === 'DISABLED'" class="acct-card recharge-state">
      <p>积分充值暂未开放。</p>
    </section>
    <section class="acct-card recharge-history">
      <h2 class="acct-card__t">充值记录</h2>
      <PointLedgerTable :fetch-page="workspacePointHistory" :refresh-key="ledgerRefresh" show-date-filter recharge-only />
    </section>
    <UnifiedCheckout v-if="checkoutMode" :purchase="checkoutMode==='new'?purchase:undefined"
      :existing-id="checkoutId" existing-title="积分充值" :cancel-only="checkoutMode==='cancel'"
      @close="closeCheckout" @ordered="rememberOrder" @terminal="orderTerminal" />
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import PointLedgerTable from '@/components/PointLedgerTable.vue';
import { workspaceOverview, workspacePointHistory } from '@/features/tenant/workspaceApi';
import { useQueryClient } from '@tanstack/vue-query';
import { createRecharge, getRechargeCatalog, type OrderView, type RechargeCatalog, type RechargeOption } from '@/features/billing/billingApi';
import type { CheckoutPurchase } from '@/features/billing/checkoutApi';
import AccountModal from './AccountModal.vue';
import { useCancellationRefresh } from '@/features/billing/useCancellationRefresh';
import UnifiedCheckout from '@/pages/subscription/UnifiedCheckout.vue';

const options=ref<RechargeOption[]>([]),order=ref<OrderView>(),selected=ref('');
const props=defineProps<{embedded?:boolean;planName?:string}>();
const emit=defineEmits<{close:[];ordered:[order:OrderView];terminal:[order:OrderView]}>();
const queries=useQueryClient();
const availability=ref<RechargeCatalog['availability']>(),balance=ref<number>();
const loading=ref(true),loadError=ref(''),ledgerRefresh=ref(0);
const checkoutMode=ref<'new'|'resume'|'cancel'>(),checkoutId=ref<string>(),purchase=ref<CheckoutPurchase>();
let requestKey:string|undefined,requestCode:string|undefined,active=true;
const selectedOption=computed(()=>options.value.find(item=>item.code===selected.value));
const number=(value:number)=>value.toLocaleString('zh-CN',{maximumFractionDigits:4});
function openNew(){
  const option=selectedOption.value;
  if(!option||order.value||availability.value!=='AVAILABLE')return;
  if(requestCode!==option.code)requestKey=undefined;
  requestCode=option.code;
  const key=requestKey??=crypto.randomUUID();
  purchase.value={key,rechargePoints:option.points,title:'增购积分',payableFen:option.priceFen,
    details:[`购买 ${number(option.points)} 积分 · 到账起 ${option.validityMonths} 个自然月有效`,'需有效正式订阅，停订不暂停有效期。不增加套餐容量，不延长服务期。'],
    createOrder:()=>createRecharge(option.code,key)};
  checkoutMode.value='new';checkoutId.value=undefined;
}
function openPending(cancel:boolean){
  if(!order.value)return;
  checkoutId.value=order.value.orderId;checkoutMode.value=cancel || order.value.cancellationRequested ? 'cancel':'resume';
}
function closeCheckout(){checkoutMode.value=undefined;checkoutId.value=undefined;purchase.value=undefined;}
function rememberOrder(updated:OrderView){
  if(updated.status==='PENDING_PAY')order.value=updated;
  if(updated.cancellationRequested)emit('ordered',updated);
}
useCancellationRefresh(()=>!checkoutMode.value && order.value?.cancellationRequested ? order.value.orderId : undefined,orderTerminal);
function orderTerminal(updated:OrderView){
  if(order.value?.orderId===updated.orderId)order.value=undefined;
  requestKey=undefined;requestCode=undefined;
  if(updated.status==='PAID'){
    ledgerRefresh.value++;
    void refreshBalance();
    void queries.invalidateQueries({queryKey:['account-header-balance']});
  }
  emit('terminal',updated);
}
async function refreshBalance(){
  try{const overview=await workspaceOverview();if(active)balance.value=overview.wallet?.available;}
  catch{ /* Catalog can still be displayed. */ }
}
async function load(){
  loading.value=true;loadError.value='';
  try {
    const catalog=await getRechargeCatalog();
    if(!active)return;
    availability.value=catalog.availability;options.value=catalog.options;selected.value=(props.embedded ? options.value.find(item=>item.points===28800)?.code : undefined) ?? options.value[0]?.code ?? '';
    order.value=catalog.pending??undefined;
    if(props.embedded){
      if(order.value)openPending(false);
      else openNew();
    }
  } catch(error){loadError.value=requestFailure(error).message;}
  finally{loading.value=false;}
}
onMounted(()=>{void load();void refreshBalance();});
onBeforeUnmount(()=>{active=false;});
</script>

<style scoped>
.recharge-page { min-height: 155px; }
.recharge-page .recharge-balance {
  display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px 14px;
  padding-block: 18px; background: rgb(var(--c-primary-soft) / .65);
}
.recharge-balance strong { color: rgb(var(--c-primary-ink)); font-size: 26px; font-variant-numeric: tabular-nums; }
.balance-scope { margin-left: auto; color: var(--el-text-color-secondary); font-size: 13px; }
.recharge-grid { display: grid; gap: 20px; margin-top: 20px; }
.options { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); align-items: stretch; gap: 10px; }
.options :deep(.el-radio) {
  position: relative; display: flex; align-items: flex-start; min-width: 0; height: auto; min-height: 88px;
  margin: 0; padding: 14px 10px; border: 1px solid rgb(var(--c-border)); border-radius: 14px;
  background: rgb(var(--c-primary-soft-3)); white-space: normal;
}
.options :deep(.el-radio.is-checked) {
  border-color: transparent; background: linear-gradient(110deg, rgb(var(--c-primary-active)), #5d4ad4 65%, #824bc7);
}
.options :deep(.el-radio:has(:focus-visible)) { outline: 2px solid rgb(var(--c-primary)); outline-offset: 2px; }
.options :deep(.el-radio__input) { position: absolute; top: 11px; right: 9px; }
.options :deep(.el-radio__inner) { border: 1px solid rgb(var(--c-primary-ink) / .35); }
.options :deep(.el-radio.is-checked .el-radio__inner) { background: transparent; border-color: #fff; }
.options :deep(.el-radio__label) { min-width: 0; padding-left: 0; overflow-wrap: anywhere; }
.option-amount, .option-points { display: block; }
.option-amount { padding-right: 16px; color: rgb(var(--c-primary-ink)); font-size: 17px; font-weight: 700; line-height: 1.2; font-variant-numeric: tabular-nums; }
.option-points { margin-top: 7px; font-weight: 600; }
.options :deep(.el-radio.is-checked .el-radio__label),
.options :deep(.el-radio.is-checked .option-amount) { color: #fff; }
.recharge-summary {
  display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: end; gap: 12px 20px;
  padding: 16px 20px; border: 1px solid var(--el-border-color-lighter); border-radius: 14px; background: #f8f7fe;
}
.recharge-summary h3 { grid-column: 1 / -1; margin: 0; font-size: 15px; font-weight: 700; }
.recharge-summary dl { display: flex; flex-wrap: wrap; gap: 12px 36px; margin: 0; }
.recharge-summary dl div { display: grid; gap: 4px; }
.recharge-summary dt, .payment-note { color: var(--el-text-color-secondary); font-size: 13px; }
.recharge-summary dd { margin: 0; font-size: 19px; font-weight: 700; font-variant-numeric: tabular-nums; }
.summary-points { color: rgb(var(--c-primary-ink)); }
.summary-action { display: grid; justify-items: end; gap: 8px; }
.summary-action .el-button { min-width: 140px; }
.payment-note { margin: 0; line-height: 1.5; }
.recharge-state, .checkout { display: grid; gap: 12px; justify-items: start; }
.recharge-state p, .checkout p { margin: 0; }
.recharge-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.recharge-actions :deep(.el-button) { margin-left: 0; }
.recharge-primary {
  padding-inline: 16px; border-radius: 10px; font-size: 14px; font-weight: 600;
  background-color: var(--el-button-bg-color); color: var(--el-button-text-color);
}
.recharge-primary:not(:disabled):hover { background-color: var(--el-button-hover-bg-color); }
.recharge-primary:disabled { background-color: var(--el-button-disabled-bg-color); }
.amount-error { color: var(--el-color-danger); margin: 8px 0 0; font-size: 13px; }
.recharge-history h2 { margin-bottom: 16px; }
.recharge-history :deep(.el-date-editor) { flex: 0 1 280px; }
@media (max-width: 880px) {
  .balance-scope { margin-left: 0; }
}
@media (max-width: 560px) {
  .options { grid-template-columns: 1fr; }
  .recharge-summary { grid-template-columns: minmax(0, 1fr); }
  .summary-action { justify-items: stretch; }
}
.pack-context { display:flex; justify-content:space-between; flex-wrap:wrap; gap:8px; margin:14px 0; color:var(--av4-muted); font-size:12px; }
.pack-context ~ h4 { margin:18px 0 14px; font-size:15px; font-weight:600; }
.options.pack-options { width:100%; grid-template-columns:repeat(3,minmax(0,1fr)); margin:14px 0; }
.options.pack-options :deep(.el-radio) { min-height:138px; padding:18px 5px 12px; justify-content:center; align-items:center; background:var(--av4-card); border:1px solid var(--av4-line); text-align:center; overflow:hidden; border-radius:11px; }
.options.pack-options :deep(.el-radio.is-checked) { border-color:var(--av4-brand); box-shadow:inset 0 0 0 1px var(--av4-brand); background:var(--av4-soft); }
.options.pack-options :deep(.el-radio__input) { position:absolute; top:0; right:0; opacity:0; }
.options.pack-options :deep(.el-radio.is-checked)::after { content:'✓'; position:absolute; top:0; right:0; width:20px; line-height:22px; color:white; background:var(--av4-brand); border-bottom-left-radius:9px; }
.options.pack-options :deep(.el-radio .el-radio__label) { color:var(--av4-ink); font-size:12px; padding:0; }
.pack-options .option-points { font-size:clamp(16px,2vw,25px); line-height:1.4; white-space:nowrap; letter-spacing:-.7px; }
.pack-options small { font-size:10px; font-weight:400; color:var(--av4-muted); }
.options.pack-options :deep(.el-radio .option-amount) { margin:14px 0; padding:0; color:var(--av4-brand); font-size:14px; }
@media(max-width:540px){
  .options.pack-options { gap:6px; }
  .options.pack-options :deep(.el-radio) { padding-inline:3px; }
  .options.pack-options :deep(.el-radio .option-amount) { font-size:12px; }
  .pack-options .option-points small { display:block; letter-spacing:0; }

}
@media(max-width:370px) {
  .options.pack-options { grid-template-columns:1fr; }
  .options.pack-options :deep(.el-radio) { min-height:96px; padding:8px; }
  .options.pack-options :deep(.el-radio .option-amount) { margin:4px; }
  .pack-options .option-points small { display:inline; }
}
</style>
