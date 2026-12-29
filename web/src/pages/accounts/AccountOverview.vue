<template>
  <div v-loading="loading" class="av4-stack overview">
    <p v-if="error" class="av4-error" role="alert">{{ error }} <button class="av4-link" type="button" @click="load">重试</button></p>
    <template v-if="overview">
      <section class="av4-card">
        <div class="av4-inline av4-between overview-heading">
          <div class="overview-identity">
            <span class="av4-icon overview-icon"><AccountIcon name="home" /></span>
            <div><div class="av4-inline"><h2 class="overview-name">{{ serviceName }}</h2></div>
              <p class="av4-muted">个人服务</p>
            </div>
          </div>
          <span class="av4-badge" :class="user.paidAccess ? 'av4-badge--ok' : 'av4-badge--neutral'">{{ subscriptionLabel }}</span>
        </div>
        <div class="overview-metrics overview-metrics--personal">
          <div v-for="metric in metrics" :key="metric.label">
            <span class="av4-muted">{{ metric.label }}</span>
            <strong>
              <router-link v-if="metric.linkValue && metric.to" class="overview-primary" :to="metric.to"
                :aria-label="`${metric.label} ${metric.value} 积分，查看积分明细`">
                {{ metric.value }} <small>{{ metric.suffix }}</small>
              </router-link>
              <template v-else>{{ metric.value }} <small v-if="metric.suffix">{{ metric.suffix }}</small></template>
            </strong>
            <div v-if="metric.to" class="av4-muted">
              <span v-if="metric.detail">{{ metric.detail }}</span>
              <router-link class="av4-link" :to="metric.to">{{ metric.cta }}</router-link>
            </div>
            <small v-else class="av4-muted">{{ metric.cta }}</small>
          </div>
        </div>
        <div v-if="guidance" class="av4-callout overview-note overview-guidance">
          <AccountIcon name="sparkle" /><span>{{ guidance }}</span>
          <router-link v-if="setup === 'ready'" class="av4-link" to="/campaigns/create" @click="wizard.reset()">创建投放计划 →</router-link>
        </div>
      </section>
      <div class="av4-grid">
        <section class="av4-card">
          <div class="av4-card-head">
            <h2>我的广告账户</h2>
            <router-link v-if="user.authorizationAccess && ownAccounts.length" class="av4-button" to="/accounts?tab=oauth&modal=add">
              {{ user.paidAccess ? '自行绑定' : '新增授权' }}
            </router-link>
          </div>
          <p v-if="bindError" class="av4-error" role="status">{{ bindError }}</p>
          <div v-else-if="firstBinding" class="overview-empty">
            <strong>尚未授权千川广告账户</strong>
            <p>通过巨量千川官方 API 接入，授权不会自动启动广告投放。</p>
            <div class="av4-inline">
              <router-link class="av4-button av4-button--primary" to="/authorization">授权广告账户</router-link>
              <button type="button" class="av4-link" @click="guideOpen=true">千川账户开通指引 ↗</button>
            </div>
          </div>
          <p v-else-if="!ownAccounts.length" class="av4-muted">暂无本人绑定的广告账户</p>
          <div v-for="binding in ownAccounts" :key="binding.id" class="overview-binding">
            <span class="overview-platform"><AccountIcon name="douyin" /></span>
            <div>
              <div class="av4-inline">
                <strong>{{ binding.account_name || '广告账户' }}</strong>
                <span v-if="user.authorizationAccess && hasActiveGrant(binding)" class="av4-badge av4-badge--ok">已授权</span>
                <span v-else-if="!hasActiveGrant(binding)" class="av4-badge av4-badge--neutral">{{ serviceState(binding) }}</span>
              </div>
              <small>ID {{ binding.advertiser_id }} · 绑定人 {{ person }}</small>
            </div>
            <button class="av4-link" type="button" @click="detail=binding">详情</button>
          </div>
          <div v-if="setup === 'connected'" class="av4-inline av4-between overview-subscribe">
            <span>开通服务套餐，开始首次投放。</span>
            <router-link class="av4-button av4-button--primary" to="/subscription">查看服务套餐</router-link>
          </div>
        </section>
        <section class="av4-card">
          <div class="av4-card-head"><h2>服务管理</h2></div>
          <dl class="av4-kv">
            <div><dt>当前服务</dt><dd>{{ serviceName }}</dd></div>
            <div><dt>业务操作范围</dt><dd>仅本人绑定账户</dd></div>
            <div><dt>个人信息与安全</dt><dd><router-link class="av4-link" :to="accountSecurityPath">管理本人登录信息</router-link></dd></div>
          </dl>
          <div v-if="!user.paidAccess || periodEnd" class="av4-callout overview-note">
            <AccountIcon name="sparkle" />
            <span v-if="user.paidAccess">订阅有效期至 {{ periodEnd }}，周期积分到期不结转。</span>
            <span v-else-if="user.authorizationAccess">开通套餐后可使用智能素材生成、爆款复刻和智能盯盘优化。</span>
            <span v-else>{{ user.authorizationHint }}</span>
          </div>
        </section>
      </div>
      <AccountModal v-if="guideOpen" title="千川账户开通指引" small @close="guideOpen=false">
        <p>请先在巨量千川完成开户，再返回本页点击「授权广告账户」。</p>
        <template #footer>
          <button class="av4-button" type="button" @click="guideOpen=false">返回</button>
          <a class="av4-button av4-button--primary" href="https://qianchuan.jinritemai.com/" target="_blank" rel="noopener noreferrer">前往巨量千川 ↗</a>
        </template>
      </AccountModal>
      <AccountSpendDrawer v-if="detail" :account="detail" :workspace-name="overview.name" :binding-name="person" @close="detail=undefined" />
      <PointBatchDetails v-if="focusedBatch && overview.wallet" :focus-batch="focusedBatch" @close="closeBatch" />
    </template>
  </div>
