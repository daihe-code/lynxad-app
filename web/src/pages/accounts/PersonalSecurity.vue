<template>
  <div class="av4-stack">
    <section class="av4-card">
      <div class="av4-card-head"><h2>个人信息</h2><button class="av4-link" @click="nickname=user.me?.nickname||'';error='';modal='nickname'">编辑昵称</button></div>
      <dl class="av4-kv"><div><dt>姓名（昵称）</dt><dd>{{ user.me?.nickname || '未设置' }}</dd></div><div><dt>绑定手机</dt><dd>{{ phoneLabel }}</dd></div></dl>
    </section>

    <section class="av4-card">
      <div class="av4-card-head"><h2>登录与安全</h2></div>
      <div class="security-row"><span class="av4-icon"><AccountIcon name="phone" /></span>
        <div><strong>绑定手机</strong><p class="av4-muted">{{ phoneLabel }} · 用于登录和本人验证</p></div>
        <span class="av4-muted">此处不支持更换</span>
      </div>
      <div class="security-row"><span class="av4-icon"><AccountIcon name="lock" /></span>
        <div><strong>登录密码</strong><p class="av4-muted">仅本人使用，不与其他人共享。</p></div>
        <button type="button" class="av4-link" @click="modal='password'">{{ user.me?.hasPassword?'修改':'设置' }}</button>
      </div>
      <div class="security-row"><span class="av4-icon"><AccountIcon name="screen" /></span>
        <div><strong>登录设备</strong><p class="av4-muted">{{ device }}<template v-if="issuedAt"> · {{ issuedAt }}</template></p></div>
        <button type="button" class="av4-link" @click="modal='device'">查看</button>
      </div>
    </section>

    <section class="av4-card">
      <div class="av4-card-head"><h2>当前服务</h2></div>
      <dl class="av4-kv">
        <div><dt>服务名称</dt><dd>{{ accountServiceName(team,user.me?.tenantName,user.me?.nickname) }}</dd></div>
        <div><dt>套餐状态</dt><dd>{{ team?'团队协作':'个人工作' }} · {{ user.paidAccess ? user.me?.displayPlanName : user.me?.subscriptionPlanCode?'订阅已到期或暂停':'未开通套餐' }}</dd></div>
        <div><dt>{{ team?'本人角色':'使用方式' }}</dt><dd>{{ team?teamRoleLabel(user.me?.memberRole):'仅本人使用' }}</dd></div>
      </dl>
      <div v-if="team && user.me?.memberRole!=='OWNER'" class="security-service-actions">
        <button class="av4-button" type="button" :disabled="leaving" @click="reviewLeave">退出当前团队</button>
      </div>
    </section>

    <section class="av4-card">
      <div class="av4-card-head"><h2>账号注销</h2></div>
      <div class="av4-inline av4-between">
        <div><strong>注销本人账号</strong><p class="av4-muted">影响本人全局登录身份，请先查看关联服务与处理事项。</p></div>
        <router-link class="av4-button av4-button--danger" to="/accounts?tab=closure">申请注销</router-link>
      </div>
    </section>
  </div>

  <AccountModal v-if="modal==='leave'" expanded title="退出当前团队" description="退出前请核对本人账户，并安排广告业务交接。" :busy="leaving" @close="modal=''">
    <div class="av4-stack">
      <dl class="av4-kv">
        <div><dt>当前团队</dt><dd>{{ user.me?.tenantName }}</dd></div>
        <div><dt>本人身份</dt><dd>{{ teamRoleLabel(user.me?.memberRole) }}</dd></div>
        <div><dt>本人绑定账户</dt><dd>{{ ownBindings }}</dd></div>
      </dl>
      <div class="av4-callout av4-callout--warn">退出后收回当前团队访问权，不转移平台授权。已有千川投放不会自动暂停，在途任务仍归原团队。</div>
      <label class="av4-choice"><input v-model="acknowledged" type="checkbox" :disabled="leaving">我确认退出并已安排账户与广告业务交接。</label>
      <p v-if="leaveError" class="av4-error" role="alert">{{ leaveError }}</p>
    </div>
    <template #footer>
      <button type="button" class="av4-button" :disabled="leaving" @click="modal=''">继续协作</button>
      <button type="button" class="av4-button av4-button--danger" :disabled="!acknowledged || leaving" @click="leave">确认退出</button>
    </template>
  </AccountModal>
  <AccountModal v-if="modal==='nickname'" class="av4-member-modal" title="编辑昵称" :busy="busy" @close="modal='';error=''">
    <form :id="formId" class="av4-stack" @submit.prevent="saveName">
      <label class="security-field">昵称<input v-model.trim="nickname" class="av4-input" required maxlength="32" :disabled="busy"></label>
      <p v-if="error" role="alert" class="av4-error">{{ error }}</p>
    </form>
    <template #footer>
      <button class="av4-button" :disabled="busy" @click="modal='';error=''">取消</button>
      <button :form="formId" class="av4-button av4-button--primary" :disabled="busy || !nickname || nickname===user.me?.nickname">保存</button>
    </template>
  </AccountModal>
  <AccountModal v-if="modal==='device'" class="av4-member-modal" expanded title="本人登录设备" description="只显示此浏览器的当前会话，与广告平台授权分开管理。" @close="modal=''">
    <div class="av4-stack"><dl class="av4-kv"><div><dt>当前设备</dt><dd>{{ device }}</dd></div><div v-if="issuedAt"><dt>会话签发</dt><dd>{{ issuedAt }}</dd></div></dl>
      <div class="av4-callout"><AccountIcon name="sparkle" />每名协作者使用独立登录身份，不共享主账户密码。</div>
    </div>
    <template #footer><button class="av4-button av4-button--primary" type="button" @click="modal=''">知道了</button></template>
  </AccountModal>

  <AccountModal v-if="modal==='password'" class="av4-member-modal" expanded :title="user.me?.hasPassword?'修改本人密码':'设置本人密码'"
    description="仅影响本人登录身份，不移动业务账户或积分。修改后需重新登录。" :busy="busy" @close="closePassword">
    <form :id="formId" class="av4-stack" @submit.prevent="save">
      <div class="security-field">
        <label :for="codeId">当前手机验证码 · {{ phoneLabel }}</label>
        <div class="av4-inline security-code">
          <input :id="codeId" v-model.trim="code" class="av4-input" type="text" inputmode="numeric" maxlength="6" autocomplete="one-time-code" :disabled="busy" placeholder="输入本人收到的验证码">
          <button class="av4-button" type="button" :disabled="busy || cooldown>0 || !user.me?.phone" @click="send">{{ cooldown?cooldown+' 秒后重发':'发送验证码' }}</button>
        </div>
      </div>
      <label class="security-field">新密码 <input v-model="password" class="av4-input" type="password" autocomplete="new-password" maxlength="20" :disabled="busy" placeholder="8–20 位，包含字母和数字"></label>
      <p v-if="error" class="av4-error" role="alert">{{ error }}</p>
    </form>
    <template #footer><button class="av4-button" type="button" :disabled="busy" @click="closePassword">取消</button>
      <button class="av4-button av4-button--primary" :form="formId" type="submit" :disabled="busy || !/^\d{6}$/.test(code) || !password">{{ busy?'处理中…':'保存密码' }}</button>
    </template>
  </AccountModal>
