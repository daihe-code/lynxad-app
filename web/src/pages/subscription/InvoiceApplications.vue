<template>
  <section class="acct-card applications">
    <h2 class="acct-card__t">发票管理</h2>
    <p>查看开票进度、下载已开电子发票，或处理异常。</p>
    <form @submit.prevent="search">
      <label>开票状态<select v-model="form.status"><option value="">全部状态</option>
        <option v-for="(label,value) in statuses" :key="value" :value="value">{{ label }}</option>
      </select></label>
      <label>开始日期<input type="date" v-model="form.from"></label>
      <label>结束日期<input type="date" v-model="form.to"></label>
      <label>订单号 / 发票抬头<input type="search" v-model.trim="form.search" placeholder="搜索订单或抬头" maxlength="100"></label>
      <div class="buttons">
        <button type="submit" class="obtn" :disabled="loading">查询</button>
        <button type="button" class="link-act" @click="reset">重置</button>
      </div>
    </form>
    <p role="alert" v-if="error" class="account-error">{{ error }}</p>
    <p v-if="loading" role="status">正在查询开票记录…</p>
    <template v-else-if="result">
      <div v-if="result.items.length" class="overflow-x-auto">
        <table class="btable">
          <thead><tr><th>申请时间</th><th>关联订单</th><th>发票抬头</th><th>申请金额</th><th>状态</th><th>操作</th></tr></thead>
          <tbody><tr v-for="row in result.items" :key="row.id">
            <td>{{ billTime(row.requestedAt).slice(0,10) }}<small>{{ billTime(row.requestedAt).slice(11) }}</small></td>
            <td>{{ row.orderId }}</td><td>{{ row.title }}<small>{{ row.kind==='COMPANY'?'单位':'个人' }} · 电子普通发票</small></td>
            <td>{{ money(row.amountFen) }}<small v-if="row.reversedFen">已红冲 {{ money(row.reversedFen) }}</small></td>
            <td><span class="status" :class="row.status">{{ statuses[row.status] || '待核对' }}</span></td>
            <td>
              <button class="link-act" @click="emit('inspect',row.orderId)">{{ row.status==='FAILED'?'查看原因':'详情' }}</button>
              <button v-if="row.documentId" class="link-act" @click="emit('download',row.documentId)">下载发票</button>
            </td>
          </tr></tbody>
        </table>
      </div>
      <p v-else class="nodata">没有符合条件的开票记录。</p>
      <div class="buttons pages"><span>共 {{ result.count }} 条记录</span><span>每页10条</span>
        <button class="obtn" v-if="result.page>1" @click="read(result.page-1)">上一页</button>
        <b>{{ result.page }}</b>
        <button class="obtn" v-if="result.page*10<result.count" @click="read(result.page+1)">下一页</button>
      </div>
    </template>
    <button v-else-if="error" class="link-act" @click="search">重试</button>
  </section>
</template>

<script setup lang="ts">
import { onBeforeUnmount,onMounted,reactive,ref,watch } from 'vue';
import { apiGet } from '@/api/http';
import { requestFailure } from '@/api/apiErrors';
import { billTime } from '@/features/billing/paymentBillFormat';
import { formatPlanPrice as money } from '@/features/billing/subscriptionPresentation';

const props=defineProps<{revision:number}>();
const emit=defineEmits<{inspect:[id:string];download:[id:string]}>();
const statuses={PENDING:'待开票',PROCESSING:'开票中',ISSUED:'已开票',FAILED:'开票失败',REVERSING:'发票调整中',REVERSED:'已红冲',REVIEW:'待核对'};
interface Invoice {
  id:string;orderId:string;title:string;kind:string;amountFen:number;reversedFen:number;
  status:keyof typeof statuses;requestedAt:string;documentId?:string;
}
interface Page { items:Invoice[];count:number;page:number }
const empty=()=>({status:'',from:'',to:'',search:''});
const form=reactive(empty()),result=ref<Page>(),error=ref(''),loading=ref(false);
let applied=empty(),request:AbortController|undefined;

async function read(page:number){
  request?.abort();
  const controller=request=new AbortController();
  loading.value=true;error.value='';result.value=undefined;
  const filters=Object.fromEntries(Object.entries(applied).filter(([,value])=>value));
  try{
    const data=await apiGet<Page>('/api/v1/billing/invoices/applications',{params:{...filters,page},signal:controller.signal});
    if(!controller.signal.aborted)result.value=data;
  } catch(e){
    if(!controller.signal.aborted)error.value=requestFailure(e).message;
  } finally{
    if(!controller.signal.aborted)loading.value=false;
  }
}
function search(){
  if(form.from && form.to && form.from>form.to){error.value='开始日期不能晚于结束日期';return;}
  applied={...form};
  void read(1);
}
function reset(){Object.assign(form,empty());search();}
onMounted(search);
watch(()=>props.revision,()=>read(1));
onBeforeUnmount(()=>request?.abort());
</script>

<style scoped>
.applications h2 { font-size:19px; }
.applications > p:not(.account-error) { color:var(--av4-muted); font-size:13px; margin:5px 0 20px; }
form { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:12px; align-items:end; margin-bottom:20px; }
label { display:grid; min-width:0; gap:6px; color:var(--av4-muted); font-size:12px; }
input,select { min-width:0; height:40px; padding:6px 12px; border:1px solid var(--av4-line); border-radius:8px; background:var(--av4-card); color:var(--av4-ink); }
.btable { width:100%; min-width:760px; }
.btable :is(th,td) { text-align:left; font-size:12px; padding:16px 14px; border-bottom:1px solid var(--av4-line); overflow-wrap:anywhere; max-width:220px; }
.btable th,.status { color:var(--av4-muted); background:var(--av4-soft); }
.status { padding:4px 7px; border-radius:5px; white-space:nowrap; }
.ISSUED { color:var(--av4-ok); }
.FAILED,.REVERSING { color:var(--el-color-warning); }
.btable small { display:block; margin-top:4px; font-size:11px; color:var(--av4-muted); }
.btable button { display:block; margin-block:5px; }
.buttons { display:flex; align-items:center; gap:12px; flex-wrap:wrap; }
.pages { margin-top:16px; font-size:12px; color:var(--av4-muted); }
.pages span:first-child { margin-right:auto; }
@container (max-width:720px) { form { grid-template-columns:repeat(2,minmax(0,1fr)); } }
@container (max-width:440px) { form { grid-template-columns:minmax(0,1fr); } }
</style>
