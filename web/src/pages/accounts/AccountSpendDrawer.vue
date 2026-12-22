<template>
  <el-drawer :model-value="true" :size="'min(620px, 100vw)'" class="account-v4 account-spend-drawer"
    modal-class="account-spend-overlay" append-to-body @close="emit('close')">
    <template #header="{ titleId }"><div><h2 :id="titleId">{{ account.account_name || '广告账户详情' }}</h2><p class="drawer-subtitle drawer-muted">{{ mine ? '本人绑定账户' : '团队账户 · 只读' }} · 绑定与消耗记录</p></div></template>
    <div class="drawer-stack">
      <dl class="drawer-detail">
        <div><dt>实际广告账户 ID</dt><dd>{{ account.advertiser_id }}</dd></div>
        <div><dt>所属服务</dt><dd>{{ workspaceName || '当前服务' }}</dd></div>
        <div><dt>唯一绑定成员</dt><dd>{{ bindingName || (mine ? '本人' : '团队成员') }}</dd></div>
        <div><dt>当前权限</dt><dd><span class="av4-badge" :class="{ 'av4-badge--neutral': !mine }">{{ mine ? '本人绑定' : '只读查看' }}</span></dd></div>
        <div><dt>服务状态</dt><dd><span class="av4-badge" :class="account.status === 'ACTIVE' ? 'av4-badge--ok' : 'av4-badge--neutral'">{{ state }}</span></dd></div>
      </dl>
      <section>
        <div class="drawer-row drawer-between"><h3>消耗概况</h3><small class="drawer-muted">广告费用与拾个向积分分别计量</small></div>
        <div class="drawer-row drawer-dates" aria-label="消耗统计日期">
          <el-button v-for="preset in presets" :key="preset.key" :type="selected===preset.key?'primary':'default'" plain
            :aria-pressed="selected===preset.key" @click="choose(preset.key)">{{ preset.label }}</el-button>
        </div>
        <form v-if="selected==='custom'" class="drawer-row drawer-dates" @submit.prevent="queryCustom">
          <label>开始日期 <input v-model="draft.from" type="date" required></label>
          <label>结束日期 <input v-model="draft.to" type="date" required></label>
          <el-button native-type="submit">查询</el-button>
        </form>
        <p v-if="dateError" role="alert" class="drawer-muted">{{ dateError }}</p>
        <p class="drawer-muted">{{ range.from }} — {{ range.to }} · 北京时间</p>
        <div v-loading="busy" class="drawer-metrics" :aria-busy="busy">
          <div><span>广告消耗金额 · 元</span><strong>{{ formatAccountSpend(amounts?.cost) }}</strong>
            <small>仅统计可核实的本次绑定数据</small></div>
          <div><span>{{ mine && personalUsage ? '本人任务已结算积分' : '账户已结算积分' }}</span><strong>{{ points ? formatLedgerPoints(points.totals.used) : '—' }}</strong>
            <small v-if="points">冻结 {{ formatLedgerPoints(points.totals.held) }} / 释放 {{ formatLedgerPoints(points.totals.returned) }}</small>
            <router-link :to="usageLink" @click="emit('close')">查看积分明细</router-link>
          </div>
        </div>
      </section>
      <div class="drawer-note">
        <b>广告数据范围</b>
        <p v-if="amounts?.bindingStartedAt">当前服务可用起始日：{{ shanghaiDay(new Date(amounts.bindingStartedAt)) }}。不补齐绑定前历史。</p>
        <p v-if="amounts?.fetchedAt">最近可确认同步：{{ localTime(amounts.fetchedAt) }}</p>
        <p v-if="amounts?.warning" class="drawer-warning">{{ amounts.warning }}</p>
        <p v-if="spendError || pointsError" role="status" class="drawer-warning">{{ [spendError,pointsError].filter(Boolean).join('；') }}</p>
        <p>账户管理只处理绑定、授权与使用记录；广告创建和投放操作请进入「广告投放」。</p>
      </div>
      <section v-if="mine && state==='服务中'" class="drawer-note">
        <h3>本人绑定管理</h3>
        <p>解除后核实在途任务，名额保护 24 小时；不会暂停千川广告。</p>
      </section>
      <p v-if="!mine" class="drawer-muted">你可以查看业务数据与积分记录，不取得该成员的平台投放操作权。</p>
      <section v-if="mayStop && !mine && account.status==='ACTIVE'" class="drawer-note">
        <h3>团队服务管理</h3>
        <p>停止该绑定的新增操作，不暂停平台广告，也不释放账户名额。恢复需绑定人重新授权。</p>
        <el-button type="danger" plain :loading="stopping" @click="stop">停止拾个向服务</el-button>
        <p v-if="stopError" role="alert" class="drawer-warning">{{ stopError }}</p>
      </section>
      <div v-else-if="account.status==='MEMBER_SUSPENDED'" class="drawer-note">
        {{ account.holder_deleted?'原成员已注销，当前绑定待处理，不可继承原授权。':'已停止新增操作，名额仍保留，恢复需绑定人重新授权。' }}
      </div>
    </div>
    <template #footer>
      <div class="av4-actions">
        <router-link v-if="mine && state==='服务中'" class="av4-button av4-button--danger" :to="{path:'/accounts',query:{tab:'oauth',cancel:account.id}}" @click="emit('close')">解除本人绑定</router-link>
        <router-link v-else-if="mine && user.paidAccess && (state==='待重新授权'||account.status==='MEMBER_SUSPENDED')" class="av4-button" to="/accounts?tab=oauth&modal=add" @click="emit('close')">重新授权</router-link>
        <router-link v-if="account.status==='HANDOFF_PENDING' || (mayStop && account.status==='MEMBER_SUSPENDED')" class="av4-button" to="/accounts?tab=workspace-tools" @click="emit('close')">查看交接</router-link>
        <el-button class="drawer-close" @click="emit('close')">关闭</el-button>
      </div>
    </template>
  </el-drawer>
