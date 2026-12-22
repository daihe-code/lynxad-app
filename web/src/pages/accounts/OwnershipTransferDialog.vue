<template>
  <AccountModal title="转让团队所有权" description="接收人确认前，你仍是所有者；广告账户、投放与账务归属不变。" small :busy="busy" @close="close">
    <form :id="formId" class="av4-stack" @submit.prevent="challenge ? confirm() : send()">
      <label>接收人
        <select v-model="member" class="av4-input" :disabled="busy||!!challenge">
          <option value="" disabled>请选择接收人</option>
          <option v-for="person in recipients" :key="person.id" :value="person.id">{{ person.nickname || person.phone }} · {{ teamRoleLabel(person.role) }}</option>
        </select>
      </label>
      <dl class="av4-kv">
        <div><dt>接收后</dt><dd>接收人成为唯一所有者，你转为管理员</dd></div>
        <div><dt>广告账户绑定</dt><dd>原绑定成员保持不变</dd></div>
        <div><dt>团队资源</dt><dd>套餐、积分及订单仍归当前团队</dd></div>
      </dl>
      <label v-if="challenge">本人验证码
        <input v-model.trim="code" class="av4-input" type="text" inputmode="numeric" maxlength="6" autocomplete="one-time-code" placeholder="输入本人收到的 6 位验证码" :disabled="busy">
      </label>
      <div class="av4-callout"><AccountIcon name="sparkle" />接收人须满足服务持有数量限制，并由本人确认接收。</div>
      <p v-if="error" role="alert" class="av4-error">{{ error }}</p>
    </form>
    <template #footer>
      <button class="av4-button" type="button" :disabled="busy" @click="close">取消</button>
      <button class="av4-button av4-button--primary" type="submit" :form="formId" :disabled="busy||!member||!!challenge&&!/^\d{6}$/.test(code)">{{ challenge?'发送转让请求':'发送验证短信' }}</button>
    </template>
  </AccountModal>
</template>
<script setup lang="ts">
import { ref,useId } from 'vue';
import { ElMessage } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { teamRoleLabel } from '@/features/tenant/accountNavigation';
import { cancelOwnership,confirmOwnership,sendOwnershipCode,type WorkspaceDirectoryMember } from '@/features/tenant/workspaceApi';
import AccountIcon from './AccountIcon.vue';
import AccountModal from './AccountModal.vue';
const props=defineProps<{recipients:WorkspaceDirectoryMember[];initial?:string}>(),emit=defineEmits<{close:[];sent:[]}>();
const formId=useId(),member=ref(props.initial||''),challenge=ref(''),code=ref(''),busy=ref(false),error=ref('');
async function send(){
  if(busy.value||challenge.value||!props.recipients.some(item=>item.id===member.value))return;
  busy.value=true;error.value='';
  try{challenge.value=(await sendOwnershipCode(member.value)).id;}catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
async function confirm(){
  if(busy.value||!challenge.value||!/^\d{6}$/.test(code.value))return;
  busy.value=true;error.value='';
  try{await confirmOwnership(challenge.value,code.value);challenge.value='';ElMessage.success('已发起转让，等待接收人确认');emit('sent');}
  catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
async function close(){
  if(busy.value)return;
  if(challenge.value){busy.value=true;try{await cancelOwnership(challenge.value);challenge.value='';}catch(e){error.value=requestFailure(e).message;return;}finally{busy.value=false;}}
  emit('close');
}
</script>
