<template>
  <section class="acct-card" :class="{'usage-records':subscription}" aria-labelledby="point-task-heading">
    <header class="acct-card__hd">
      <div><h2 id="point-task-heading" class="acct-card__t">{{ subscription?'积分消耗记录':'积分明细' }}</h2>
        <p v-if="subscription" class="acct-hint">查看每次生成和消费使用的积分，支持按广告账户、使用人和时间查询。</p></div>
      <button v-if="!subscription" class="ltool__btn" type="button" :disabled="loading || exporting || dirty || !!failure || !data?.totals.count" @click="download">
        <AccountIcon name="download" />{{ exporting ? '导出中…' : '导出明细' }}
      </button>
    </header>
    <p v-if="!subscription" class="acct-hint">{{ applied.serviceMonth?'本服务月 · ':'' }}已完成按入账时间，未结算按提交时间。</p>
    <form class="task-filters" aria-label="积分任务筛选" @submit.prevent="search">
      <label>广告账户<select v-model="form.binding"><option value="">全部账户</option><option v-for="item in data?.accounts" :key="item.id" :value="item.id">{{ choiceLabel(item) }}</option></select></label>
      <label v-if="canChooseActor">使用人<select v-model="form.actor"><option value="">全部使用人</option><option v-for="item in data?.actors" :key="item.id" :value="item.id">{{ item.label }}</option></select></label>
      <label v-else>使用人 · 本人<input type="text" :value="user.me?.nickname || '本人'" readonly /></label>
      <label>使用类型<select v-model="form.type"><option value="">全部类型</option><option v-for="(label,key) in pointTypes" :key="key" :value="key">{{ label }}</option></select></label>
      <label>任务状态<select v-model="form.status"><option value="">全部状态</option><option v-for="(label,key) in pointStatuses" :key="key" :value="key">{{ label }}</option></select></label>
      <label>开始日期<input v-model="form.from" type="date" /></label>
      <label>结束日期<input v-model="form.to" type="date" /></label>
      <div class="filter-actions">
        <button class="obtn" :disabled="loading" type="submit">查询</button>
        <button :class="subscription?'link-act':'obtn'" type="button" @click="reset">重置</button>
      </div>
      <div v-if="subscription" class="filter-actions task-export">
        <span>北京时间 · {{ applied.serviceMonth?'本服务月 · ':'' }}已完成按入账时间，未结算按提交时间</span>
        <button class="obtn" type="button" :disabled="loading || exporting || dirty || !!failure || !data?.totals.count" @click="download">
          <AccountIcon name="download" />{{ exporting ? '导出中…' : '导出明细' }}
        </button>
      </div>
    </form>
    <p v-if="filterError" class="account-error" role="alert">{{ filterError }}</p>
    <p v-if="loading" class="acct-hint" role="status">正在加载积分明细…</p>
    <p v-else-if="failure" class="account-error" role="alert">{{ failure }} <button class="link-act" @click="read(page)">重试</button></p>
    <template v-else-if="data">
      <p class="acct-hint task-totals">当前筛选　<b>{{ data.totals.count }}</b> 条记录　 已使用 <b>{{ data.totals.used }}</b> 积分　 暂占 {{ data.totals.held }} 积分　 已退回 / 冲抵 {{ data.totals.returned }} 积分</p>
      <div v-if="data.items.length" class="overflow-x-auto">
        <table v-if="subscription" class="btable">
          <thead><tr><th scope="col">使用项目 / 日期</th><th scope="col">广告账户</th><th scope="col">使用人</th><th scope="col">积分状态</th><th scope="col">操作</th></tr></thead>
          <tbody><tr v-for="row in data.items" :key="row.id">
            <td><button type="button" class="task-name" @click="selectedTask=row">{{ row.name }}</button>
              <span class="btable__note">{{ pointTaskTypes(row) }} · {{ row.taskKey }} · {{ pointTaskTime(row.reportAt) || '—' }}（{{ pointBasis[row.basis] }}）</span></td>
            <td>{{ pointTaskAccount(row) }}<span v-if="row.advertiserId" class="btable__note">ID {{ row.advertiserId }}</span></td>
            <td>{{ row.actor }}</td>
            <td><span class="task-status" :class="row.status">{{ pointStatuses[row.status] }}</span>
              <span class="btable__note">已使用 {{ row.used }}<template v-if="Number(row.held)"> / 暂占 {{ row.held }}</template><template v-if="Number(row.returned)"> / 退回 {{ row.returned }}</template> 积分</span></td>
            <td><button class="link-act" type="button" :aria-label="'积分详情：'+row.name" @click="selectedTask=row">积分详情</button></td>
          </tr></tbody>
        </table>
        <table v-else class="btable">
          <thead><tr><th scope="col">入账 / 提交时间</th><th scope="col">任务 / 类型</th><th scope="col">广告账户</th><th scope="col">使用人</th><th scope="col">状态</th><th scope="col">已使用</th><th scope="col">暂占</th><th scope="col">退回 / 冲抵</th></tr></thead>
          <tbody><tr v-for="row in data.items" :key="row.id">
            <td class="account-nowrap">{{ pointTaskTime(row.reportAt) || '—' }}<span class="btable__note">{{ pointBasis[row.basis] }}</span></td>
            <td><button type="button" class="link-act" :aria-label="`查看 ${row.name} 的扣分批次`" @click="selectedTask=row">{{ row.name }}</button><span class="btable__note">{{ pointTaskTypes(row) }}</span><span class="btable__note task-id">{{ row.taskKey }}</span></td>
            <td>{{ pointTaskAccount(row) }}<span v-if="row.advertiserId" class="btable__note">ID {{ row.advertiserId }}</span></td>
            <td>{{ row.actor }}</td><td>{{ pointStatuses[row.status] }}</td><td>{{ row.used }}</td><td>{{ row.held }}</td><td>{{ row.returned }}</td>
          </tr></tbody>
        </table>
      </div>
      <p v-else class="nodata">没有符合条件的积分明细</p>
      <div v-if="data.totals.count>data.pageSize" class="task-pages">
        <button class="obtn" :disabled="page<=1 || dirty" @click="read(page-1)">上一页</button><span>{{ page }} / {{ Math.ceil(data.totals.count/data.pageSize) }}</span>
        <button class="obtn" :disabled="page*data.pageSize>=data.totals.count || dirty" @click="read(page+1)">下一页</button>
      </div>
    </template>
  </section>
  <PointBatchDetails v-if="selectedTask" :key="selectedTask.id" :task="selectedTask" @close="selectedTask=undefined" />
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { exportPointTasks,readPointTasks,type PointTaskChoice,type PointTaskFilters,type PointTaskPage,type PointTaskRow,type PointTaskStatus,type PointTaskType } from '@/features/billing/pointTaskReportApi';
import { pointBasis,pointStatuses,pointTaskAccount,pointTasksCsv,pointTaskTime,pointTaskTypes,pointTypes } from '@/features/billing/pointTaskReportFormat';
import AccountIcon from './AccountIcon.vue';
import PointBatchDetails from './PointBatchDetails.vue';
import { csvDownload } from './accountFormat';

