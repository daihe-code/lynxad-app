<template>
  <AccountModal title="注销本人账号" expanded :busy="busy" @close="emit('close')">
    <p v-if="loading" role="status">正在核对账号关联…</p>
    <p v-if="error" role="alert" class="text-destructive">{{ error }}</p>
    <template v-if="receipt?.progress.status === 'PENDING_APPROVAL'">
      <p role="status">{{ closureStatus(receipt.progress) }}</p>
      <p class="text-muted-foreground">团队所有者或有权限的管理员会处理申请。已有投放不会被自动暂停。</p>
    </template>
    <template v-else-if="scope">
      <p v-if="receipt && !challenge" role="status">{{ closureStatus(receipt.progress) }}</p>
      <p>账号手机号：{{ scope.maskedPhone }}。注销后将无法再登录或操作这些服务，已有投放不会被自动暂停。</p>
      <ul v-if="scope.services.length" class="my-3 list-disc space-y-2 pl-5">
        <li v-for="item in scope.services" :key="item.tenantId">
          {{ item.name }} · {{ label(item) }}<span v-if="item.ownBindings"> · 本人绑定 {{ item.ownBindings }} 个广告账户</span>
          <p v-if="item.personalBilling?.periodEnd || item.personalBilling?.availablePoints != null" class="text-muted-foreground">
            <span v-if="item.personalBilling.periodEnd">套餐到期：{{ item.personalBilling.periodEnd.slice(0,10) }}　</span>
            <span v-if="item.personalBilling.availablePoints != null">可用积分：{{ item.personalBilling.availablePoints }}</span>
          </p>
          <p v-if="item.requiresOwnerDisposition" class="text-destructive">请先完成该团队的所有权转让或团队终止。</p>
        </li>
      </ul>
      <p v-if="scope.detachedBindings" class="text-muted-foreground">另有 {{ scope.detachedBindings }} 个历史绑定，注销不会自动释放。</p>
      <template v-if="challenge">
        <form :id="formId" class="mt-4 space-y-3" @submit.prevent="submit">
          <p v-if="usesRecentLogin">已通过本次短信登录验证，无需再发验证码。</p>
          <template v-else>
            <label class="block">
              <span class="mb-1 block">6 位注销验证码</span>
              <input v-model.trim="code" class="minput" type="text" inputmode="numeric" autocomplete="one-time-code"
                maxlength="6" :disabled="busy" />
            </label>
            <button type="button" class="link-act" :disabled="busy || cooldown > 0" @click="send">
              {{ cooldown ? `${cooldown} 秒后重发` : receipt?.codeExpiresAt ? '重新发送验证码' : '获取注销验证码' }}
            </button>
          </template>
          <label class="flex items-start gap-2"><input v-model="confirmed" type="checkbox" :disabled="busy" />
            <span>我已确认以上影响，申请注销本人账号。</span>
          </label>
        </form>
      </template>
    </template>
    <template #footer>
      <button v-if="challenge" type="button" class="btn-modal-ghost" :disabled="busy" @click="cancel">取消申请</button>
      <button v-else type="button" class="btn-modal-ghost" :disabled="busy" @click="emit('close')">关闭</button>
      <button v-if="receipt?.progress.status === 'PENDING_APPROVAL'" class="btn-modal-primary" :disabled="busy" @click="viewProgress">查看进度</button>
      <button v-else-if="challenge" class="btn-modal-primary" :form="formId" type="submit" :disabled="busy || blocked || !confirmed || (!usesRecentLogin && !/^\d{6}$/.test(code))">
        确认提交
      </button>
      <button v-else-if="scope" class="btn-modal-primary" :disabled="busy || loading || blocked" @click="begin">
        {{ recentLoginAvailable ? '继续注销' : '发送注销验证码' }}
      </button>
      <button v-else-if="!loading" class="btn-modal-primary" :disabled="busy" @click="load">重新核对</button>
    </template>
  </AccountModal>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, useId } from 'vue';
import { useRouter } from 'vue-router';
import { useUserStore } from '@/stores/user';
import { requestFailure } from '@/api/apiErrors';
import { closureScope,currentClosure,sendClosureCode,startClosureFromLogin,submitClosure,cancelClosure,rememberClosure,getClosureProgress,
  closureStatus,type ClosureReceipt,type ClosureScope } from '@/features/tenant/accountClosureApi';
import AccountModal from './AccountModal.vue';

