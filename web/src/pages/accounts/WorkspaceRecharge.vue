<template>
  <div class="recharge-page" v-loading="loading">
    <section v-if="balance != null" class="acct-card recharge-balance" aria-label="工作空间积分余额">
      <span>可用积分</span>
      <strong>{{ number(balance) }}</strong>
      <span class="balance-scope">主账户和子账户共享</span>
    </section>
    <section v-if="loadError" class="acct-card recharge-state">
      <p class="amount-error" role="alert">{{ loadError }}</p>
      <el-button @click="load">重新加载</el-button>
    </section>
    <section v-if="!loading && !loadError && order" class="acct-card checkout">
      <h2 class="acct-card__t">待支付充值订单</h2>
      <p>应付 ¥{{ number(order.payableYuan) }}</p>
      <p v-if="order.discountLabel">{{ order.discountLabel }}</p>
      <div class="recharge-actions">
        <el-button class="recharge-primary" type="primary" @click="openPending(false)">继续付款</el-button>
        <el-button @click="openPending(true)">取消订单</el-button>
      </div>
    </section>
    <section v-if="!loadError && options.length" class="acct-card" aria-labelledby="recharge-amount">
      <h2 id="recharge-amount" class="acct-card__t">充值套餐</h2>
      <div class="recharge-grid">
        <div class="recharge-options">
          <el-radio-group v-model="selected" class="options" aria-labelledby="recharge-amount" :disabled="busy">
            <el-radio v-for="option in options" :key="option.code" :value="option.code" border>
              <span class="option-amount">¥{{ number(option.priceFen / 100) }}</span>
              <span class="option-points">{{ number(option.points) }} 积分</span>
              <span class="option-rate">约 {{ pointsPerHundred(option) }} 积分/¥100</span>
            </el-radio>
            <el-radio value="custom" border>
              <span class="option-amount option-custom">自定义金额</span>
              <span class="option-rate">¥99 起</span>
            </el-radio>
          </el-radio-group>
          <template v-if="selected === 'custom'">
            <div class="custom-amount">
              <el-input v-model="amount" class="recharge-amount-input" size="large" aria-label="自定义充值金额" :aria-invalid="!!amountError" :aria-describedby="amountError ? 'recharge-amount-error' : undefined"
                inputmode="decimal" placeholder="最低 ¥99" :disabled="busy" @input="clearQuote" @keyup.enter="calculate">
                <template #prepend>¥</template>
              </el-input>
              <el-button class="recharge-primary" type="primary" size="large" :disabled="!amount || busy" :loading="quoting" @click="calculate">计算积分</el-button>
            </div>
            <p v-if="amountError" id="recharge-amount-error" class="amount-error" role="alert">{{ amountError }}</p>
          </template>
        </div>
        <div class="recharge-summary">
          <h3>订单预览</h3>
          <dl aria-live="polite">
            <div><dt>应付金额</dt><dd>{{ selectedOption ? `¥${number(selectedOption.priceFen / 100)}` : '—' }}</dd></div>
            <div><dt>充值积分（12 个月有效）</dt><dd class="summary-points">{{ selectedOption ? number(selectedOption.points) : '—' }}</dd></div>
          </dl>
          <div class="summary-action">
            <p v-if="order" class="payment-note">请先处理上方的待支付订单。</p>
            <p v-else-if="availability === 'PAID_SUBSCRIPTION_REQUIRED'" class="payment-note">开通正式套餐后可充值。</p>
            <el-button class="recharge-primary" type="primary" :disabled="!selectedOption || !!order || availability !== 'AVAILABLE' || quoting"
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
import { createRecharge, getRechargeCatalog, quoteRecharge, type OrderView, type RechargeCatalog, type RechargeOption } from '@/features/billing/billingApi';
import type { CheckoutPurchase } from '@/features/billing/checkoutApi';
import UnifiedCheckout from '@/pages/subscription/UnifiedCheckout.vue';

