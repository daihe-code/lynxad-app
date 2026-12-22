<template>
  <div v-loading="loading" class="av4-stack overview">
    <p v-if="error" class="av4-error" role="alert">{{ error }} <button class="av4-link" type="button" @click="load">重试</button></p>
    <template v-if="overview">
      <section v-if="unopened" class="av4-card av4-stack">
        <div class="av4-inline av4-between">
          <h2>{{ isTeam?'为团队开通服务':'先选一份适合你的套餐' }}</h2><span class="av4-badge av4-badge--neutral">尚未开通套餐</span>
        </div>
        <p class="av4-muted">{{ isTeam?'当前团队尚无生效套餐，购买成功后按人数与广告账户名额使用。':'当前已完成注册，尚无可用套餐权益。你可以先了解方案，购买后再绑定广告账户。' }}</p>
        <div class="av4-inline">
          <router-link v-if="commercial" class="av4-button av4-button--primary" to="/subscription">选择套餐</router-link>
          <span v-else class="av4-muted">请联系团队所有者开通服务。</span>
          <router-link class="av4-button" :to="accountSecurityPath">个人信息与安全</router-link>
        </div>
        <div class="av4-callout"><AccountIcon name="sparkle" />登录身份已可使用，投放与付费生成权益将在套餐支付成功并开通后生效。</div>
      </section>
      <section v-else class="av4-card">
        <div class="av4-inline av4-between overview-heading">
          <div class="overview-identity">
            <span class="av4-icon overview-icon"><AccountIcon :name="isTeam?'users':'home'" /></span>
            <div><div class="av4-inline"><h2 class="overview-name">{{ serviceName }}</h2><span v-if="isTeam" class="av4-badge">{{ teamRoleLabel(user.me?.memberRole) }}</span></div>
              <p class="av4-muted">{{ isTeam?'成员各自绑定和操作账户，团队统一使用套餐与积分。':'个人工作套餐 · 仅本人登录使用' }}</p>
            </div>
          </div>
          <span class="av4-badge" :class="{'av4-badge--ok':user.paidAccess}">{{ user.paidAccess?'订阅有效':'订阅已到期或暂停' }}</span>
        </div>
        <div class="overview-metrics" :class="{'overview-metrics--personal':!isTeam}">
          <div v-for="metric in metrics" :key="metric.label">
            <span class="av4-muted">{{ metric.label }}</span>
            <strong :class="{'overview-primary':metric.accent}">{{ metric.value }} <small v-if="metric.suffix">{{ metric.suffix }}</small></strong>
            <div v-if="metric.to" class="av4-muted">
              <span v-if="metric.detail">{{ metric.detail }}</span>
              <router-link class="av4-link" :to="metric.to">{{ metric.cta }}</router-link>
            </div>
            <small v-else class="av4-muted">{{ metric.cta }}</small>
          </div>
        </div>
        <div class="av4-callout overview-note"><AccountIcon name="sparkle" /><span>
          {{ personalMember ? '你可以自行绑定有权操作的广告账户；付费任务使用当前团队共享积分。管理人员可查看团队业务，不能代你操作投放。' :
            isTeam?'每个广告账户同一时间只有一名绑定成员。团队其他成员账户仅可查看，不能代为发布、调预算或启停。':'我是小灵。这里的套餐仅供你本人使用。你添加的多个广告账户，共用本服务的积分。' }}
        </span></div>
      </section>
      <div v-if="!unopened || transfer" class="av4-grid">
        <section v-if="role!=='FINANCE'" class="av4-card">
          <div class="av4-card-head"><h2>{{ firstBinding ? (personalMember?'开始你的投放工作':'添加第一个广告账户') : '我的广告账户' }}</h2><router-link v-if="role!=='VIEWER' && user.paidAccess" class="av4-button" :to="{path:'/accounts',query:{tab:'oauth',modal:'add'}}">{{ firstBinding?'绑定我的账户':'自行绑定' }}</router-link></div>
          <p v-if="bindError" class="av4-error" role="status">{{ bindError }}</p>
          <p v-else-if="firstBinding" class="av4-muted">{{ personalMember?'加入成功，现在可以自行绑定广告账户。':'接入后在“广告投放”中创建计划；广告媒体费用由平台另行收取。' }}</p>
          <p v-else-if="!ownAccounts.length" class="av4-muted">暂无本人绑定的广告账户</p>
          <div v-for="binding in ownAccounts" :key="binding.id" class="overview-binding">
            <span class="overview-platform"><AccountIcon name="douyin" /></span>
            <div><strong>{{ binding.account_name || '广告账户' }}</strong><small>ID {{ binding.advertiser_id }} · 绑定人 {{ person }}</small></div>
            <button class="av4-link" type="button" @click="detail=binding">详情</button>
          </div>
        </section>
        <section class="av4-card">
          <div class="av4-card-head"><h2>{{ personalMember?'本人用量与服务':'服务管理' }}</h2></div>
          <dl class="av4-kv">
            <div><dt>当前服务</dt><dd>{{ serviceName }}</dd></div>
            <div v-if="isTeam"><dt>本人身份</dt><dd>{{ teamRoleLabel(user.me?.memberRole) }}</dd></div>
            <div><dt>业务操作范围</dt><dd>{{ role==='FINANCE' || role==='VIEWER' ? '仅限已分配的查看权限' : '仅本人绑定账户' }}</dd></div>
            <div v-if="teamManager"><dt>团队账户查看</dt><dd>全部成员账户，只读监督</dd></div>
            <div v-else-if="personalMember"><dt>付费任务</dt><dd>使用团队统一积分</dd></div>
            <div><dt>个人信息与安全</dt><dd><router-link class="av4-link" :to="accountSecurityPath">管理本人登录信息</router-link></dd></div>
          </dl>
          <div v-if="teamManager" class="overview-shortcuts">
            <button class="av4-button" type="button" :disabled="!directory || !user.paidAccess" @click="invite=true"><AccountIcon name="users" />添加协作者</button>
            <router-link class="av4-button" to="/accounts?tab=oauth&scope=team"><AccountIcon name="id-card" />查看团队账户</router-link>
          </div>
          <div v-if="(personalMember || !isTeam) && periodEnd" class="av4-callout overview-note">
            <AccountIcon name="sparkle" />
            <span v-if="user.paidAccess">订阅有效期至 {{ periodEnd }}，周期积分到期不结转。</span>
            <span v-else>订阅截止时间：{{ periodEnd }}。积分有效期以实际发放批次为准。</span>
          </div>
          <div v-if="transfer" class="av4-callout overview-note"><AccountIcon name="info-line" />
            <span>{{ transfer.canAccept ? '你收到了团队所有权转让请求' : '所有权转让待接收人确认' }}</span>
            <button class="av4-link" type="button" :disabled="ownershipBusy" @click="respondToTransfer">{{ transfer.canAccept ? '接受转让' : '撤回转让' }}</button>
          </div>
        </section>
      </div>
      <AccountSpendDrawer v-if="detail" :account="detail" :workspace-name="overview.name" :binding-name="person" @close="detail=undefined" />
      <TeamMemberDialog v-if="invite" :owner="owner" :workspace-name="overview.name" :directory="directory" :remaining-seats="seatsLeft" @capacity="load" @close="invite=false" @saved="invite=false;load()" />
      <PointBatchDetails v-if="focusedBatch && overview.wallet" :focus-batch="focusedBatch" @close="closeBatch" />
    </template>
  </div>
