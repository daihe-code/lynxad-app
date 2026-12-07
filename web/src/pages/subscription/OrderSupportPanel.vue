<template>
  <section class="order-support" aria-labelledby="order-support-title">
    <div class="order-support-title">
      <h2 id="order-support-title">订单售后</h2>
      <el-button link type="primary" :disabled="busy" @click="start">提交售后申请</el-button>
    </div>
    <p v-if="listError" role="alert">{{ listError }} <el-button link @click="load">重试</el-button></p>
    <ul v-if="rows.length">
      <li v-for="item in rows" :key="item.id">
        <el-button link type="primary" :disabled="busy" @click="open(item)">{{ supportKinds[item.kind] }}</el-button>
        <span> · {{ supportStatuses[item.status] }}</span>
      </li>
    </ul>
    <el-dialog v-model="visible" :title="editing ? '提交订单售后申请' : '售后进度'" width="min(530px, 94vw)"
      :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy">
      <template v-if="editing">
        <el-form label-position="top" @submit.prevent="save">
          <el-form-item label="售后类型"><el-select v-model="kind" aria-label="售后类型" :disabled="busy" @change="newToken">
            <el-option v-for="(label,key) in availableKinds" :key="key" :value="key" :label="label" />
          </el-select></el-form-item>
          <el-form-item v-if="needsTask" label="原生成任务编号" required>
            <el-input v-model.trim="taskKey" maxlength="128" :disabled="busy" placeholder="复制「积分明细」中的任务编号" @input="newToken" />
          </el-form-item>
          <el-form-item label="问题说明" required>
            <el-input v-model="message" type="textarea" :rows="4" maxlength="1000" show-word-limit :disabled="busy"
              placeholder="说明问题，不要填写密码、验证码或银行卡号" @input="newToken" />
          </el-form-item>
        </el-form>
      </template>
      <template v-else-if="active">
        <p>{{ supportKinds[active.ticket.kind] }} · {{ supportStatuses[active.ticket.status] }}</p>
        <p v-if="active.ticket.outcome && !active.compensation?.redoStatus">{{ supportOutcomes[active.ticket.outcome] }}</p>
        <p v-if="active.compensation">
          {{ compensationNames[active.compensation.effect] }}：
          <template v-if="active.compensation.points">{{ active.compensation.points }} 积分已退回原批次</template>
          <template v-else-if="active.compensation.afterEnd">顺延至 {{ formatTime(active.compensation.afterEnd) }}</template>
          <template v-else-if="active.compensation.redoStatus">
            {{ active.compensation.redoNeedsReview ? '补做结果待人工核对' : supportRedoStatuses[active.compensation.redoStatus] }}
            <el-button v-if="!['SUCCEEDED','FAILED','WAIT_CLOSED'].includes(active.compensation.redoStatus)" link type="primary"
              :disabled="busy" @click="refreshProgress">刷新</el-button>
          </template>
        </p>
        <p v-if="active.ticket.taskKey">原任务：{{ active.ticket.taskKey }}</p>
        <p v-if="active.redeemRedoUntil">一次性补做资格有效至 {{ formatTime(active.redeemRedoUntil) }}。</p>
        <ol class="support-timeline">
          <li v-for="event in active.events" :key="event.version">
            <strong>{{ supportEventLabel(event.action) }}</strong> · {{ formatTime(event.at) }}
            <div>{{ event.note }}</div>
          </li>
        </ol>
        <el-form-item v-if="active.ticket.status === 'NEED_INFO'" label="补充说明" required>
          <el-input v-model="message" type="textarea" :rows="3" maxlength="1000" show-word-limit :disabled="busy" />
        </el-form-item>
      </template>
      <p v-if="error" class="support-error" role="alert">{{ error }}</p>
      <template #footer>
        <el-button :disabled="busy" @click="visible = false">关闭</el-button>
        <el-button v-if="!editing&&active?.redeemRedoUntil" type="primary" :loading="busy" @click="redeem">领取免积分补做</el-button>
        <el-button v-if="editing || active?.ticket.status === 'NEED_INFO'" type="primary" :loading="busy"
          :disabled="message.trim().length < 2 || (editing && needsTask && !taskKey)" @click="save">
          {{ editing ? '提交申请' : '提交补充资料' }}
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed,onBeforeUnmount,onMounted,ref } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { compensationNames,createOrderSupport,getOrderSupport,listOrderSupport,redeemOrderRedo,replyOrderSupport,supportEventLabel,supportKinds,supportOutcomes,supportRedoStatuses,supportStatuses,
  type CustomerSupportView,type SupportKind,type SupportTicket } from '@/features/billing/orderSupportApi';