const props=defineProps<{ subscription?: boolean; owner: boolean; serviceMonth?:boolean; refreshKey: number; initialFilter?: Pick<PointTaskFilters,'binding'|'actor'|'from'|'to'> }>();
const user=useUserStore();
const empty=()=>({ binding:'',actor:'',type:'' as PointTaskType | '',status:'' as PointTaskStatus | '',from:'',to:'' });
const form=reactive({...empty(),binding:props.initialFilter?.binding||'',actor:props.initialFilter?.actor||'',from:props.initialFilter?.from||'',to:props.initialFilter?.to||''}),
  applied=ref<PointTaskFilters>(props.initialFilter || (props.serviceMonth?{serviceMonth:true}:{}));
const data=ref<PointTaskPage>(),page=ref(1),loading=ref(true),exporting=ref(false),failure=ref(''),filterError=ref('');
const selectedTask=ref<PointTaskRow>();
const canChooseActor=computed(()=>props.owner&&!data.value?.ownOnly);
const draft=(): PointTaskFilters=>({ serviceMonth:props.serviceMonth&&!form.from&&!form.to||undefined,binding:form.binding||undefined,actor:canChooseActor.value&&form.actor||undefined,
  type:form.type||undefined,status:form.status||undefined,from:form.from||undefined,to:form.to||undefined });
const dirty=computed(()=>JSON.stringify(applied.value)!==JSON.stringify(draft()));
const principal=()=>[user.me?.tenantId,user.me?.userId,user.me?.memberRole,props.owner].join('/');
const choiceLabel=(item: PointTaskChoice)=>item.suffix?`${item.label} · ${item.suffix}`:item.label;
const lifetime=new AbortController();
let activeRead: AbortController | undefined;