</template>
<script setup lang="ts">
import { computed,onMounted,ref } from 'vue';
import { useRoute,useRouter } from 'vue-router';
import { ElMessage,ElMessageBox } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { accountSecurityPath,accountTeamPath,canSuperviseTeam,teamRoleLabel } from '@/features/tenant/accountNavigation';
import { isPointBatchId } from '@/features/tenant/inboxPresentation';
import { acceptOwnership,cancelOwnership,pendingOwnership,workspaceAccounts,workspaceDirectory,workspaceOverview,type AccountBinding,type PendingOwnership,type WorkspaceDirectory,type WorkspaceOverview } from '@/features/tenant/workspaceApi';
import { readPointTasks,type PointTaskPage } from '@/features/billing/pointTaskReportApi';
import { formatLedgerPoints } from '@/features/billing/pointLedger';
import { shanghaiDay } from '@/features/tenant/accountSpendDates';
import AccountIcon from './AccountIcon.vue';
import AccountSpendDrawer from './AccountSpendDrawer.vue';
import PointBatchDetails from './PointBatchDetails.vue';
import TeamMemberDialog from './TeamMemberDialog.vue';
import { accountServiceName,maskedPhone,subscriptionEndLabel } from './accountFormat';
const user=useUserStore(),overview=ref<WorkspaceOverview>(),accounts=ref<AccountBinding[]>([]),directory=ref<WorkspaceDirectory>();
const taskUsage=ref<PointTaskPage>(),running=ref<PointTaskPage>(),transfer=ref<PendingOwnership|null>();
const route=useRoute(),router=useRouter(),ownershipBusy=ref(false);
const focusedBatch=computed(()=>isPointBatchId(route.query.pointBatch)?route.query.pointBatch:undefined);
function closeBatch() { void router.replace({query:{...route.query,pointBatch:undefined}}); }
async function respondToTransfer() {
  const current=transfer.value;
  if(!current||ownershipBusy.value)return;
  ownershipBusy.value=true;
  try {
    if(current.canAccept){
      try { await ElMessageBox.confirm('接受后你将成为当前团队所有者；账户绑定、账务和投放不变。','接受所有权',{type:'warning'}); } catch { return; }
      await acceptOwnership(current.id);await user.loadMe();
    }else await cancelOwnership(current.id);
    await load();
  }catch(cause){ElMessage.error(requestFailure(cause).message);}
  finally{ownershipBusy.value=false;}
}
const loading=ref(true),error=ref(''),bindError=ref(''),detail=ref<AccountBinding>(),invite=ref(false);
const role=computed(()=>user.me?.memberRole),owner=computed(()=>role.value==='OWNER'),manager=computed(()=>canSuperviseTeam(role.value));
const isTeam=computed(()=>overview.value?.isTeam??user.me?.teamWorkspace??false);
const serviceName=computed(()=>accountServiceName(isTeam.value,overview.value?.name,user.me?.nickname));
const periodEnd=computed(()=>subscriptionEndLabel(user.me?.periodEnd));
const teamManager=computed(()=>isTeam.value&&manager.value);
const commercial=computed(()=>owner.value||role.value==='FINANCE'||user.me?.memberRoles?.includes('FINANCE'));
const personalMember=computed(()=>isTeam.value&&!manager.value&&role.value!=='FINANCE');
const person=computed(()=>user.me?.nickname||maskedPhone(user.me?.phone));
const ownAccounts=computed(()=>accounts.value.filter(a=>a.bound_user_id===user.me?.userId&&a.status!=='RELEASED'));
const unopened=computed(()=>!user.paidAccess&&!user.me?.subscriptionPlanCode&&!bindError.value&&!accounts.value.length&&!overview.value?.accountsUsed);
const firstBinding=computed(()=>!loading.value&&!bindError.value&&!ownAccounts.value.length&&user.paidAccess&&role.value!=='VIEWER');
const seatsLeft=computed(()=>directory.value?Math.max(0,directory.value.limit-directory.value.used):undefined);
const n=(v?:number)=>v==null?'—':Number(v).toLocaleString('zh-CN',{maximumFractionDigits:4});
interface Metric {label:string;value:string;suffix?:string;to?:string;detail?:string;cta?:string;accent?:boolean}
const protectedCount=computed(()=>accounts.value.filter(b=>b.status==='RELEASING').length);
const metrics=computed<Metric[]>(()=>{
  const available=overview.value?.wallet?.available??overview.value?.availablePoints;
  if(personalMember.value)return [
    {label:'本人绑定账户',value:bindError.value?'—':n(ownAccounts.value.length),suffix:'个',cta:'管理我的账户',to:'/accounts?tab=oauth'},
    {label:'本人进行中任务',value:n(running.value?.totals?.count),suffix:'项',cta:'任务归属当前团队'},
    {label:'本人本期已结算',value:formatLedgerPoints(taskUsage.value?.totals?.used??null),suffix:'积分',cta:'查看本人用量',to:'/accounts?tab=benefits'},
    {label:'扣费来源',value:'团队共享',cta:'每次付费任务单独确认'},
  ];
  return [
    {label:'当前套餐',value:user.me?.displayPlanName||'—',cta:commercial.value?'管理订阅':'查看权益',to:commercial.value?'/subscription':'/accounts?tab=benefits'},
    {label:'广告账户名额',value:n(overview.value?.accountsUsed),suffix:overview.value?.accountLimit?'/ '+n(overview.value.accountLimit)+' 个':'个',
      detail:loading.value||bindError.value?undefined:teamManager.value
        ?'本人绑定 '+ownAccounts.value.length+' 个'+(protectedCount.value?' · 保护期占位 '+protectedCount.value+' 个':'')
        :!isTeam.value?'本人绑定 '+ownAccounts.value.length+' 个':undefined,
      cta:role.value==='FINANCE'?'':'管理账户',to:role.value==='FINANCE'?undefined:'/accounts?tab=oauth'},
    ...(teamManager.value ? [{label:'团队成员',value:directory.value?n(directory.value.used+1):'—',suffix:directory.value?'/ '+n(directory.value.limit+1)+' 人':undefined,cta:'管理成员',to:accountTeamPath}] : []),
    {label:available!=null&&available<0?'积分余额（欠分）':'可用积分',value:n(available),suffix:'积分',cta:'查看用量',to:'/accounts?tab=benefits',accent:true},
  ];
});
async function load() {
  loading.value=true;error.value='';bindError.value='';
  try{
    overview.value=await workspaceOverview();
    const [result,team,ownership]=await Promise.allSettled([workspaceAccounts(),teamManager.value?workspaceDirectory():Promise.resolve(undefined),
      isTeam.value?pendingOwnership():Promise.resolve(null)]);
    if(result.status==='fulfilled')accounts.value=result.value;
    else{accounts.value=[];bindError.value=requestFailure(result.reason).message;}
    if(team.status==='fulfilled')directory.value=team.value;
    if(ownership.status==='fulfilled')transfer.value=ownership.value;
    if(personalMember.value){
      const dates=user.me?.periodStart&&user.me.periodEnd?{from:shanghaiDay(new Date(user.me.periodStart)),to:shanghaiDay(new Date(Math.min(Date.now(),Date.parse(user.me.periodEnd)-1)))}:null;
      [taskUsage.value,running.value]=await Promise.all([dates?readPointTasks(dates,1).catch(()=>undefined):Promise.resolve(undefined),readPointTasks({status:'RUNNING'},1).catch(()=>undefined)]);
    }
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
