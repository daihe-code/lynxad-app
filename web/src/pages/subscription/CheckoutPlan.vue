<template>
  <div class="cashier-plan">
    <span class="plan-symbol" aria-hidden="true">✦</span>
    <div>
      <small>{{ seriesLabel(sku.series) }} · {{ termLabel(quote.term) }}</small>
      <h3>{{ shortPlanName(sku) }}</h3>
    </div>
    <span class="cashier-tag">{{ conversion ? '立即变更' : upgrade ? '本期升级' : next ? '下期方案' : '新购套餐' }}</span>
  </div>
  <div class="cashier-benefits">
    <div><strong>{{ sku.accounts }} <small>个</small></strong><span>可接入广告账户</span></div>
    <div><strong>{{ formatCount(sku.monthlyPoints) }}</strong><span>积分 / {{ trial ? '7天' : '服务月' }}</span></div>
  </div>
  <dl class="cashier-facts">
    <dt>生效时间</dt><dd>{{ conversion ? (quote.amountFen ? '支付成功' : '确认抵扣')+'后立即生效，重新计算期限' : next ? time(quote.startsAt).slice(0,16)+' 起，当前合同不变' : '付款成功并开通后' }}</dd>
    <template v-if="conversion">
      <dt>新套餐价格</dt><dd>{{ formatPlanPrice(conversion.priceFen) }} / {{ annual ? '年' : '月' }}</dd>
      <template v-if="conversion.renewal">
        <template v-if="conversion.unusedMonths > conversion.renewal.months">
          <dt>本期折抵</dt><dd>{{ conversion.unusedMonths - conversion.renewal.months }} 个未开始的整月，{{ formatPlanPrice(conversion.creditFen - conversion.renewal.creditFen) }}</dd>
        </template>
        <dt>续费折抵</dt><dd>已付未生效 {{ conversion.renewal.months }} 个月，{{ formatPlanPrice(conversion.renewal.creditFen) }}</dd>
        <dt>合计折抵</dt><dd>{{ formatPlanPrice(conversion.creditFen) }}</dd>
      </template>
      <template v-else>
        <dt>旧套餐折抵</dt><dd>{{ conversion.unusedMonths }} 个未开始的整月，共 {{ formatPlanPrice(conversion.creditFen) }}</dd>
      </template>
      <template v-if="change">
        <template v-if="conversion.extraMonths">
          <dt>延长服务</dt><dd>{{ formatPlanPrice(conversion.extraMonths * conversion.monthlyFen) }} 折为 {{ conversion.extraMonths }} 个整月</dd>
        </template>
        <template v-if="change.remainderPoints">
          <dt>余款换分</dt><dd>{{ formatPlanPrice(conversion.remainderFen) }} → {{ formatCount(change.remainderPoints) }} 积分，立即到账<br>每 1 元换 80 积分，不足 1 积分向上取整</dd>
        </template>
        <dt>迁移积分</dt>
        <dd>
          <div v-for="batch in change.balances" :key="batch.expiresAtMs">
            {{ formatCount(batch.points) }} 积分，原到期 {{ expiry(batch.expiresAtMs) }}
          </div>
          <span v-if="!change.balances.length">暂无可迁移的套餐积分</span>
        </dd>
        <dt>首月另发</dt><dd>{{ formatCount(sku.monthlyPoints) }} 积分，立即到账</dd>
        <dt>预计新到期时间</dt><dd>{{ expiry(change.firstMonthEndMs) }}（北京时间）<br>以上积分均在新套餐首个服务月结束时到期</dd>
      </template>
      <template v-else-if="conversion.creditFen > conversion.priceFen">
        <dt>余款延长服务</dt>
        <dd>{{ formatPlanPrice(conversion.creditFen-conversion.priceFen) }} 折为 {{ conversion.extraMonths }} 个整月<span v-if="conversion.remainderFen">及下一个服务月的 {{ (conversion.remainderFen*100/conversion.monthlyFen).toFixed(2) }}%</span></dd>
      </template>
      <template v-if="!change"><dt>立即发放</dt><dd>{{ formatCount(sku.monthlyPoints) }} 积分，原有积分有效期不变</dd></template>
    </template>
    <template v-else-if="upgrade">
      <dt>本期剩余时间</dt><dd>{{ remaining }}，按剩余时间补差</dd>
      <dt>本次补发积分</dt><dd>{{ formatCount(quote.bonusPoints) }} 积分</dd>
      <dt>本期服务到期</dt><dd>{{ time(quote.endsAt).slice(0,16) }}（保持不变）</dd>
    </template>
    <template v-else-if="annual">
      <dt>{{ next ? '下期实付' : '首年实付' }}</dt><dd>{{ formatPlanPrice(quote.amountFen) }}</dd>
      <dt>次年按当前价格测算</dt><dd>{{ formatPlanPrice(sku.yearFen) }}</dd>
    </template>
    <template v-else>
      <dt>本次购买</dt>
      <dd v-if="trial">7天体验，积分到期不结转</dd>
      <dd v-else-if="!next && sku.standardMonthFen && quote.amountFen < sku.standardMonthFen">首月 {{ yuan(quote.amountFen) }}；续月 {{ yuan(sku.standardMonthFen) }}</dd>
      <dd v-else>{{ next ? '下期' : '包月' }} {{ yuan(quote.amountFen) }} / 服务月</dd>
    </template>
  </dl>
  <div class="cashier-notice">
    <h4>购买须知</h4>
    <dl>
      <template v-if="change">
        <dt>套餐变更</dt><dd>旧套餐权益立即结束，已开始的月份不折抵，变更不退现金。后续按服务月发放积分。</dd>
        <dt>积分有效期</dt><dd>迁移数量以变更生效时未过期的可用套餐或体验积分为准，到期时间从实际生效时起算一个服务月。增购积分有效期不变。</dd>
      </template>
      <template v-else-if="conversion"><dt>套餐变更</dt><dd>旧套餐权益立即结束，已开始的月份不折抵，变更不退现金。后续按服务月发分，尾期不足整月按比例发放。</dd></template>
      <template v-else-if="upgrade"><dt>本期升级</dt><dd>{{ annual ? '按当前服务月剩余时间及后续服务月补差；后续积分逐月发放。' : '仅按剩余时间补价差和积分差；' }}原积分及有效期保留。</dd></template>
      <template v-else>
        <dt>服务周期</dt>
        <dd v-if="trial">付款开通后可使用7天；{{ formatCount(sku.monthlyPoints) }}积分共用，到期不结转。</dd>
        <dd v-else-if="annual">年费一次支付，积分逐服务月发放，当服务月有效。</dd>
        <dd v-else>按{{ next ? '下期生效日' : '开通日' }}起算一个自然月，套餐积分在该服务月有效。</dd>
      </template>
      <dt>素材使用范围</dt><dd>拾个向生成素材不支持下载，可在产品支持范围内使用、投放；自行上传素材可下载。</dd>
      <template v-if="conversion?.renewal"><dt>预约续订</dt><dd>变更成功后，已折抵的续费订单不再单独生效或发放积分。</dd></template>
      <dt>广告费用</dt><dd>套餐不含广告投放费用，由广告平台另行收取。</dd>
      <dt>{{ trial ? '体验退款' : annual ? '提前取消' : '退款规则' }}</dt>
      <dd v-if="trial">体验购买后普通取消不退款；法定及平台未履约例外保留。</dd>
      <dd v-else>已使用当月不作普通退订退款；未来未开始服务月按实付分摊退款{{ annual ? '，不按标准月价倒扣' : '' }}，法定及平台责任例外保留。</dd>
    </dl>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import type { ContractQuote } from '@/features/billing/contractApi';