async function read(next: number) {
  activeRead?.abort();const current=new AbortController();activeRead=current;
  const scope=principal();loading.value=true;failure.value='';page.value=next;
  try {
    const result=await readPointTasks(applied.value,next,current.signal);
    if(!current.signal.aborted&&scope===principal())data.value=result;
  } catch(error) {
    if(!current.signal.aborted&&scope===principal()){data.value=undefined;failure.value=requestFailure(error).message;}
  } finally {if(activeRead===current)loading.value=false;}
}
function search(){
  filterError.value='';
  if(form.from&&form.to&&form.from>form.to){filterError.value='开始日期不能晚于结束日期';return;}
  applied.value=draft();void read(1);
}
function reset(){Object.assign(form,empty());search();}
function showRunning(){
  Object.assign(form,empty(),{status:'RUNNING'});
  search();
}
defineExpose({showRunning});
async function download(){
  if(dirty.value||!data.value?.totals.count||exporting.value)return;
  const filters=applied.value,scope=principal();exporting.value=true;
  try {
    const rows=await exportPointTasks(filters,lifetime.signal);
    if(lifetime.signal.aborted||scope!==principal()||filters!==applied.value||dirty.value)return;
    if(rows.length)csvDownload('积分明细.csv',pointTasksCsv(rows));else ElMessage.info('没有可导出的积分明细');
  } catch(error){if(!lifetime.signal.aborted&&scope===principal())requestFailure(error).notifyOnce(ElMessage.error);}
  finally {exporting.value=false;}
}
watch(()=>props.owner,()=>{data.value=undefined;selectedTask.value=undefined;reset();});
watch(()=>props.refreshKey,()=>{void read(page.value);});
onMounted(()=>{void read(1);});
onBeforeUnmount(()=>{activeRead?.abort();lifetime.abort();});
</script>

<style scoped>
.task-filters,.task-pages{display:flex;flex-wrap:wrap;align-items:end;gap:12px;margin:12px 0}
.task-filters label{display:grid;gap:4px}
.task-filters select,.task-filters input{min-height:34px;max-width:230px;padding:4px 8px;border:1px solid var(--el-border-color);border-radius:6px;background:var(--el-bg-color);color:var(--el-text-color-primary)}
.task-filters input[readonly]{max-width:92px}
.task-pages{justify-content:end;align-items:center}
.task-totals{margin:12px 0}
.task-id{max-width:200px;overflow-wrap:anywhere}
.filter-actions { display:flex; align-items:center; gap:12px; }
.usage-records .acct-card__t { font-size:19px; }
.usage-records .acct-hint { font-size:13px; color:var(--av4-muted); margin-top:4px; }
.usage-records .task-filters { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:14px; margin:22px 0; color:var(--av4-muted); font-size:12px; }
.usage-records .task-filters :is(select,input) { height:40px; width:100%; min-width:0; max-width:none; padding:6px 12px; border-color:var(--av4-line); border-radius:8px; }
.usage-records .task-filters label { min-width:0; gap:6px; }
.task-export { justify-self:end; font-size:11px; }
.task-export button { display:flex; align-items:center; white-space:nowrap; gap:6px; }
.task-export svg { width:14px; height:14px; }
.usage-records .task-totals { padding:14px 17px; font-size:12px; background:var(--av4-soft); border-radius:10px; margin-bottom:16px; }
.task-totals b { color:var(--av4-brand); font-size:15px; }
.usage-records .btable { width:100%; min-width:760px; table-layout:fixed; }
.usage-records .btable :is(th,td) { text-align:left; border-bottom:1px solid var(--av4-line); padding:17px 14px; overflow-wrap:anywhere; font-size:12px; }
.usage-records .btable th { background:var(--av4-soft); color:var(--av4-muted); }
.usage-records .btable th:first-child { width:30%; }
.usage-records .btable th:nth-child(2) { width:22%; }
.usage-records .btable th:nth-child(3) { width:11%; }
.usage-records .btable th:last-child { width:13%; }
.usage-records .btable__note { display:block; font-size:11px; color:var(--av4-muted); margin-top:6px; }
.task-name { font-weight:600; text-align:left; }
.task-status { display:inline-block; padding:3px 7px; background:var(--av4-soft); border-radius:6px; font-size:11px; }
.task-status.COMPLETED { color:var(--av4-ok); background:color-mix(in srgb,var(--av4-ok) 10%,transparent); }
.task-status.RUNNING { color:var(--el-color-warning); background:var(--el-color-warning-light-9); }
@container (max-width:900px) {
  .usage-records .task-filters { grid-template-columns:repeat(2,minmax(0,1fr)); }
  .task-export { flex-wrap:wrap; justify-content:flex-end; }
}
@container (max-width:440px) {
  .usage-records .task-filters { gap:10px 8px; }
  .task-export { grid-column:1/-1; justify-content:space-between; justify-self:stretch; }
}
</style>