</template>
<script setup lang="ts">
import { computed,onMounted,ref } from 'vue';
import { useRoute,useRouter } from 'vue-router';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { useWizardStore } from '@/stores/wizard';
import { hasActiveGrant, serviceState } from '@/features/tenant/accountBindingDisplay';
import { accountSecurityPath } from '@/features/tenant/accountNavigation';
import { isPointBatchId } from '@/features/tenant/inboxPresentation';
import { workspaceAccounts,workspaceOverview,type AccountBinding,type WorkspaceOverview } from '@/features/tenant/workspaceApi';
import AccountIcon from './AccountIcon.vue';
import AccountModal from './AccountModal.vue';
import AccountSpendDrawer from './AccountSpendDrawer.vue';
import PointBatchDetails from './PointBatchDetails.vue';
import { accountServiceName,subscriptionEndLabel } from './accountFormat';
const wizard = useWizardStore(), guideOpen = ref(false);
const user=useUserStore(),overview=ref<WorkspaceOverview>(),accounts=ref<AccountBinding[]>([]);
const route=useRoute(),router=useRouter();
const focusedBatch=computed(()=>isPointBatchId(route.query.pointBatch)?route.query.pointBatch:undefined);
function closeBatch() { void router.replace({query:{...route.query,pointBatch:undefined}}); }
const loading=ref(true),error=ref(''),bindError=ref(''),detail=ref<AccountBinding>();
const serviceName=computed(()=>accountServiceName(overview.value?.name,user.me?.nickname));
const periodEnd=computed(()=>subscriptionEndLabel(user.me?.periodEnd));
const person=computed(()=>user.me?.nickname || '用户');
const ownAccounts=computed(()=>accounts.value.filter(a=>a.bound_user_id===user.me?.userId&&a.status!=='RELEASED'));
const subscriptionLabel = computed(() => {
  if (user.paidAccess) return '订阅有效';
  if (!user.subscriptionUnopened) return '订阅已到期或暂停';
  const status = user.me?.qianchuanAccess?.status;
  return status === 'EXPIRED' || (status === 'ACTIVE' && !user.authorizationAccess) ? '免费授权已到期' : '未开通套餐';
});
const qianchuan = computed(() => ownAccounts.value.filter(a => !a.platform || a.platform === 'QIANCHUAN'));
const authorized = computed(() => qianchuan.value.filter(hasActiveGrant));
const setup = computed(() => {
  if (loading.value || bindError.value || !user.authorizationAccess || user.me?.memberRole !== 'OWNER') return;
  if (!qianchuan.value.length) return user.paidAccess ? 'subscribed' : 'new';
  if (!authorized.value.length) return;
  if (!user.paidAccess) return 'connected';
  // Missing flags during a rolling update do not confirm an empty plan history.
  if (qianchuan.value.every(a => a.has_plans === 0)) return 'ready';
});
const firstBinding = computed(() => setup.value === 'new' || setup.value === 'subscribed');
const guidance = computed(() => {
  switch (setup.value) {
    case 'new': return overview.value?.accountLimit
      ? '可免费授权 ' + overview.value.accountLimit + ' 个千川广告账户，也可以先查看服务套餐。'
      : user.authorizationHint;
    case 'subscribed': return '服务已开通。授权千川广告账户后，即可同步商品和投放数据。';
    case 'connected': return '已授权 ' + authorized.value.length + ' 个千川广告账户。开通套餐后可创建投放计划，暂不开通将保留有效授权。';
    case 'ready': return '投放准备已完成，可以选择商品、设置预算并创建首个投放计划。';
    default: return user.paidAccess && authorized.value.length ? '你绑定的多个广告账户共用个人服务积分。' : '';
  }
});
const n=(v?:number)=>v==null?'—':Number(v).toLocaleString('zh-CN',{maximumFractionDigits:4});
interface Metric {label:string;value:string;suffix?:string;to?:string;detail?:string;cta?:string;linkValue?:boolean}
const metrics=computed<Metric[]>(()=>{
  const available=overview.value?.wallet?.available??overview.value?.availablePoints;
  return [
    {label:'当前套餐',value:user.subscriptionUnopened ? '未开通' : user.me?.displayPlanName || '—',
      cta:user.subscriptionUnopened ? '查看服务套餐' : '管理订阅',to:'/subscription'},
    {label:'广告账户名额',value:n(overview.value?.accountsUsed),suffix:overview.value?.accountLimit?'/ '+n(overview.value.accountLimit)+' 个':'个',
      detail:loading.value || bindError.value || firstBinding.value ? undefined : '本人绑定 '+ownAccounts.value.length+' 个',
      cta:firstBinding.value ? '授权广告账户' : '管理账户',to:firstBinding.value ? '/authorization' : '/accounts?tab=oauth'},
    user.subscriptionUnopened
      ? {label:'可用积分',value:'—',cta:'查看积分规则',to:'/subscription#points-rules'}
      : {label:available!=null&&available<0?'积分余额（欠分）':'可用积分',value:n(available),suffix:'积分',cta:'查看用量',to:'/subscription#subscription-points',linkValue:true},
  ];
});
async function load() {
  loading.value=true;error.value='';bindError.value='';
  try{
    overview.value=await workspaceOverview();
    const [result]=await Promise.allSettled([workspaceAccounts()]);
    if(result.status==='fulfilled')accounts.value=result.value;
    else{accounts.value=[];bindError.value=requestFailure(result.reason).message;}
  }catch(e){error.value=requestFailure(e).message;}
  finally{loading.value=false;}
}
onMounted(load);
</script>
<style scoped>
.overview, .overview .av4-grid { gap: 18px; }
.overview .av4-grid { grid-template-columns: minmax(0,1.15fr) minmax(0,1fr); }
.overview .av4-grid > :only-child { grid-column: 1 / -1; }
.overview .av4-card { border: 1px solid var(--av4-line); box-shadow: 0 2px 6px rgb(43 31 105 / 2%); }
.overview-heading { padding-bottom: 20px; border-bottom: 1px solid var(--av4-line); }
.overview-identity { display: flex; align-items: center; gap: 11px; min-width: 0; overflow-wrap: anywhere; }
.account-v4 .overview .overview-identity .overview-name { font-size: 21px; font-weight: 700; }
.overview-identity p { margin-top: 3px; }
.overview-icon { width: 51px; height: 51px; border-radius: 12px; }
.overview-icon svg { width: 22px; height: 22px; }
.overview-metrics {
  display: grid;
  margin-top: 18px;
}
.overview-metrics > div {
  display: grid;
  justify-items: start;
  align-content: start;
  gap: 7px;
  padding-right: 12px;
  overflow-wrap: anywhere;
}
.overview-metrics > div + div { padding-left: 20px; border-left: 1px solid var(--av4-line); }
.overview-metrics strong { font-size: 29px; line-height: 40px; font-variant-numeric: tabular-nums; }
.overview-metrics strong small { color: var(--av4-muted); font-size: 11px; line-height: 1.5; font-weight: 400; }
.overview-metrics > div:first-child strong { font-size: 22px; }
.overview-primary { color: var(--av4-brand); }
.overview-primary:hover { text-decoration: underline; }
@media (min-width: 641px) {
  .overview-metrics { grid-auto-flow: column; grid-auto-columns: minmax(0,1fr); }
  .overview-metrics .av4-muted span::after { content: ' · '; }
}
.overview-note { margin-top: 17px; }
.overview-guidance { flex-wrap: wrap; }
.overview-guidance span { flex: 1 1 300px; }
.overview-guidance .av4-link { margin-left: auto; font-weight: 600; }
.overview-empty { text-align: center; font-size: 13px; }
.overview-empty p { margin: 5px 0 12px; color: var(--av4-muted); text-wrap: balance; }
.overview-empty .av4-inline { justify-content: center; gap: 10px 16px; }
.overview-subscribe { margin-top: 6px; border-top: 1px solid var(--av4-line); padding-top: 15px; color: var(--av4-muted); font-size: 13px; }
.overview .av4-button--primary { padding: 6px 16px; font-weight: 600; box-shadow: 0 4px 10px rgb(79 66 251 / 12%); }
.overview-platform svg { width: 17px; height: 17px; }
.overview .av4-card-head { min-height: 28px; margin-bottom: 14px; }
.overview .av4-card-head h2 { font-size: 15px; }
.overview .av4-card-head .av4-button { min-height: 28px; padding: 4px 10px; }
.overview .av4-kv { gap: 12px; font-size: 13px; }
.overview .av4-kv dd { font-weight: 600; }
.overview-binding {
  display: grid;
  grid-template-columns: 35px minmax(0,1fr) auto;
  gap: 10px;
  align-items: center;
  padding: 11px 0;
  font-size: 13px;
  overflow-wrap: anywhere;
}
.overview-binding + .overview-binding { border-top: 1px solid var(--av4-line); }
.overview-binding small { display: block; color: var(--av4-muted); font-size: 11px; }
.overview-platform { display: grid; width: 35px; height: 35px; place-items: center; border-radius: 8px; background: #252335; color: white; }
.overview-platform svg { filter: drop-shadow(-1px -1px #20d5de) drop-shadow(1px 1px #fe2858); }
@media (min-width: 1024px) and (max-width: 1450px) {
  .overview, .overview .av4-grid { gap: 16px; }
  .overview .av4-card { padding: 21px 22px; }
  .overview-heading { padding-bottom: 14px; }
  .overview-icon { width: 45px; height: 45px; }
  .account-v4 .overview .overview-identity .overview-name, .overview-metrics > div:first-child strong { font-size: 19px; }
  .overview-metrics { margin-top: 16px; }
  .overview-metrics > div { gap: 5px; }
  .overview-metrics strong { font-size: 26px; line-height: 35px; }
  .overview-note { padding: 10px 14px; font-size: 12px; margin-top: 15px; }
  .overview .av4-kv, .overview .av4-card .av4-button, .overview-empty, .overview-subscribe { font-size: 12px; }
  .overview .av4-card .av4-button--primary { min-height: 32px; padding: 5px 15px; }
  .overview .av4-card-head { margin-bottom: 10px; }
  .overview .av4-card-head h2 { font-size: 14px; }
  .overview-platform { width: 31px; height: 31px; }
  .overview-binding { grid-template-columns: 31px minmax(0,1fr) auto; font-size: 12px; padding: 7px 0; }
}
@media (max-width: 900px) {
  .overview .av4-grid { grid-template-columns: minmax(0,1fr); }
}
@media (max-width: 640px) {
  .overview-heading { padding-bottom: 14px; }
  .overview-metrics { grid-template-columns: minmax(0,1fr); margin-top: 12px; gap: 10px; }
  .overview-metrics > div { grid-template-columns: 1fr auto; align-items: center; gap: 3px 8px; padding: 0; }
  .overview-metrics > div + div { padding: 10px 0 0; border: 0; border-top: 1px solid var(--av4-line); }
  .overview-metrics strong { grid-row: 2; font-size: 21px; line-height: 26px; }
  .overview-metrics > div > :last-child { grid-row: 2; grid-column: 2; justify-self: end; text-align: right; }
  .overview-metrics .av4-muted span { display: block; }
  .overview-guidance span { flex-basis: calc(100% - 24px); }
  .overview-subscribe .av4-button { margin-left: auto; }
}
</style>