const props=defineProps<{orderId:string;paid:boolean}>();
const controller=new AbortController(), signal=controller.signal;
const rows=ref<SupportTicket[]>([]),active=ref<CustomerSupportView>(),listError=ref(''),error=ref('');
const visible=ref(false),editing=ref(false),busy=ref(false),kind=ref<SupportKind>('ORDER_HELP'),taskKey=ref(''),message=ref('');
let requestId='';
const needsTask=computed(()=>['SAME_SPEC_REDO','POINT_CORRECTION'].includes(kind.value));
const availableKinds=computed(()=>props.paid?supportKinds:{ ORDER_HELP:supportKinds.ORDER_HELP,REFUND_REVIEW:supportKinds.REFUND_REVIEW });
const formatTime=(value:string)=>new Date(value).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false});
async function load(){
  listError.value='';
  try{rows.value=await listOrderSupport(props.orderId,signal);}
  catch(failure){if(!signal.aborted)listError.value=requestFailure(failure).message;}
}
function newToken(){ requestId=''; }
function start(){
  kind.value='ORDER_HELP';taskKey.value='';message.value='';error.value='';active.value=undefined;
  newToken();editing.value=true;visible.value=true;
}
async function open(item:SupportTicket){
  if(busy.value)return;
  busy.value=true;editing.value=false;active.value=undefined;message.value='';error.value='';visible.value=true;
  try{active.value=await getOrderSupport(props.orderId,item.id,signal);}
  catch(failure){if(!signal.aborted)error.value=requestFailure(failure).message;}
  finally{busy.value=false;}
}
async function refreshProgress(){
  if(busy.value||!active.value)return;
  busy.value=true;error.value='';
  try{active.value=await getOrderSupport(props.orderId,active.value.ticket.id,signal);}
  catch(failure){if(!signal.aborted)error.value=requestFailure(failure).message;}
  finally{busy.value=false;}
}
async function redeem(){
  if(busy.value||!active.value?.redeemRedoUntil)return;
  const ticket=active.value.ticket;busy.value=true;error.value='';
  try{active.value=await redeemOrderRedo(props.orderId,ticket,signal);void load();}
  catch(failure){
    if(!signal.aborted){error.value=requestFailure(failure).message;
      try{active.value=await getOrderSupport(props.orderId,ticket.id,signal);}catch{ /* Preserve the original operation error. */ }}
  }finally{busy.value=false;}
}
async function save(){
  if(busy.value||message.value.trim().length<2)return;
  const item=active.value?.ticket;
  if(!editing.value&&item?.status!=='NEED_INFO')return;
  busy.value=true;error.value='';
  try{
    if(editing.value){
      requestId ||= crypto.randomUUID();
      active.value=await createOrderSupport(props.orderId,{requestId,kind:kind.value,taskKey:needsTask.value?taskKey.value:undefined,message:message.value},signal);
    }else if(item)active.value=await replyOrderSupport(props.orderId,item,message.value,signal);
    editing.value=false;message.value='';void load();
  }catch(failure){
    if(!signal.aborted){
      const issue=requestFailure(failure);
      error.value=issue.message;void load();
      if(issue.kind==='CONFLICT'&&item){
        try{active.value=await getOrderSupport(props.orderId,item.id,signal);}
        catch{ /* Keep the original conflict visible. */ }
      }
    }
  }
  finally{busy.value=false;}
}
onMounted(load);
onBeforeUnmount(()=>controller.abort());
</script>
<style scoped>
.order-support { margin-top:18px; }
.order-support-title { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:8px; }
.order-support-title h2 { font-size:15px; margin:0; }
.order-support ul,.support-timeline { margin:8px 0; }
.support-timeline li { margin-bottom:8px; }
.support-timeline div { white-space:pre-wrap; overflow-wrap:anywhere; }
.support-error { color:var(--el-color-danger); }
</style>
