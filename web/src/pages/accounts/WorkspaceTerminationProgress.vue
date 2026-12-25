<template>
  <main class="mx-auto w-full max-w-xl px-5 py-12 text-foreground">
    <section class="rounded-2xl border border-border bg-card p-6">
      <h1 class="text-xl font-semibold">历史服务处理进度</h1>
      <p v-if="error" class="my-4 text-destructive" role="alert">{{ error }}</p>
      <template v-if="progress">
        <p class="my-4" role="status">{{ progress.teamName }} · {{ progress.serviceStatus === 'TERMINATED' ? '已终止' : '终止处理中' }}</p>
        <dl class="space-y-3">
          <div><dt>在途任务</dt><dd>{{ taskLabels[progress.taskStatus] }} · {{ workTotal(progress.inFlight) }} 项业务、{{ progress.inFlight.held }} 笔积分待结算</dd></div>
          <div><dt>剩余权益</dt><dd>{{ equityLabels[progress.equityStatus] }} · 剩余 {{ progress.equity.available }} 积分，欠 {{ progress.equity.debt }} 积分</dd>
            <dd v-if="progress.equity.pendingOrders || progress.equity.latePayments">待核对支付 {{ progress.equity.pendingOrders + progress.equity.latePayments }} 笔</dd></div>
        </dl>
        <p class="my-4 text-muted-foreground">千川已有投放状态未改动。售后查询编号：{{ progress.id }}</p>
      </template>
      <p v-else-if="busy" role="status">正在查询…</p>
      <div class="mt-4 flex flex-wrap gap-4">
        <button v-if="key" class="text-primary" type="button" :disabled="busy" @click="load">刷新进度</button>
        <button v-if="canContinue" class="text-primary" type="button" @click="closureOpen=true">继续注销本人账号</button>
        <button v-if="key && progress?.serviceStatus==='TERMINATED'" class="text-primary" type="button" @click="verifyOpen=!verifyOpen">短信验身继续注销</button>
        <router-link v-if="!canContinue" class="text-primary" to="/login">返回登录页</router-link>
      </div>
      <form v-if="verifyOpen" class="mt-5 space-y-3" @submit.prevent="authenticate">
        <label class="block">本人手机号<input v-model.trim="phone" class="minput" type="tel" maxlength="11" autocomplete="tel" /></label>
        <label class="block">登录验证码<input v-model.trim="code" class="minput" maxlength="6" inputmode="numeric" autocomplete="one-time-code" /></label>
        <button type="button" class="link-act" :disabled="verificationBusy || !!resend || !isCnMobile(phone)" @click="send">{{ resend ? `${resend} 秒后重发` : '发送验证码' }}</button>
        <button type="submit" class="btn-modal-primary" :disabled="verificationBusy || !isCnMobile(phone) || !/^\d{6}$/.test(code)">验证并继续</button>
        <p v-if="verificationError" class="text-destructive" role="alert">{{ verificationError }}</p>
      </form>
    </section>
    <AccountClosureModal v-if="closureOpen" :aftercare-user-id="key?.userId" :aftercare-token="aftercareToken" @close="closureOpen=false" />
  </main>
</template>
<script setup lang="ts">
import { computed,onMounted,onUnmounted,ref } from 'vue';
import { useUserStore } from '@/stores/user';
import { requestFailure } from '@/api/apiErrors';
import { savedTermination,teamTerminationProgress,verifyTerminationOwner,workTotal,type TerminationProgress } from '@/features/tenant/workspaceTerminationApi';
import { sendSms } from '@/features/tenant/authApi';
import { isCnMobile } from '@/utils/phone';
import AccountClosureModal from './AccountClosureModal.vue';
const key=savedTermination(),user=useUserStore();
const progress=ref<TerminationProgress>(),busy=ref(false),error=ref(''),closureOpen=ref(false);
const canContinue=computed(()=>user.isLoggedIn&&(!user.me||user.me.userId===key?.userId)&&progress.value?.serviceStatus==='TERMINATED');
const verifyOpen=ref(false),verificationBusy=ref(false),verificationError=ref(''),phone=ref(''),code=ref(''),resend=ref(0),aftercareToken=ref<string>();
const ticking=setInterval(()=>{if(resend.value>0)resend.value--;},1000);
onUnmounted(()=>clearInterval(ticking));
const taskLabels={DRAINING:'等待原任务回执',RECONCILED:'已处理',REVIEW_REQUIRED:'有待核实的回执'};
const equityLabels={AWAITING_TASKS:'等待阶段结算',REVIEW_REQUIRED:'已登记，待核算',NONE:'无待处理权益',REVIEWED:'售后已记录核算结果'};
async function load(){
  if(!key||user.me&&user.me.userId!==key.userId){error.value='本标签页没有当前账号的有效进度凭证。';return;}
  busy.value=true;error.value='';
  try {progress.value=await teamTerminationProgress(key);}
  catch(e){error.value=requestFailure(e).message;}
  finally {busy.value=false;}
}
async function send() {
  if(verificationBusy.value||resend.value||!isCnMobile(phone.value))return;
  verificationBusy.value=true;verificationError.value='';
  try {resend.value=(await sendSms(phone.value)).cooldownSec ?? 60;}
  catch(e){verificationError.value=requestFailure(e).message;}
  finally {verificationBusy.value=false;}
}
async function authenticate() {
  if(!key||verificationBusy.value)return;
  verificationBusy.value=true;verificationError.value='';
  try {
    aftercareToken.value=(await verifyTerminationOwner(key,phone.value,code.value)).token;
    code.value='';verifyOpen.value=false;closureOpen.value=true;
  } catch(e){verificationError.value=requestFailure(e).message;}
  finally {verificationBusy.value=false;}
}
onMounted(load);
</script>
<style src="./account.css"></style>
