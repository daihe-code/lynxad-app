<template>
  <el-drawer :model-value="true" :size="'min(520px, 100vw)'" append-to-body @close="emit('close')">
    <template #header><div><h2>{{ account.account_name || '广告账户详情' }}</h2><p class="drawer-muted">{{ mine ? '本人绑定账户' : '团队账户 · 只读' }} · 绑定与消耗记录</p></div></template>
    <div class="drawer-stack">
      <dl class="drawer-detail">
        <div><dt>实际广告账户 ID</dt><dd>{{ account.advertiser_id }}</dd></div>
        <div><dt>所属服务</dt><dd>{{ workspaceName || '当前服务' }}</dd></div>
        <div><dt>唯一绑定成员</dt><dd>{{ bindingName || (mine ? '本人' : '团队成员') }}</dd></div>
        <div><dt>当前权限</dt><dd>{{ mine ? '本人绑定' : '只读查看' }}</dd></div>
        <div><dt>服务状态</dt><dd>{{ state }}</dd></div>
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
        <div v-loading="busy" class="drawer-metrics">
          <div><span>广告消耗金额 · 元</span><strong>{{ amounts?.cost == null ? '—' : Number(amounts.cost).toLocaleString('zh-CN',{style:'currency',currency:'CNY'}) }}</strong>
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
        <p v-if="amounts?.warning">{{ amounts.warning }}</p>
        <p v-if="spendError || pointsError" role="status">{{ [spendError,pointsError].filter(Boolean).join('；') }}</p>
        <p>账户管理只处理绑定、授权与使用记录；广告创建和投放操作请进入「广告投放」。</p>
      </div>
    </div>
    <template #footer><el-button @click="emit('close')">关闭</el-button></template>
  </el-drawer>
</template>
<script setup lang="ts">
import { computed,onBeforeUnmount,reactive,ref,watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { readPointTasks,type PointTaskPage } from '@/features/billing/pointTaskReportApi';
import { formatLedgerPoints } from '@/features/billing/pointLedger';
import { useUserStore } from '@/stores/user';
import { shanghaiDay,spendRange,validSpendRange,type SpendPreset,type SpendRange } from '@/features/tenant/accountSpendDates';
import { workspaceAccountSpend,type AccountBinding,type AccountSpend } from '@/features/tenant/workspaceApi';
import { canSuperviseTeam } from '@/features/tenant/accountNavigation';
const props=defineProps<{account:AccountBinding;workspaceName?:string;bindingName?:string}>(),emit=defineEmits<{close:[]}>();
const user=useUserStore();
const mine=computed(()=>props.account.bound_user_id===user.me?.userId);
const personalUsage=computed(()=>!canSuperviseTeam(user.me?.memberRole));
const state=computed(()=>({ACTIVE:'服务中',REVIEW_REQUIRED:'待核验',MEMBER_SUSPENDED:'待本人重新授权',HANDOFF_PENDING:'待交接',RELEASING:'解绑保护期',RELEASED:'已解绑'} as Record<string,string>)[props.account.status] || '—');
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
  if(p.status==='fulfilled')points.value=p.value;else pointsError.value='积分：'+requestFailure(p.reason).message;
  busy.value=false;
},{immediate:true});
onBeforeUnmount(()=>active?.abort());
</script>
<style scoped>
h2,h3 { margin: 0; color: var(--el-text-color-primary); }
h2 { font-size: 19px; } h3 { font-size: 15px; }
.drawer-stack { display: grid; gap: 18px; }
.drawer-row { display: flex; gap: 7px; flex-wrap: wrap; align-items: center; }
.drawer-between { justify-content: space-between; }
.drawer-dates { margin-top: 12px; }
.drawer-dates .el-button { margin-left: 0; }
.drawer-muted { color: var(--el-text-color-secondary); font-size: 12px; }
.drawer-detail,.drawer-metrics,.drawer-note { margin: 0; border: 1px solid var(--el-border-color-lighter); border-radius: 10px; padding: 15px; background: var(--el-fill-color-lighter); }
.drawer-detail { display: grid; gap: 12px; }
.drawer-detail div { display: flex; justify-content: space-between; gap: 10px; }
.drawer-detail dt { color: var(--el-text-color-secondary); flex: none; }
.drawer-detail dd { margin: 0; text-align: right; overflow-wrap: anywhere; }
.drawer-metrics { display: grid; grid-template-columns: 1fr 1fr; text-align: center; }
.drawer-metrics > div { display: grid; gap: 7px; padding-inline: 6px; content-visibility: auto; }
.drawer-metrics > div + div { border-left: 1px solid var(--el-border-color-lighter); }
.drawer-metrics :is(small,span) { color: var(--el-text-color-secondary); font-size: 12px; }
.drawer-metrics strong { font-size: 22px; color: var(--el-text-color-primary); overflow-wrap: anywhere; }
.drawer-metrics a,.drawer-note { font-size: 12px; }
.drawer-note p:last-child { margin-bottom: 0; }
</style>
