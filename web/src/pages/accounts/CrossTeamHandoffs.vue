<template>
  <el-dialog :model-value="true" title="跨团队交接广告账户" width="min(710px, 94vw)" :close-on-click-modal="false"
    :close-on-press-escape="!busy" :show-close="!busy" @close="emit('close')">
    <template v-if="owner">
      <div class="cross-team-code">
        <span>本团队接收识别码：<code>{{ tenantId }}</code></span>
        <el-button link type="primary" @click="copyTeam">复制</el-button>
      </div>
      <el-form label-position="top" @submit.prevent="request">
        <div class="cross-form">
          <el-form-item label="转出的广告账户">
            <el-select v-model="binding" filterable :disabled="busy" placeholder="选择广告账户">
              <el-option v-for="item in candidates" :key="item.id" :value="item.id" :label="item.account_name || item.advertiser_id" />
            </el-select>
          </el-form-item>
          <el-form-item label="接收团队识别码">
            <el-input v-model.trim="target" maxlength="36" :disabled="busy" placeholder="粘贴接收团队提供的识别码" />
          </el-form-item>
          <el-button type="primary" native-type="submit" :disabled="!canRequest || busy">发起交接</el-button>
        </div>
      </el-form>
    </template>
    <p v-if="error" class="account-error" role="alert">{{ error }}</p>
    <div class="cross-actions"><h3>交接记录</h3><el-button :loading="loading" :disabled="busy" @click="load">刷新</el-button></div>
    <div v-if="!loading && !rows.length && !error" class="cross-empty">暂无交接记录</div>
    <div v-for="row in rows" :key="row.id" class="cross-item">
      <div>
        <strong>{{ row.accountName || row.advertiserId }}</strong>
        <p>{{ row.sourceName }} → {{ row.targetName }} · {{ label(row) }}</p>
        <p v-if="row.status === 'PROTECTED' && row.reusableAt">最早可授权：{{ time(row.reusableAt) }}</p>
      </div>
      <div class="cross-buttons">
        <el-button v-if="row.canConfirmSource" link type="primary" :disabled="busy" @click="confirmSource(row)">同意转出</el-button>
        <el-button v-if="row.canAccept" link type="primary" :disabled="busy" @click="selectRecipient(row)">
          {{ row.status === 'PROTECTED' ? '调整接手人' : '确认接收' }}
        </el-button>
        <el-button v-if="row.canAuthorize" link type="primary" :disabled="busy" @click="authorize(row)">本人重新授权</el-button>
        <el-button v-if="row.canCancel" link :disabled="busy" @click="cancel(row)">取消交接</el-button>
      </div>
      <div v-if="chosen?.id === row.id" class="cross-choose">
        <el-select v-model="recipient" filterable :disabled="busy" aria-label="接手人" placeholder="选择本团队接手人">
          <el-option v-for="member in recipients" :key="member.membership_id" :value="member.membership_id"
            :label="member.nickname ? member.nickname + ' · ' + member.phone : member.phone" />
        </el-select>
        <el-button type="primary" :disabled="!recipient || busy" @click="accept">保存</el-button>
        <el-button :disabled="busy" @click="chosen = undefined">关闭</el-button>
      </div>
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { oauthUrl } from '@/features/identity/oauthApi';
import { acceptCrossHandoff,cancelCrossHandoff,confirmCrossHandoff,handoffRecipients,listCrossHandoffs,requestCrossHandoff,
  type AccountBinding,type CrossHandoff,type CrossHandoffStatus,type HandoffRecipient } from '@/features/tenant/workspaceApi';

const props=defineProps<{ tenantId:string; owner:boolean; accounts:AccountBinding[] }>();
const emit=defineEmits<{ close:[]; updated:[] }>();
const rows=ref<CrossHandoff[]>([]), loading=ref(false), busy=ref(false), error=ref('');
const binding=ref(''), target=ref(''), chosen=ref<CrossHandoff>(), recipient=ref(''), recipients=ref<HandoffRecipient[]>([]);
const labels:Record<CrossHandoffStatus,string>={
  SOURCE_REVIEW:'待原责任人同意',WAITING_ACCEPTANCE:'待接收团队确认',PROTECTED:'待接手人授权',COMPLETED:'已完成',CANCELLED:'已取消',EXPIRED:'已过期',
};
const label=(row:CrossHandoff)=>row.status==='PROTECTED'&&row.reusableAt&&Date.parse(row.reusableAt)>Date.now()
  ?'24 小时保护中':labels[row.status];
