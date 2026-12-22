<template>
  <AccountModal v-if="added" title="成员已添加" description="验证通过，协作者现在可以使用本人手机号登录。" @close="emit('saved')">
    <div class="av4-stack">
      <dl class="av4-kv">
        <div><dt>当前团队</dt><dd>{{ workspaceName }}</dd></div>
        <div><dt>手机号</dt><dd>{{ maskedPhone(phone) }}</dd></div>
        <div><dt>成员角色</dt><dd>{{ teamRoleLabel(role) }}</dd></div>
      </dl>
      <div class="av4-callout">请成员切换到本团队，自行绑定本人有权操作的广告账户，付费任务使用团队共享积分。</div>
    </div>
    <template #footer><button class="av4-button av4-button--primary" type="button" @click="emit('saved')">完成</button></template>
  </AccountModal>
  <TeamCapacityDialog v-else-if="!member && (full || remainingSeats===0)" :during-join="full" :owner="owner" :workspace-name="workspaceName" :directory="directory" @close="emit('close')" />
  <AccountModal v-else class="av4-member-modal" :title="member?'修改成员角色':'添加成员'" :description="description" expanded :busy="busy" @close="emit('close')">
    <form :id="formId" class="av4-stack" novalidate @submit.prevent="submit">
      <fieldset class="av4-role-grid member-role">
        <legend v-if="!member">成员角色</legend>
        <label v-for="option in roles" :key="option" class="av4-choice">
          <input v-model="role" type="radio" :value="option" name="member-role" :disabled="busy || !!challenge">
          <span><strong>{{ teamRoleLabel(option) }}</strong><small>{{ option==='MEMBER'?'自行绑定并操作本人广告账户':'增加团队只读查看和协作成员管理' }}</small></span>
        </label>
      </fieldset>
      <div v-if="member && !role" class="av4-stack">
        <p class="av4-muted">保留以下原有权限，或选择一个固定团队角色。</p>
        <div class="av4-inline"><label v-for="item in legacyOptions" :key="item"><input v-model="legacy" type="checkbox" :value="item" :disabled="busy"> {{ teamRoleLabel(item) }}</label></div>
      </div>
      <template v-if="!member">
        <label class="member-field"><span>协作者手机号 <span aria-hidden="true">*</span></span>
          <input v-model.trim="phone" class="av4-input" type="tel" inputmode="numeric" maxlength="11" autocomplete="off" placeholder="输入协作者本人手机号"
            :readonly="!!challenge" :disabled="busy" required @input="phoneError=''">
          <small class="av4-muted">当前团队：{{ workspaceName }}<template v-if="remainingSeats != null"> · 剩余 {{ remainingSeats }} 个成员名额。</template></small>
          <small v-if="phoneError" class="av4-error" role="alert">{{ phoneError }}</small>
        </label>
        <div class="member-field">
          <label :for="codeId">6 位验证码 <span aria-hidden="true">*</span></label>
          <div class="av4-inline member-code">
            <input :id="codeId" v-model.trim="code" class="av4-input" type="text" inputmode="numeric" maxlength="6" autocomplete="one-time-code"
              placeholder="输入 6 位加入码" :disabled="busy || !challenge" @input="error=''">
            <button class="av4-button" type="button" :disabled="busy || cooldown>0 || remainingSeats===0" @click="send">{{ cooldown ? cooldown+' 秒后重发' : '发送验证码' }}</button>
          </div>
          <small v-if="challenge" class="av4-muted" role="status">已发送至 {{ phone.slice(0,3) }}****{{ phone.slice(-4) }}，5 分钟内有效，仅用于加入当前团队。</small>
          <small v-else class="av4-muted">验证码发送至协作者本人手机，仅用于本次加入团队。</small>
          <button v-if="challenge" class="av4-link" type="button" :disabled="busy" @click="changeDetails">更改手机号或角色</button>
        </div>
        <div class="av4-callout">
          <AccountIcon name="sparkle" /><span><strong>添加后的使用方式</strong><br>协作者自行绑定广告账户，共用团队名额与积分。所有者和管理员可查看团队业务，不能代成员执行投放。</span>
        </div>
        <p class="av4-muted">请在协作者知情后填写加入团队专用验证码。</p>
      </template>
      <div v-if="notice" class="av4-callout" :class="{'av4-callout--warn': member && changed || role==='ADMIN'}"><AccountIcon name="sparkle" /><span>{{ notice }}</span></div>
      <p v-if="error" role="alert" class="av4-error">{{ error }}</p>
    </form>
    <template #footer>
      <button class="av4-button" type="button" :disabled="busy" @click="emit('close')">取消</button>
      <button class="av4-button av4-button--primary" type="submit" :form="formId" :disabled="busy || !canSubmit">{{ member?'保存角色':'验证并添加' }}</button>
    </template>
  </AccountModal>
