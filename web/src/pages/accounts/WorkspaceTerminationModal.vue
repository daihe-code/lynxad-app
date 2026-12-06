<template>
  <AccountModal title="终止团队服务" :busy="busy" @close="emit('close')">
    <p v-if="loading" role="status">正在核对团队…</p>
    <form v-else-if="preview" :id="formId" class="space-y-3" @submit.prevent="confirm">
      <p>团队「{{ preview.teamName }}」，影响 {{ preview.affectedMembers }} 名成员。</p>
      <p>终止后不能新增投放、生成或充值。未发送的任务会取消；已提交的任务按原回执处理。千川已有投放不会暂停。</p>
      <p>待处理任务 {{ workTotal(preview.inFlight) }} 项，待结算预占 {{ preview.equity.frozen }} 积分。剩余权益按原账核对，不自动清零或退款。</p>
      <p v-if="!recent" class="text-muted-foreground">请先用短信验证码登录，再回来确认终止。</p>
      <label class="block"><span class="mb-1 block">输入团队名称</span>
        <input v-model.trim="teamName" class="minput" :disabled="busy || !recent" maxlength="128" autocomplete="off" />
      </label>
      <label class="flex items-start gap-2"><input v-model="confirmed" type="checkbox" :disabled="busy || !recent" />
        <span>我已核对影响，确认终止该团队服务。</span>
      </label>
    </form>
    <p v-if="error" class="text-destructive" role="alert">{{ error }}</p>
    <template #footer>
      <button type="button" class="btn-modal-ghost" :disabled="busy" @click="emit('close')">取消</button>
      <button v-if="!preview && !loading" type="button" class="btn-modal-primary" :disabled="busy" @click="load">重新核对</button>
      <button v-else type="submit" class="btn-modal-primary" :form="formId" :disabled="!canSubmit">确认终止</button>
    </template>
  </AccountModal>
</template>
<script setup lang="ts">
import { computed,onMounted,onUnmounted,ref,useId } from 'vue';
import { useRouter } from 'vue-router';
import { useUserStore } from '@/stores/user';
import { requestFailure } from '@/api/apiErrors';
import { confirmTeamTermination,rememberTermination,teamTerminationCurrent,teamTerminationPreview,
  workTotal,type TerminationPreview,type TerminationReceipt } from '@/features/tenant/workspaceTerminationApi';
import AccountModal from './AccountModal.vue';

const props=defineProps<{ tenant: string }>(), emit=defineEmits<{ close: [] }>();
const user=useUserStore(), router=useRouter(), formId=useId();
const preview=ref<TerminationPreview>(),teamName=ref(''),confirmed=ref(false),error=ref(''),busy=ref(false),loading=ref(false);
const now=ref(Date.now()),ticker=setInterval(()=>{now.value=Date.now();},1000);
onUnmounted(()=>clearInterval(ticker));
const recent=computed(()=>Date.parse(preview.value?.smsLoginUntil||'')>now.value);
const canSubmit=computed(()=>!!preview.value&&teamName.value===preview.value.teamName&&confirmed.value&&recent.value&&!busy.value);
async function openProgress(result: TerminationReceipt) {
  if(!user.me?.userId)return;
  rememberTermination({id:result.progress.id,tenantId:result.progress.tenantId,receipt:result.receipt,userId:user.me.userId});
  await router.replace('/team-termination-progress');
}
async function load() {
  loading.value=true;error.value='';
  try {preview.value=await teamTerminationPreview(props.tenant);}
  catch(e) {
    const existing=await teamTerminationCurrent(props.tenant).catch(()=>null);
    if(existing)await openProgress(existing);
    else error.value=requestFailure(e).message;
  } finally {loading.value=false;}
}
async function confirm() {
  if(!canSubmit.value||!preview.value)return;
  busy.value=true;error.value='';
  try {await openProgress(await confirmTeamTermination(props.tenant,teamName.value,preview.value.affectedMembers,confirmed.value));}
  catch(e) {
    const existing=await teamTerminationCurrent(props.tenant).catch(()=>null);
    if(existing)await openProgress(existing);
    else {const detail=requestFailure(e).message;confirmed.value=false;await load();error.value=detail;}
  }
  finally {busy.value=false;}
}
onMounted(load);
</script>