const candidates=computed(()=>props.accounts.filter(row=>['ACTIVE','MEMBER_SUSPENDED','RELEASING','RELEASED'].includes(row.status)));
const canRequest=computed(()=>!!binding.value&&target.value!==props.tenantId&&/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(target.value));
const time=(value:string)=>new Date(value).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false});
async function copyTeam(){
  try{await navigator.clipboard.writeText(props.tenantId);ElMessage.success('已复制');}
  catch{ElMessage.info('请手动复制团队识别码');}
}
async function load(){
  if(loading.value)return;
  loading.value=true;error.value='';
  try{rows.value=await listCrossHandoffs();}
  catch(failure){error.value=requestFailure(failure).message;}
  finally{loading.value=false;}
}
async function operate(action:()=>Promise<unknown>){
  if(busy.value)return;
  busy.value=true;error.value='';
  try{await action();await load();emit('updated');}
  catch(failure){error.value=requestFailure(failure).message;}
  finally{busy.value=false;}
}
async function request(){
  if(!canRequest.value||busy.value)return;
  const id=binding.value, dest=target.value;
  await operate(async()=>{await requestCrossHandoff(id,dest);binding.value='';target.value='';});
}
async function confirmSource(row:CrossHandoff){
  await operate(()=>confirmCrossHandoff(row.id));
}
async function selectRecipient(row:CrossHandoff){
  if(busy.value)return;
  busy.value=true;error.value='';
  try{recipients.value=await handoffRecipients();recipient.value=row.recipientId??'';chosen.value=row;}
  catch(failure){error.value=requestFailure(failure).message;}
  finally{busy.value=false;}
}
async function accept(){
  const row=chosen.value, next=recipient.value;
  if(!row||!next||busy.value)return;
  if(row.status==='WAITING_ACCEPTANCE'){
    try{await ElMessageBox.confirm('确认后原绑定停止操作，24 小时后由指定接手人重新授权。已有千川投放不暂停。','确认接收广告账户',{type:'warning'});}
    catch{return;}
  }
  await operate(async()=>{await acceptCrossHandoff(row.id,next);chosen.value=undefined;});
}
async function cancel(row:CrossHandoff){
  if(row.status==='PROTECTED'){
    try{await ElMessageBox.confirm('取消后不会恢复旧授权。原团队仍需在保护期后重新授权。','取消跨团队交接',{type:'warning'});}
    catch{return;}
  }
  await operate(()=>cancelCrossHandoff(row.id));
}
async function authorize(row:CrossHandoff){
  if(busy.value)return;
  busy.value=true;error.value='';
  try{
    const {url}=await oauthUrl('QIANCHUAN','/accounts?tab=oauth',row.sourceBindingId);
    const dest=new URL(url);
    if(dest.protocol!=='https:'||dest.hostname!=='qianchuan.jinritemai.com')throw new Error('千川授权链接无效');
    window.location.assign(dest.href);
  }catch(failure){error.value=requestFailure(failure).message;busy.value=false;}
}
onMounted(load);
</script>

<style scoped>
.cross-team-code,.cross-actions,.cross-form,.cross-buttons,.cross-choose { display:flex; align-items:center; flex-wrap:wrap; gap:8px; }
.cross-team-code code { overflow-wrap:anywhere; }
.cross-actions { justify-content:space-between; margin:8px 0; }
.cross-form { align-items:flex-end; }
.cross-form .el-form-item { flex:1 1 200px; margin:8px 0 0; }
.cross-form .el-select,.cross-form .el-input { width:100%; }
.cross-item { display:flex; flex-wrap:wrap; justify-content:space-between; align-items:center; gap:8px; border-top:1px solid var(--el-border-color-lighter); padding:10px 0; }
.cross-item p,.cross-empty { color:var(--el-text-color-secondary); }
.cross-choose { flex-basis:100%; }
.cross-choose .el-select { width:min(240px,100%); }
</style>