</template>
<script setup lang="ts">
import { computed,onBeforeUnmount,ref,useId } from 'vue';
import { ElMessage } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { isCnMobile } from '@/utils/phone';
import { teamRoleLabel } from '@/features/tenant/accountNavigation';
import { cancelTeamJoinCode,changeChild,childRoleDescriptions,joinTeam,sendTeamJoinCode,type ChildRole,type FixedTeamRole,type WorkspaceDirectory,type WorkspaceDirectoryMember } from '@/features/tenant/workspaceApi';
import { maskedPhone } from './accountFormat';
import TeamCapacityDialog from './TeamCapacityDialog.vue';
import AccountIcon from './AccountIcon.vue';
import AccountModal from './AccountModal.vue';
const props=defineProps<{owner:boolean;workspaceName:string;member?:WorkspaceDirectoryMember;remainingSeats?:number;directory?:WorkspaceDirectory}>();
const emit=defineEmits<{close:[];saved:[];capacity:[]}>();
const full=ref(false),added=ref(false);
const formId=useId(),codeId=useId(),busy=ref(false),phone=ref(''),phoneError=ref(''),code=ref(''),error=ref(''),challenge=ref(''),cooldown=ref(0);
const roles=computed<FixedTeamRole[]>(()=>props.owner?['MEMBER','ADMIN']:['MEMBER']);
const legacyOptions=Object.keys(childRoleDescriptions) as ChildRole[];
const isFixed=(r?:string):r is FixedTeamRole=>r==='ADMIN'||r==='MEMBER';
const role=ref<FixedTeamRole|''>(props.member?(isFixed(props.member.role)?props.member.role:''):'MEMBER');
const initialRoles=props.member?.roles ?? (props.member?[props.member.role]:[]);
const legacy=ref(legacyOptions.filter(r=>initialRoles.includes(r)));
const name=computed(()=>props.member?.nickname||props.member?.phone||'该成员');
const description=computed(()=>props.member ? name.value+' · 角色变化不改变广告账户绑定人' : '先确定成员角色，再验证协作者本人手机号；验证通过后加入当前团队。');
const changed=computed(()=>role.value ? role.value!==props.member?.role : !!props.member && !isFixed(props.member.role) && legacy.value.length>0 &&
  (legacy.value.length!==initialRoles.length || legacy.value.some(r=>!initialRoles.includes(r))));
const canSubmit=computed(()=>props.member? props.owner&&changed.value : props.remainingSeats!==0 && !!role.value && !!challenge.value && /^\d{6}$/.test(code.value));
const notice=computed(()=>{
  if(!props.member) return role.value==='ADMIN' ? '管理员可以查看团队账户及用量、管理协作成员；仍仅操作本人绑定的广告账户。' : '';
  if(!changed.value) return '请选择不同角色后保存。';
  return role.value==='ADMIN' ? '升为管理员后，增加团队账户及用量的只读查看权和协作成员管理权；仍仅操作本人绑定的广告账户。' :
    role.value==='MEMBER' ? '降为协作成员后，仅保留本人绑定广告账户的查看与操作权限，收回团队查看及成员管理权限。' : '角色调整不改变原账户绑定或积分归属。';
});
let timer:ReturnType<typeof setInterval>|undefined;
function clearChallenge(){clearInterval(timer);challenge.value='';code.value='';cooldown.value=0;}
async function send(){
  if(busy.value||cooldown.value||!role.value||props.remainingSeats===0)return;
  if(!isCnMobile(phone.value)){phoneError.value='请输入正确的手机号';return;}
  busy.value=true;error.value='';phoneError.value='';
  try{
    const response=await sendTeamJoinCode(phone.value,role.value);
    clearChallenge();challenge.value=response.id;
    const until=Date.now()+response.cooldownSec*1000;
    cooldown.value=response.cooldownSec;
    timer=setInterval(()=>{cooldown.value=Math.max(0,Math.ceil((until-Date.now())/1000));if(!cooldown.value)clearInterval(timer);},250);
  }catch(e){const failure=requestFailure(e,{method:'POST'});if(failure.code===1910){full.value=true;emit('capacity');return;}if(failure.code===1911||failure.code===1001)phoneError.value=failure.message;else error.value=failure.message;}
  finally{busy.value=false;}
}
async function changeDetails(){
  if(!challenge.value||busy.value)return;
  busy.value=true;error.value='';
  try{await cancelTeamJoinCode(challenge.value);clearChallenge();}catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
async function submit(){
  if(added.value||full.value||busy.value||!canSubmit.value)return;
  busy.value=true;error.value='';
  try{
    if(props.member)await changeChild(props.member.id,role.value?{role:role.value}:{roles:legacy.value});
    else if(role.value){await joinTeam(challenge.value,phone.value,role.value,code.value);clearChallenge();added.value=true;return;}
    ElMessage.success('角色已保存');emit('saved');
  }catch(e){
    const failure=requestFailure(e,{method:props.member?'PUT':'POST'});
    if(failure.code===1910){full.value=true;emit('capacity');return;}
    error.value=failure.message;
  }
  finally{busy.value=false;}
}
onBeforeUnmount(()=>{if(challenge.value)void cancelTeamJoinCode(challenge.value).catch(()=>{});clearChallenge();});
</script>
<style scoped>
.member-role { margin: 0; padding: 0; border: 0; }
.member-role legend { margin-bottom: 8px; }
.member-field { display: grid; gap: 6px; }
.member-field [aria-hidden] { color: var(--av4-danger); }
.member-code .av4-input { flex: 1; }
@media(max-width:480px){.member-code .av4-input { font-size:14px; }}
</style>