import { formatCount, formatPlanPrice, seriesLabel, shortPlanName, termLabel } from '@/features/billing/subscriptionPresentation';
import { time } from '@/pages/accounts/accountFormat';

const { quote }=defineProps<{ quote:ContractQuote }>();
const sku=computed(()=>quote.sku);
const conversion=computed(()=>quote.conversion);
const change=computed(()=>conversion.value?.points);
const expiryFormat=new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai',dateStyle:'short',timeStyle:'medium'});
const expiry=(ms:number)=>expiryFormat.format(ms);
const upgrade=computed(()=>quote.action==='UPGRADE');
const next=computed(()=>quote.action==='NEXT');
const annual=computed(()=>quote.term==='YEAR');
const trial=computed(()=>quote.term==='TRIAL');
const yuan=(fen:number)=>formatPlanPrice(fen).replace(/\.00$/,'');
const remaining=computed(()=>{
  const ms=Date.parse(quote.endsAt ?? '')-Date.now();
  if(!Number.isFinite(ms))return '以原合同为准';
  if(ms<=0)return '本期已到期';
  return ms<86400000?'不足1天':'约'+Math.ceil(ms/86400000)+'天';
});
</script>

<style scoped>
.cashier-plan { display:flex; align-items:center; gap:14px; margin:20px 0; }
.plan-symbol { flex:none; display:grid; place-items:center; width:57px; height:57px; font-size:31px; border-radius:14px; background:var(--av4-selected); color:var(--av4-brand); }
.cashier-plan h3 { font-size:23px; font-weight:650; margin:4px 0 0; line-height:1.45; }
.cashier-plan small { font-size:11px; color:var(--dialog-muted); }
.cashier-benefits { display:grid; grid-template-columns:1fr 1.2fr; padding-bottom:19px; margin:20px 0; border-bottom:1px solid var(--av4-line); }
.cashier-benefits strong { display:block; font-size:23px; font-weight:600; color:var(--dialog-value); }
.cashier-benefits small { font-size:11px; font-weight:400; }
.cashier-benefits span { display:block; font-size:10px; color:var(--dialog-muted); margin-top:7px; }
.cashier-benefits > div+div { border-left:1px solid var(--av4-line); padding-left:17px; }
@media(max-width:540px){
  .cashier-benefits strong { font-size:17px; }
  .cashier-benefits > div+div { padding-left:8px; }
}
</style>
