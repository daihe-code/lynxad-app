<template>
  <div v-loading="loading" class="av4-stack overview">
    <p v-if="error" class="av4-error" role="alert">{{ error }} <button class="av4-link" type="button" @click="load">重试</button></p>
    <template v-if="overview">
      <section v-if="unopened" class="av4-card av4-stack">
        <div class="av4-inline av4-between">
          <h2>先选一份适合你的套餐</h2><span class="av4-badge av4-badge--neutral">尚未开通套餐</span>
        </div>
        <p class="av4-muted">{{ user.authorizationHint }}</p>
        <div class="av4-inline">
          <router-link v-if="user.authorizationAccess" class="av4-button" to="/accounts?tab=oauth&modal=add">绑定我的账户</router-link>
          <router-link class="av4-button av4-button--primary" to="/subscription">选择套餐</router-link>
          <router-link class="av4-button" :to="accountSecurityPath">个人信息与安全</router-link>
        </div>
        <div class="av4-callout"><AccountIcon name="sparkle" />登录身份已可使用，投放与付费生成权益将在套餐支付成功并开通后生效。</div>
      </section>
      <section v-else class="av4-card">
        <div class="av4-inline av4-between overview-heading">
          <div class="overview-identity">
            <span class="av4-icon overview-icon"><AccountIcon name="home" /></span>
            <div><div class="av4-inline"><h2 class="overview-name">{{ serviceName }}</h2></div>
              <p class="av4-muted">个人服务</p>
            </div>
          </div>
          <span class="av4-badge" :class="{'av4-badge--ok':user.paidAccess}">{{ user.paidAccess?'订阅有效':user.authorizationAccess?'千川免费查看':user.me?.qianchuanAccess?.status==='EXPIRED'?'免费授权已到期':'订阅已到期或暂停' }}</span>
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
        <div class="av4-callout overview-note"><AccountIcon name="sparkle" /><span>
          你绑定的多个广告账户共用个人服务积分。
        </span></div>
      </section>
      <div v-if="!unopened" class="av4-grid">
        <section class="av4-card">
          <div class="av4-card-head"><h2>{{ firstBinding ? '添加第一个广告账户' : '我的广告账户' }}</h2><router-link v-if="user.authorizationAccess" class="av4-button" :to="{path:'/accounts',query:{tab:'oauth',modal:'add'}}">{{ firstBinding?'绑定我的账户':'自行绑定' }}</router-link></div>
          <p v-if="bindError" class="av4-error" role="status">{{ bindError }}</p>
          <p v-else-if="firstBinding" class="av4-muted">绑定后可在“广告投放”中创建计划。广告媒体费用由平台另行收取。</p>
          <p v-else-if="!ownAccounts.length" class="av4-muted">暂无本人绑定的广告账户</p>
          <div v-for="binding in ownAccounts" :key="binding.id" class="overview-binding">
            <span class="overview-platform"><AccountIcon name="douyin" /></span>
            <div><strong>{{ binding.account_name || '广告账户' }}</strong><small>ID {{ binding.advertiser_id }} · 绑定人 {{ person }}</small></div>
            <button class="av4-link" type="button" @click="detail=binding">详情</button>
          </div>
        </section>
        <section class="av4-card">
          <div class="av4-card-head"><h2>服务管理</h2></div>
          <dl class="av4-kv">
            <div><dt>当前服务</dt><dd>{{ serviceName }}</dd></div>
            <div><dt>业务操作范围</dt><dd>仅本人绑定账户</dd></div>
            <div><dt>个人信息与安全</dt><dd><router-link class="av4-link" :to="accountSecurityPath">管理本人登录信息</router-link></dd></div>
          </dl>
          <div v-if="periodEnd" class="av4-callout overview-note">
            <AccountIcon name="sparkle" />
            <span v-if="user.paidAccess">订阅有效期至 {{ periodEnd }}，周期积分到期不结转。</span>
            <span v-else>{{ user.authorizationHint }}</span>
          </div>
        </section>
      </div>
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
import { accountSecurityPath } from '@/features/tenant/accountNavigation';
import { isPointBatchId } from '@/features/tenant/inboxPresentation';
import { workspaceAccounts,workspaceOverview,type AccountBinding,type WorkspaceOverview } from '@/features/tenant/workspaceApi';
import AccountIcon from './AccountIcon.vue';
import AccountSpendDrawer from './AccountSpendDrawer.vue';
import PointBatchDetails from './PointBatchDetails.vue';
import { accountServiceName,maskedPhone,subscriptionEndLabel } from './accountFormat';
const user=useUserStore(),overview=ref<WorkspaceOverview>(),accounts=ref<AccountBinding[]>([]);
const route=useRoute(),router=useRouter();
const focusedBatch=computed(()=>isPointBatchId(route.query.pointBatch)?route.query.pointBatch:undefined);
function closeBatch() { void router.replace({query:{...route.query,pointBatch:undefined}}); }
const loading=ref(true),error=ref(''),bindError=ref(''),detail=ref<AccountBinding>();
const serviceName=computed(()=>accountServiceName(overview.value?.name,user.me?.nickname));
const periodEnd=computed(()=>subscriptionEndLabel(user.me?.periodEnd));
const person=computed(()=>user.me?.nickname||maskedPhone(user.me?.phone));
const ownAccounts=computed(()=>accounts.value.filter(a=>a.bound_user_id===user.me?.userId&&a.status!=='RELEASED'));
const unopened=computed(()=>!user.paidAccess&&!user.me?.subscriptionPlanCode&&!bindError.value&&!accounts.value.length&&!overview.value?.accountsUsed);
const firstBinding=computed(()=>!loading.value&&!bindError.value&&!ownAccounts.value.length&&user.authorizationAccess);
const n=(v?:number)=>v==null?'—':Number(v).toLocaleString('zh-CN',{maximumFractionDigits:4});
interface Metric {label:string;value:string;suffix?:string;to?:string;detail?:string;cta?:string;linkValue?:boolean}
const metrics=computed<Metric[]>(()=>{
  const available=overview.value?.wallet?.available??overview.value?.availablePoints;
  return [
    {label:'当前套餐',value:user.me?.displayPlanName||'—',cta:'管理订阅',to:'/subscription'},
    {label:'广告账户名额',value:n(overview.value?.accountsUsed),suffix:overview.value?.accountLimit?'/ '+n(overview.value.accountLimit)+' 个':'个',
      detail:loading.value||bindError.value?undefined:'本人绑定 '+ownAccounts.value.length+' 个',
      cta:'管理账户',to:'/accounts?tab=oauth'},
    {label:available!=null&&available<0?'积分余额（欠分）':'可用积分',value:n(available),suffix:'积分',cta:'查看用量',to:'/subscription#subscription-points',linkValue:true},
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
.overview-note,.overview-shortcuts { margin-top: 17px; }
.overview-shortcuts { display: grid; gap: 10px; grid-template-columns: 1fr 1fr; }
.overview-shortcuts svg,.overview-platform svg { width: 17px; height: 17px; }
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
  .overview-shortcuts { grid-template-columns: 1fr; }
}
</style>