const options=ref<RechargeOption[]>([]),order=ref<OrderView>(),selected=ref('');
const busy=ref(false),availability=ref<RechargeCatalog['availability']>(),balance=ref<number>();
const loading=ref(true),loadError=ref(''),amount=ref(''),amountError=ref(''),customQuote=ref<RechargeOption>();
const quoting=ref(false),ledgerRefresh=ref(0);
const checkoutMode=ref<'new'|'resume'|'cancel'>(),checkoutId=ref<string>(),purchase=ref<CheckoutPurchase>();
let requestKey:string|undefined,requestCode:string|undefined,active=true;
const selectedOption=computed(()=>selected.value==='custom'?customQuote.value:options.value.find(item=>item.code===selected.value));
const number=(value:number)=>value.toLocaleString('zh-CN',{maximumFractionDigits:4});
const pointsPerHundred=(option:RechargeOption)=>(option.points*10_000/option.priceFen).toLocaleString('zh-CN',{maximumFractionDigits:0});
function clearQuote(){customQuote.value=undefined;amountError.value='';}
async function calculate(){
  if(busy.value)return;
  clearQuote();
  const match=/^(\d{1,8})(?:\.(\d{1,2}))?$/.exec(amount.value.trim());
  const fen=match?Number(match[1])*100+Number((match[2]??'').padEnd(2,'0')):0;
  if(fen<9900||fen>2147483647){amountError.value='请输入至少 ¥99 的有效金额，最多保留两位小数';return;}
  quoting.value=busy.value=true;
  try{customQuote.value=await quoteRecharge(fen);}
  catch(error){amountError.value=requestFailure(error).message;}
  finally{quoting.value=busy.value=false;}
}
function openNew(){
  const option=selectedOption.value;
  if(!option||order.value||availability.value!=='AVAILABLE')return;
  if(requestCode!==option.code)requestKey=undefined;
  requestCode=option.code;
  const key=requestKey??=crypto.randomUUID();
  purchase.value={key,title:'积分充值',payableFen:option.priceFen,
    details:[`到账 ${number(option.points)} 积分 · 12 个月有效`,'不增加套餐容量。'],
    createOrder:()=>createRecharge(option.code,key)};
  checkoutMode.value='new';checkoutId.value=undefined;
}
function openPending(cancel:boolean){
  if(!order.value)return;
  checkoutId.value=order.value.orderId;checkoutMode.value=cancel?'cancel':'resume';
}
function closeCheckout(){checkoutMode.value=undefined;checkoutId.value=undefined;purchase.value=undefined;}
function rememberOrder(updated:OrderView){if(updated.status==='PENDING_PAY')order.value=updated;}
function orderTerminal(updated:OrderView){
  if(order.value?.orderId===updated.orderId)order.value=undefined;
  requestKey=undefined;requestCode=undefined;
  if(updated.status==='PAID'){ledgerRefresh.value++;void refreshBalance();}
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
    availability.value=catalog.availability;options.value=catalog.options;selected.value=options.value[0]?.code||'';
    order.value=catalog.pending??undefined;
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
.options { display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); align-items: stretch; gap: 10px; }
.options :deep(.el-radio) {
  position: relative; display: flex; align-items: flex-start; min-width: 0; height: auto; min-height: 110px;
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
.option-amount, .option-points, .option-rate { display: block; }
.option-amount { padding-right: 16px; color: rgb(var(--c-primary-ink)); font-size: 17px; font-weight: 700; line-height: 1.2; font-variant-numeric: tabular-nums; }
.option-custom { font-size: 14px; }
.option-points { margin-top: 7px; font-weight: 600; }
.option-rate { margin-top: 5px; font-size: 12px; color: var(--el-text-color-secondary); }
.options :deep(.el-radio.is-checked .el-radio__label),
.options :deep(.el-radio.is-checked .option-amount),
.options :deep(.el-radio.is-checked .option-rate) { color: #fff; }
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
.custom-amount { display: flex; gap: 8px; max-width: 420px; margin-top: 14px; }
.recharge-amount-input { min-width: 0; --el-input-focus-border-color: #78829b; }
.recharge-amount-input :deep(.el-input__inner:focus-visible) { outline: none; box-shadow: none; }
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
  .options { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .balance-scope { margin-left: 0; }
}
@media (max-width: 560px) {
  .options { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .recharge-summary { grid-template-columns: minmax(0, 1fr); }
  .summary-action { justify-items: stretch; }
}
</style>
