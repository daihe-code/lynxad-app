<template>
  <div class="av4-stack">
    <AccountClosureSteps :step="step" />
    <p v-if="loading" role="status">正在核对账号关联…</p>
    <p v-if="error" role="alert" class="av4-error">{{ error }}</p>
    <div v-if="!scope&&!loading" class="av4-actions">
      <button class="av4-button" type="button" @click="emit('close')">返回</button>
      <button class="av4-button av4-button--primary" type="button" @click="load">重新核对</button>
    </div>
    <p v-if="receipt?.progress.status==='PENDING_APPROVAL'" role="status">{{ closureStatus(receipt.progress) }}</p>
    <template v-if="scope">
      <template v-if="step===1">
        <section class="av4-card av4-stack">
          <h2>确认你要注销的账号</h2><dl class="av4-kv"><div><dt>本人账号</dt><dd>{{ accountName }}</dd></div></dl>
        </section>
        <section v-for="item in scope.services" :key="item.tenantId" class="av4-card av4-stack">
          <h2>{{ item.kind==='PERSONAL'?'个人服务':'历史关联服务' }}</h2>
          <template v-if="item.kind==='PERSONAL'">
            <dl class="av4-kv"><div><dt>当前套餐</dt><dd>{{ plan(item) }}</dd></div><div><dt>可用积分</dt><dd>{{ item.personalBilling?.availablePoints?.toLocaleString('zh-CN') ?? '—' }} 积分</dd></div></dl>
            <p class="av4-muted">注销完成后停止个人服务。剩余套餐、积分及订单按实际账务规则处理。</p>
          </template>
          <template v-else>
            <p v-if="item.requiresOwnerDisposition" class="av4-error">仍有名下的历史服务，请联系支持人员处理后再注销。</p>
            <p v-else>注销将撤销本人在该服务的访问权限，不转移余额。仍有效的关联服务将收到注销通知。</p>
          </template>
        </section>
        <section class="av4-card av4-stack">
          <h2>广告账户与任务</h2>
          <p>本人绑定的广告账户停止拾个向新增操作。已发送任务按原回执继续核对。</p>
          <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" />千川平台上的广告不会因注销而自动暂停，可能继续产生费用，请由有权人员检查。</div>
          <p v-if="scope.detachedBindings" class="av4-muted">另有 {{ scope.detachedBindings }} 个历史绑定，不会随注销立即释放。</p>
        </section>
        <div class="av4-actions">
          <button class="av4-button" type="button" :disabled="busy" @click="receipt?.progress.status==='STARTED' ? cancel() : emit('close')">取消</button>
          <button class="av4-button av4-button--primary" type="button" :disabled="busy || loading || blocked" @click="begin">下一步：验证本人</button>
        </div>
      </template>
      <template v-else>
        <section class="av4-card av4-stack">
          <h2>请确认本次注销结果</h2>
          <dl class="av4-kv"><div><dt>注销账号</dt><dd>{{ accountName }}</dd></div>
            <div v-for="item in scope.services" :key="item.tenantId"><dt>{{ item.kind==='PERSONAL'?'个人服务':'历史关联服务' }}</dt><dd>{{ item.kind==='PERSONAL'?'停止本人个人服务':'撤销本人访问权限' }}</dd></div>
            <div><dt>本人绑定广告账户</dt><dd>停止新增操作，不自动暂停平台广告</dd></div>
          </dl>
        </section>
        <section class="av4-card av4-stack">
          <h2>验证本人身份</h2>
          <dl class="av4-kv"><div><dt>绑定手机号</dt><dd>{{ scope.maskedPhone }}</dd></div></dl>
          <form :id="formId" class="av4-stack" @submit.prevent="submit">
            <div class="closure-field">
              <label :for="formId+'-code'">注销专用 6 位验证码</label>
              <div class="av4-inline closure-code"><input :id="formId+'-code'" v-model.trim="code" class="av4-input" type="text"
                inputmode="numeric" autocomplete="one-time-code" maxlength="6" :disabled="busy || !challenge" placeholder="输入本人收到的 6 位验证码">
                <button class="av4-button" type="button" :disabled="busy || cooldown>0" @click="send">{{ cooldown?cooldown+' 秒后重发':challenge?'重新发送验证码':'发送验证码' }}</button></div>
              <small class="av4-muted">验证码仅用于本次注销。</small>
            </div>
            <router-link class="av4-link" to="/account-access-appeal?purpose=CLOSURE">原手机号无法使用</router-link>
            <label class="av4-inline"><input v-model="confirmed" type="checkbox" :disabled="busy"> 我已确认以上影响，申请注销本人拾个向账号。</label>
          </form>
          <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" />注销完成后无法使用原账号登录；个人信息与业务记录按适用规则处理。</div>
        </section>
        <div class="av4-actions">
          <button v-if="receipt" type="button" class="av4-link" :disabled="busy" @click="cancel">取消申请</button>
          <button type="button" class="av4-button" :disabled="busy" @click="step=1">上一步</button>
          <button type="submit" :form="formId" class="av4-button av4-button--danger" :disabled="busy || blocked || !challenge || !confirmed || (!/^\d{6}$/.test(code))">确认申请注销</button>
        </div>
      </template>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, useId, watch } from 'vue';