const emit = defineEmits<{ close: [] }>();
const props = defineProps<{ aftercareUserId?: string; aftercareToken?: string }>();
const router = useRouter(), user = useUserStore(), formId = useId();
const scope = ref<ClosureScope>(), receipt = ref<ClosureReceipt | null>(null);
const error = ref(''), loading = ref(false), busy = ref(false), code = ref(''), confirmed = ref(false);
const clock = ref(Date.now());
const ticker = setInterval(() => { clock.value = Date.now(); },1000);
onUnmounted(() => clearInterval(ticker));
const blocked = computed(() => scope.value?.services.some(item => item.requiresOwnerDisposition));
const challenge = computed(() => receipt.value?.progress.status === 'STARTED');
const recentLoginAvailable = computed(() => Date.parse(scope.value?.recentSmsLoginUntil ?? '') > clock.value);
const usesRecentLogin = computed(() => Boolean(receipt.value?.recentSmsLoginBound && recentLoginAvailable.value));
const cooldown = computed(() => {
  const expires = receipt.value?.codeExpiresAt;
  return !expires ? 0 : Math.max(0,Math.ceil((Date.parse(expires)-240_000-clock.value)/1000));
});
function label(item: ClosureScope['services'][number]) {
  if(item.kind==='JOINED_TEAM'&&item.tenantStatus&&item.tenantStatus!=='ACTIVE')return '加入的团队 · 服务已停止';
  return item.kind === 'PERSONAL' ? '个人服务' : item.kind === 'TEAM_OWNER' ? '自有团队'
    : item.role === 'ADMIN' ? '加入的团队 · 管理员，需所有者审批' : '加入的团队 · 需管理员审批';
}
function keep(value: ClosureReceipt) {
  receipt.value = value; clock.value = Date.now();
  const owner = user.me?.userId || props.aftercareUserId;
  if (owner) rememberClosure({ id: value.progress.id, receipt: value.receipt, userId: owner });
}
async function load() {
  loading.value = true; error.value = '';
  try {
    const [range,current] = await Promise.all([closureScope(props.aftercareToken),currentClosure(props.aftercareToken)]);
    scope.value = range;
    if (current) keep(current); else receipt.value = null;
  } catch (err) { scope.value = undefined; error.value = requestFailure(err).message; }
  finally { loading.value = false; }
}
async function begin() { await prepare(recentLoginAvailable.value); }
async function send() { await prepare(false); }
async function prepare(fromLogin: boolean) {
  if (!scope.value || blocked.value || busy.value) return;
  busy.value = true; error.value = '';
  try {
    keep(await (fromLogin ? startClosureFromLogin : sendClosureCode)(scope.value.scopeRevision,props.aftercareToken));
    code.value = ''; confirmed.value = false;
  } catch (err) {
    const message = requestFailure(err).message;
    await load();
    error.value = message;
  } finally { busy.value = false; }
}
async function submit() {
  const current = receipt.value;
  if (!current || busy.value || blocked.value || !confirmed.value || (!usesRecentLogin.value && !/^\d{6}$/.test(code.value))) return;
  busy.value = true; error.value = '';
  try {
    let next;
    try { next = await submitClosure(current.progress.id,usesRecentLogin.value ? null : code.value,confirmed.value,props.aftercareToken); }
    catch (err) {
      // A lost response is checked using the original receipt; never resubmit automatically.
      const progress = await getClosureProgress({ id: current.progress.id, receipt: current.receipt }).catch(() => null);
      if (!progress || progress.status === 'STARTED') {
        if (usesRecentLogin.value) scope.value = await closureScope(props.aftercareToken).catch(() => scope.value);
        throw err;
      }
      next = progress;
    }
    keep({ ...current, progress: next });
    code.value = ''; confirmed.value = false;
    if (next.status === 'COMPLETED' || next.status === 'PENDING_APPROVAL') await viewProgress();
    else scope.value = await closureScope(props.aftercareToken);
  } catch (err) { error.value = requestFailure(err).message; }
  finally { busy.value = false; }
}
async function cancel() {
  if (!receipt.value || busy.value) return;
  busy.value = true; error.value = '';
  try { await cancelClosure(receipt.value.progress.id,props.aftercareToken); emit('close'); }
  catch (err) { error.value = requestFailure(err).message; }
  finally { busy.value = false; }
}
async function viewProgress() { await router.push('/account-closure-progress'); }
onMounted(load);
</script>