</template>
<script setup lang="ts">
import { computed,onBeforeUnmount,reactive,ref,watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { readPointTasks,type PointTaskPage } from '@/features/billing/pointTaskReportApi';
import { formatLedgerPoints } from '@/features/billing/pointLedger';
import { useUserStore } from '@/stores/user';
import { shanghaiDay,spendRange,validSpendRange,type SpendPreset,type SpendRange } from '@/features/tenant/accountSpendDates';
import { ElMessageBox,ElMessage } from 'element-plus';
import { serviceState } from '@/features/tenant/accountBindingDisplay';
import { stopAccountService,workspaceAccountSpend,type AccountBinding,type AccountSpend } from '@/features/tenant/workspaceApi';
import { canSuperviseTeam } from '@/features/tenant/accountNavigation';
import { formatAccountSpend } from './accountFormat';
import './account-v4.css';
const props=defineProps<{account:AccountBinding;workspaceName?:string;bindingName?:string;mayStop?:boolean}>(),emit=defineEmits<{close:[];stopped:[]}>();
const user=useUserStore();
const mine=computed(()=>props.account.bound_user_id===user.me?.userId);
const personalUsage=computed(()=>!canSuperviseTeam(user.me?.memberRole));
const state=computed(()=>serviceState(props.account));
const stopping=ref(false),stopError=ref('');
async function stop(){
  if(stopping.value || mine.value || !props.mayStop) return;
  const target=props.account;
  stopping.value=true;
  stopError.value='';
  try {
    try {
      await ElMessageBox.confirm('停止「'+target.account_name+'」（'+target.advertiser_id+'）在拾个向的新增操作？平台广告仍可能继续消耗。','确认停止服务',
        {type:'warning',confirmButtonText:'确认停止',cancelButtonText:'取消'});
    } catch {return;}
    if(!props.mayStop || target!==props.account) return;
    await stopAccountService(target);
    ElMessage.success('已停止该账户的拾个向服务');
    emit('stopped');
  } catch(e){stopError.value=requestFailure(e).message;}
  finally{stopping.value=false;}
}
const presets:{key:SpendPreset;label:string}[]=[{key:'today',label:'今日'},{key:'yesterday',label:'昨日'},{key:'week',label:'近7天'},{key:'month',label:'近30天'},{key:'custom',label:'自定义'}];
const selected=ref<SpendPreset>('today'),range=ref<SpendRange>(spendRange('today')),draft=reactive({...range.value});
const amounts=ref<AccountSpend>(),points=ref<PointTaskPage>(),busy=ref(false),spendError=ref(''),pointsError=ref(''),dateError=ref('');
const usageLink=computed(()=>({path:'/accounts',query:{tab:'benefits',binding:props.account.id,from:range.value.from,to:range.value.to}}));
const localTime=(value:string)=>new Date(value).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false});
let active:AbortController|undefined;
function choose(key:SpendPreset) {
  selected.value=key;dateError.value='';
  if(key!=='custom')range.value=spendRange(key);
  else Object.assign(draft,range.value);
}
function queryCustom() {
  if(!validSpendRange(draft)){dateError.value='请选择截至今天、最多 180 天的有效区间。';return;}
  dateError.value='';range.value={...draft};
}
watch([()=>props.account.id,range],async ([id,dates])=>{
  active?.abort();const request=new AbortController();active=request;
  amounts.value=undefined;points.value=undefined;spendError.value='';pointsError.value='';busy.value=true;
  const [a,p]=await Promise.allSettled([workspaceAccountSpend(id,dates.from,dates.to,request.signal),
    readPointTasks({binding:id,...dates},1,request.signal)]);
  if(active!==request||request.signal.aborted)return;
  if(a.status==='fulfilled')amounts.value=a.value;else spendError.value='广告消耗：'+requestFailure(a.reason).message;
  if(p.status==='rejected')pointsError.value='积分：'+requestFailure(p.reason).message;
  else if(p.value?.totals?.used!=null)points.value=p.value;
  else pointsError.value='积分汇总暂不可用，请稍后重试。';
  busy.value=false;
},{immediate:true});
onBeforeUnmount(()=>active?.abort());
</script>
<style scoped>
:global(.account-spend-overlay) { background: rgb(26 27 46 / 38%); backdrop-filter: blur(3px); }
:global(.account-spend-drawer.el-drawer) {
  --el-drawer-padding-primary: 24px;
  background: var(--av4-card); color: var(--av4-ink); border-radius: 12px 0 0 12px;
  font: 12px/1.6 system-ui, -apple-system, "Segoe UI", Roboto, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Helvetica Neue", Arial, sans-serif;
}
:global(.account-spend-drawer .el-drawer__header) {
  margin: 0; padding: 22px var(--el-drawer-padding-primary) 17px; border-bottom: 1px solid var(--av4-line); align-items: flex-start;
}
:global(.account-spend-drawer .el-drawer__close-btn) { line-height: 1; font-size: 16px; color: var(--av4-muted); }
:global(.account-spend-drawer .el-drawer__body) { padding: 24px var(--el-drawer-padding-primary) 16px; }
:global(.account-spend-drawer .el-drawer__footer) {
  padding: 12px var(--el-drawer-padding-primary); border-top: 1px solid var(--av4-line);
  background: color-mix(in srgb, var(--av4-soft) 35%, var(--av4-card));
}
h2,h3 { margin: 0; color: var(--av4-ink); font-weight: 650; }
h2 { font-size: 18px; line-height: 1.4; }
h3 { font-size: 14px; line-height: 1.45; }
.drawer-subtitle { margin: 6px 0 0; }
.drawer-stack { display: grid; gap: 20px; }
.drawer-row { display: flex; gap: 7px; flex-wrap: wrap; align-items: center; }
.drawer-between { justify-content: space-between; }
.drawer-dates { margin-top: 12px; }
.drawer-dates .el-button { margin-left: 0; }
.drawer-muted { color: var(--av4-muted); font-size: 11px; }
.drawer-dates .el-button, .drawer-close {
  height: 30px; padding-inline: 10px; border-radius: 6px; border-color: var(--av4-line); background: var(--av4-card);
  color: var(--av4-muted); font: inherit; font-weight: 500;
}
.drawer-dates .el-button:hover, .drawer-close:hover { border-color: var(--av4-brand); color: var(--av4-brand); }
.drawer-dates .el-button[aria-pressed="true"] {
  border-color: color-mix(in srgb, var(--av4-brand) 24%, var(--av4-line)); background: var(--av4-selected); color: var(--av4-brand);
}
.drawer-detail,.drawer-metrics,.drawer-note {
  margin: 0; border: 1px solid var(--av4-line); border-radius: 9px; padding: 16px; background: var(--av4-soft);
}
.drawer-detail { display: grid; gap: 10px; }
.drawer-detail div { display: flex; justify-content: space-between; align-items: center; min-height: 22px; gap: 12px; }
.drawer-detail dt { color: var(--av4-muted); flex: none; }
.drawer-detail dd { margin: 0; color: var(--av4-ink); font-weight: 600; text-align: right; overflow-wrap: anywhere; }
.drawer-detail .av4-badge { font-size: 10px; font-weight: 500; }
.drawer-metrics { display: grid; grid-template-columns: 1fr 1fr; text-align: center; }
.drawer-metrics > div { display: grid; grid-template-rows: auto auto 1fr; align-items: baseline; gap: 7px; min-width: 0; padding-inline: 6px; }
.drawer-metrics > div + div { border-left: 1px solid var(--av4-line); }
.drawer-metrics :is(small,span) { color: var(--av4-muted); font-size: 11px; }
.drawer-metrics strong {
  font-size: 20px; font-weight: 680; line-height: 1.35; font-variant-numeric: tabular-nums;
  color: color-mix(in srgb, var(--av4-ink) 70%, var(--av4-brand)); overflow-wrap: anywhere;
}
.drawer-metrics a { color: var(--av4-brand); font-size: 11px; }
.drawer-note { border: 0; font-size: 11px; color: var(--av4-muted); }
.drawer-note b { color: var(--av4-ink); font-weight: 600; }
.drawer-note p { margin: 7px 0 0; }
.drawer-note .drawer-warning { color: var(--av4-warn); }
.drawer-note p:last-child { margin-bottom: 0; }
@media (max-width: 540px) {
  :global(.account-spend-drawer.el-drawer) { --el-drawer-padding-primary: 16px; border-radius: 0; }
  .drawer-dates .el-button, .drawer-close { min-height: 36px; }
  .drawer-detail,.drawer-metrics,.drawer-note { padding: 12px; }
}
</style>