import { useRouter } from 'vue-router';
import { useUserStore } from '@/stores/user';
import { requestFailure } from '@/api/apiErrors';
import { closureScope,currentClosure,sendClosureCode,startClosure,submitClosure,cancelClosure,rememberClosure,getClosureProgress,
  closureRequiresRestart,closureStatus,forgetClosure,savedClosure,type ClosureReceipt,type ClosureScope } from '@/features/tenant/accountClosureApi';
import AccountClosureSteps from './AccountClosureSteps.vue';
import AccountIcon from './AccountIcon.vue';
import {shanghaiDay} from '@/features/tenant/accountSpendDates';

const emit = defineEmits<{ close: []; working: [boolean] }>();
const props = defineProps<{ aftercareUserId?: string; aftercareToken?: string }>();
const router = useRouter(), user = useUserStore(), formId = useId();
const scope = ref<ClosureScope>(), receipt = ref<ClosureReceipt | null>(null);
const error = ref(''), loading = ref(false), busy = ref(false), code = ref(''), confirmed = ref(false);
watch(busy,value=>emit('working',value));
const step=ref<1|2>(1);
const accountName=computed(()=>[user.me?.nickname,scope.value?.maskedPhone].filter(Boolean).join(' · '));
const clock = ref(Date.now());
const ticker = setInterval(() => { clock.value = Date.now(); },1000);
onUnmounted(() => clearInterval(ticker));
const blocked = computed(() => scope.value?.services.some(item => item.requiresOwnerDisposition));
const challenge = computed(() => receipt.value?.progress.status === 'STARTED' && !!receipt.value.codeExpiresAt);
const cooldown = computed(() => {
  const expires = receipt.value?.codeExpiresAt;
  return !expires ? 0 : Math.max(0,Math.ceil((Date.parse(expires)-240_000-clock.value)/1000));
});
const owner = props.aftercareUserId || user.me?.userId;
function saveProgressKey(value: ClosureReceipt) {
  if (owner) rememberClosure({ id: value.progress.id, receipt: value.receipt, userId: owner });
}
function keep(value: ClosureReceipt) {
  const { id, status } = value.progress;
  clock.value = Date.now();
  if (closureRequiresRestart(status)) {
    receipt.value = null;
    forgetClosure(id);
    return;
  }
  receipt.value = value;
  // Drafts resume via authenticated /current, not via a public progress key.
  if (status === 'STARTED') forgetClosure(id);
  else saveProgressKey(value);
}
async function load() {
  loading.value = true; error.value = '';
  const previous = savedClosure();
  try {
    const [range,current] = await Promise.all([closureScope(props.aftercareToken),currentClosure(props.aftercareToken)]);
    scope.value = range;
    if (current) keep(current);
    else {
      receipt.value = null;
      // /current returns no receipt for an expired application.
      if (previous && previous.userId === owner) forgetClosure(previous.id);
    }
    step.value=receipt.value?.progress.status==='STARTED' && !blocked.value ? 2 : 1;
  } catch (err) { scope.value = undefined; error.value = requestFailure(err).message; }
  finally { loading.value = false; }
}
async function begin() {
  if (blocked.value || busy.value || !scope.value) return;
  await prepare(true);
}
function plan(s:ClosureScope['services'][number]) {
  const p=s.personalBilling;
  if(!p?.planCode&&!p?.periodEnd)return '暂无有效套餐';
  return [p.planName || p.planCode || '',p.periodEnd ? '有效期至 '+shanghaiDay(new Date(p.periodEnd)) : ''].filter(Boolean).join(' · ');
}
async function send() { await prepare(false); }
async function prepare(startOnly: boolean) {
  if (!scope.value || blocked.value || busy.value) return;
  busy.value = true; error.value = '';
  try {
    keep(await (startOnly ? startClosure : sendClosureCode)(scope.value.scopeRevision,props.aftercareToken));
    if (startOnly) step.value = 2;
    code.value = ''; confirmed.value = false;
  } catch (err) {
    const message = requestFailure(err).message;
    await load();
    error.value = message;
  } finally { busy.value = false; }
}
async function submit() {
  const current = receipt.value;
  if (!current || busy.value || blocked.value || !confirmed.value || (!/^\d{6}$/.test(code.value))) return;
  busy.value = true; error.value = '';
  try {
    let next;
    // The server may revoke the login before the submit response arrives.
    saveProgressKey(current);
    try { next = await submitClosure(current.progress.id,code.value,confirmed.value,props.aftercareToken); }
    catch (err) {
      // A lost response is checked using the original receipt; never resubmit automatically.
      const progress = await getClosureProgress({ id: current.progress.id, receipt: current.receipt }).catch(() => null);
      if (!progress) throw err;
      if (progress.status === 'STARTED') {
        forgetClosure(current.progress.id);
        throw err;
      }
      next = progress;
    }
    keep({ ...current, progress: next });
    code.value = ''; confirmed.value = false;
    if (next.status === 'COMPLETED' || next.status === 'PENDING_APPROVAL') await viewProgress();
    else {
      step.value = 1;
      error.value = closureStatus(next);
      scope.value = await closureScope(props.aftercareToken);
    }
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

<style scoped>
.closure-field { display: grid; gap: 6px; }
.closure-code .av4-input { flex: 1; }
.closure-note { padding: 12px; border-radius: 8px; background: var(--av4-soft); }
.closure-note p { margin-top: 4px; color: var(--av4-muted); font-size: 12px; }
</style>