</template>
<script setup lang="ts">
import { computed,onUnmounted,ref,useId } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { resetPassword,sendSms,updateNickname } from '@/features/tenant/authApi';
import { teamRoleLabel } from '@/features/tenant/accountNavigation';
import { leaveTeam,workspaceAccounts } from '@/features/tenant/workspaceApi';
import { resetPasswordError } from '@/pages/login/loginRecovery';
import { accountServiceName,maskedPhone,time } from './accountFormat';
import AccountIcon from './AccountIcon.vue';
import AccountModal from './AccountModal.vue';
const user=useUserStore(),router=useRouter(),formId=useId(),codeId=useId();
const team=computed(()=>!!user.me?.teamWorkspace),phoneLabel=computed(()=>maskedPhone(user.me?.phone));
const nickname=ref('');
async function saveName(){
  if(busy.value||!nickname.value)return;
  busy.value=true;error.value='';
  try{await updateNickname(nickname.value);await user.loadMe();modal.value='';ElMessage.success('昵称已保存');}
  catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
const modal=ref<''|'leave'|'nickname'|'device'|'password'>(''),leaving=ref(false),busy=ref(false),error=ref(''),code=ref(''),password=ref(''),cooldown=ref(0);
let timer:ReturnType<typeof setInterval>|undefined;
const ua=navigator.userAgent;
const platform=/iPhone|iPad/.test(ua)?'iOS':/Android/.test(ua)?'Android':/Windows/.test(ua)?'Windows':/Mac/.test(ua)?'Mac':/Linux/.test(ua)?'Linux':'未知系统';
const browser=/Edg(?:e|A|iOS)?\//.test(ua)?'Edge':/Firefox|FxiOS/.test(ua)?'Firefox':/Chrome|CriOS/.test(ua)?'Chrome':/Safari/.test(ua)?'Safari':'浏览器';
const device=platform+' · '+browser;
const issuedAt=computed(()=>{
  try{
    const part=user.token.split('.')[1];if(!part)return '';
    const payload=JSON.parse(atob(part.replace(/-/g,'+').replace(/_/g,'/'))) as {iat?:number};
    return typeof payload.iat==='number'&&Number.isFinite(payload.iat)?time(new Date(payload.iat*1_000).toISOString()):'';
  }catch{return '';}
});
function closePassword(){if(!busy.value){modal.value='';code.value='';password.value='';error.value='';}}
async function send(){
  if(busy.value||cooldown.value||!user.me?.phone)return;
  busy.value=true;error.value='';
  try{
    const result=await sendSms(user.me.phone,{headers:{'X-Quiet-Request':'true'}});
    const until=Date.now()+(result.cooldownSec??result.ttlSec)*1000;
    const tick=()=>{cooldown.value=Math.max(0,Math.ceil((until-Date.now())/1000));if(!cooldown.value)clearInterval(timer);};
    clearInterval(timer);timer=setInterval(tick,250);tick();
  }catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
async function save(){
  if(busy.value||!user.me?.phone||!/^\d{6}$/.test(code.value))return;
  error.value=resetPasswordError(password.value);if(error.value)return;
  busy.value=true;
  try{await resetPassword(user.me.phone,code.value,password.value);user.clearLocalSession();ElMessage.success('密码已保存，请重新登录');await router.replace('/login?tab=password');}
  catch(e){error.value=requestFailure(e,{method:'POST'}).message;}
  finally{busy.value=false;}
}
const acknowledged=ref(false),ownBindings=ref(''),leaveError=ref('');
async function reviewLeave(){
  if(leaving.value)return;
  acknowledged.value=false;leaveError.value='';ownBindings.value='读取中…';
  modal.value='leave';leaving.value=true;
  try{
    const accounts=await workspaceAccounts();
    ownBindings.value=accounts.filter(a=>a.bound_user_id===user.me?.userId && a.status!=='RELEASED').map(a=>a.account_name||a.advertiser_id).join('、')||'无';
  }catch{ownBindings.value='暂时无法读取，请先在广告账户与授权中核对';}
  finally{leaving.value=false;}
}
async function leave(){
  if(leaving.value||!acknowledged.value||!team.value||user.me?.memberRole==='OWNER')return;
  leaving.value=true;
  try{await leaveTeam();await user.logout();await router.replace('/login');}catch(e){leaveError.value=requestFailure(e).message;}
  finally{leaving.value=false;}
}
onUnmounted(()=>clearInterval(timer));
</script>
<style scoped>
.security-row { display: grid; grid-template-columns: auto minmax(0,1fr) auto; align-items: center; gap: 12px; padding: 16px 0; }
.security-row + .security-row { border-top: 1px solid var(--av4-line); }
.security-row:last-child { padding-bottom: 0; }
.security-row p { margin-top: 4px; }
.security-service-actions { margin-top: 14px; }
.security-field { display: grid; gap: 6px; }
.security-code .av4-input { flex: 1; }
</style>
