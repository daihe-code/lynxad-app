<template>
  <div class="av4-stack">
    <AccountClosureSteps :step="receipt?.progress.status==='PENDING_APPROVAL'?3:step" />
    <p v-if="loading" role="status">正在核对账号关联…</p>
    <p v-if="error" role="alert" class="av4-error">{{ error }}</p>
    <div v-if="!scope&&!loading" class="av4-actions">
      <button class="av4-button" type="button" @click="emit('close')">返回</button>
      <button class="av4-button av4-button--primary" type="button" @click="load">重新核对</button>
    </div>
    <section v-if="receipt?.progress.status==='PENDING_APPROVAL'" class="av4-card">
      <div class="av4-card-head"><h2>注销申请已提交</h2></div>
      <p role="status">{{ closureStatus(receipt.progress) }}</p>
      <p class="av4-muted">团队所有者或有权限的管理员会处理申请。已有广告不会被自动暂停。</p>
      <div class="av4-actions"><button class="av4-button av4-button--primary" type="button" @click="viewProgress">查看处理结果</button></div>
    </section>
    <template v-else-if="scope">
      <template v-if="step===1">
        <section class="av4-card av4-stack">
          <h2>确认你要注销的账号</h2><dl class="av4-kv"><div><dt>本人账号</dt><dd>{{ accountName }}</dd></div></dl>
          <div class="av4-callout"><AccountIcon name="sparkle" />注销覆盖本人的个人服务和团队关系。查看本页或选择处理方式不会立即停服或退出团队。</div>
        </section>
        <section v-for="item in scope.services" :key="item.tenantId" class="av4-card av4-stack">
          <h2>{{ item.kind==='PERSONAL'?'个人服务':item.kind==='TEAM_OWNER'?'你拥有的团队：'+item.name:'你加入的团队' }}</h2>
          <template v-if="item.kind==='PERSONAL'">
            <dl class="av4-kv"><div><dt>当前套餐</dt><dd>{{ plan(item) }}</dd></div><div><dt>可用积分</dt><dd>{{ item.personalBilling?.availablePoints?.toLocaleString('zh-CN') ?? '—' }} 积分</dd></div></dl>
            <p class="av4-muted">注销完成后停止个人服务。剩余套餐、积分及订单按实际账务规则处理。</p>
          </template>
          <template v-else-if="item.kind==='TEAM_OWNER' && item.requiresOwnerDisposition">
            <p class="av4-muted">请选择团队后续安排。<template v-if="item.activeColleagues != null">这将影响其他 {{ item.activeColleagues }} 名成员。</template> 需完成团队处理后，才能提交本人注销。</p>
            <div class="av4-role-grid">
              <label class="av4-choice"><input type="radio" :name="'disposition-'+item.tenantId" :checked="(ownerChoices[item.tenantId]||'transfer')==='transfer'" @change="ownerChoices[item.tenantId]='transfer'"><span><strong>保留团队，转让所有者</strong><small>接收人确认后，团队服务继续</small></span></label>
              <label class="av4-choice"><input type="radio" :name="'disposition-'+item.tenantId" :checked="ownerChoices[item.tenantId]==='stop'" @change="ownerChoices[item.tenantId]='stop'"><span><strong>停止团队服务</strong><small>所有成员停止新增业务，剩余权益核对</small></span></label>
            </div>
            <template v-if="ownerChoices[item.tenantId]==='stop'">
              <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" />团队停止新增业务；平台广告不自动暂停，剩余权益按规则核对。</div>
              <div class="av4-actions"><button class="av4-button av4-button--danger" type="button" :disabled="!!aftercareToken" @click="termination=item.tenantId">查看停止团队服务</button></div>
            </template>
            <template v-else-if="item.tenantId===user.me?.tenantId && !aftercareToken">
              <label class="closure-field">接收人
                <select v-model="recipient" class="av4-input">
                  <option value="" disabled>选择接收人</option>
                  <option v-for="person in eligible" :key="person.id" :value="person.id">{{ person.nickname || person.phone }} · {{ teamRoleLabel(person.role) }}</option>
                </select>
              </label>
              <div class="av4-callout"><AccountIcon name="sparkle" />接收人须满足服务持有数量限制，并由本人确认接收。</div>
              <p v-if="directoryError" class="av4-error">{{ directoryError }}</p>
              <p v-else-if="!eligible.length" class="av4-muted">当前没有符合角色要求的有效成员。</p>
              <div class="av4-actions"><button class="av4-button" type="button" :disabled="!recipient" @click="transferOpen=true">发送转让请求</button></div>
            </template>
            <div v-else class="av4-actions"><button class="av4-button" type="button" :disabled="!!aftercareToken" @click="otherTeam(item.tenantId)">切换到该团队处理转让</button></div>
            <p v-if="switchError" class="av4-error" role="alert">{{ switchError }}</p>
          </template>
          <template v-else>
            <dl class="av4-kv"><div><dt>团队名称</dt><dd>{{ item.name }}</dd></div><div><dt>当前角色</dt><dd>{{ teamRoleLabel(item.role) }}</dd></div></dl>
            <div class="av4-callout"><AccountIcon name="sparkle" />{{ label(item) }}。团队套餐和共享积分不会随个人账号注销转移。</div>
            <div v-if="item.kind==='JOINED_TEAM'" class="av4-role-grid">
              <div class="closure-note"><strong>提交注销时</strong><p>依据团队状态生成申请；需要审批的团队由有权限的成员处理。</p></div>
              <div class="closure-note"><strong>注销完成时</strong><p>撤销本人登录和团队访问权限，已有平台广告不会自动暂停。</p></div>
            </div>
          </template>
        </section>
        <section class="av4-card av4-stack">
          <h2>广告账户与任务</h2>
          <p>本人绑定的广告账户停止拾个向新增操作。已发送任务按原回执继续核对。</p>
          <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" />千川平台上的广告不会因注销而自动暂停，可能继续产生费用，请由有权人员检查。</div>
          <p class="av4-muted">其他成员不会继承你的平台授权。<template v-if="scope.detachedBindings">另有 {{ scope.detachedBindings }} 个历史绑定，不会随注销立即释放。</template></p>
        </section>
        <div class="av4-actions">
          <button class="av4-button" type="button" :disabled="busy" @click="emit('close')">取消</button>
          <button class="av4-button av4-button--primary" type="button" :disabled="busy || loading || blocked" @click="begin">下一步：验证本人</button>
        </div>
      </template>
      <template v-else>
        <section class="av4-card av4-stack">
          <h2>请确认本次注销结果</h2>
          <dl class="av4-kv"><div><dt>注销账号</dt><dd>{{ accountName }}</dd></div>
            <div v-for="item in scope.services" :key="item.tenantId"><dt>{{ item.kind==='PERSONAL'?'个人服务':'团队关系' }}</dt><dd>{{ item.kind==='PERSONAL'?'停止本人个人服务':item.name+' · '+label(item) }}</dd></div>
            <div><dt>本人绑定广告账户</dt><dd>停止新增操作，不自动暂停平台广告</dd></div>
          </dl>
        </section>
        <section class="av4-card av4-stack">
          <h2>验证本人身份</h2>
          <dl class="av4-kv"><div><dt>绑定手机号</dt><dd>{{ scope.maskedPhone }}</dd></div></dl>
          <form :id="formId" class="av4-stack" @submit.prevent="submit">
            <p v-if="usesRecentLogin" role="status">已通过本次短信登录验证，无需重复发送验证码。</p>
            <div v-else class="closure-field">
              <label :for="formId+'-code'">注销专用 6 位验证码</label>
              <div class="av4-inline closure-code"><input :id="formId+'-code'" v-model.trim="code" class="av4-input" type="text"
                inputmode="numeric" autocomplete="one-time-code" maxlength="6" :disabled="busy || !challenge" placeholder="输入本人收到的 6 位验证码">
                <button class="av4-button" type="button" :disabled="busy || cooldown>0" @click="send">{{ cooldown?cooldown+' 秒后重发':challenge?'重新发送验证码':'发送验证码' }}</button></div>
              <small class="av4-muted">验证码仅用于本次注销，不可使用登录或添加成员验证码。</small>
              <button v-if="recentLoginAvailable && !challenge" class="av4-link" type="button" :disabled="busy" @click="begin">使用本次短信登录验证</button>
            </div>
            <router-link class="av4-link" to="/account-access-appeal?purpose=CLOSURE">原手机号无法使用</router-link>
            <label class="av4-inline"><input v-model="confirmed" type="checkbox" :disabled="busy"> 我已确认以上影响，申请注销本人拾个向账号。</label>
          </form>
          <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" />注销完成后无法使用原账号登录；个人信息与业务记录按适用规则处理。</div>
        </section>
        <div class="av4-actions">
          <button v-if="challenge" type="button" class="av4-link" :disabled="busy" @click="cancel">取消申请</button>
          <button type="button" class="av4-button" :disabled="busy" @click="step=1">上一步</button>
          <button type="submit" :form="formId" class="av4-button av4-button--danger" :disabled="busy || blocked || !challenge || !confirmed || (!usesRecentLogin && !/^\d{6}$/.test(code))">确认申请注销</button>
        </div>
      </template>
    </template>
    <OwnershipTransferDialog v-if="transferOpen" :recipients="eligible" :initial="recipient" @close="transferOpen=false" @sent="transferOpen=false;load()" />
    <WorkspaceTerminationModal v-if="termination" :tenant="termination" @close="termination=''" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, useId, watch } from 'vue';
import { useRouter } from 'vue-router';
import { useUserStore } from '@/stores/user';
import { requestFailure } from '@/api/apiErrors';
import { closureScope,currentClosure,sendClosureCode,startClosureFromLogin,submitClosure,cancelClosure,rememberClosure,getClosureProgress,
  closureStatus,type ClosureReceipt,type ClosureScope } from '@/features/tenant/accountClosureApi';
import AccountClosureSteps from './AccountClosureSteps.vue';
import AccountIcon from './AccountIcon.vue';
import OwnershipTransferDialog from './OwnershipTransferDialog.vue';
import WorkspaceTerminationModal from './WorkspaceTerminationModal.vue';
import {useAccountWorkspaces} from '@/features/tenant/useAccountWorkspaces';
import {workspaceDirectory,type WorkspaceDirectoryMember} from '@/features/tenant/workspaceApi';
import {teamRoleLabel} from '@/features/tenant/accountNavigation';
import {shanghaiDay} from '@/features/tenant/accountSpendDates';

const emit = defineEmits<{ close: []; working: [boolean] }>();
const props = defineProps<{ aftercareUserId?: string; aftercareToken?: string }>();
const router = useRouter(), user = useUserStore(), formId = useId();
const scope = ref<ClosureScope>(), receipt = ref<ClosureReceipt | null>(null);
const error = ref(''), loading = ref(false), busy = ref(false), code = ref(''), confirmed = ref(false);
watch(busy,value=>emit('working',value));
const step=ref<1|2>(1),ownerChoices=reactive<Record<string,'transfer'|'stop'>>({}),recipient=ref(''),transferOpen=ref(false),termination=ref('');
const eligible=ref<WorkspaceDirectoryMember[]>([]),directoryError=ref(''),switchError=ref('');
const currentOwned=computed(()=>scope.value?.services.find(s=>s.tenantId===user.me?.tenantId&&s.requiresOwnerDisposition));
const {change,spaces}=useAccountWorkspaces();
const accountName=computed(()=>[user.me?.nickname,scope.value?.maskedPhone].filter(Boolean).join(' · '));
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
    if (receipt.value?.progress.status === 'STARTED') step.value=2;
    if (currentOwned.value && !props.aftercareToken) {
      try{eligible.value=(await workspaceDirectory()).members.filter(r=>r.status==='ACTIVE'&&(r.role==='ADMIN'||r.role==='MEMBER'));}
      catch(e){directoryError.value=requestFailure(e).message;}
    }
  } catch (err) { scope.value = undefined; error.value = requestFailure(err).message; }
  finally { loading.value = false; }
}
async function begin() {
  if (blocked.value || busy.value || !scope.value) return;
  step.value=2;
  if (recentLoginAvailable.value && !challenge.value) await prepare(true);
}
async function otherTeam(tenant: string) {
  switchError.value='';
  if (!spaces.value.some(item=>item.tenantId===tenant)) {
    switchError.value='当前会话无法切换到该团队，请重新登录后在该团队处理。';return;
  }
  try{await change(tenant,'/accounts?tab=closure');}catch(e){switchError.value=requestFailure(e).message;}
}
function plan(s:ClosureScope['services'][number]) {
  const p=s.personalBilling;
  if(!p?.planCode&&!p?.periodEnd)return '暂无有效套餐';
  return [p.planName || p.planCode || '',p.periodEnd ? '有效期至 '+shanghaiDay(new Date(p.periodEnd)) : ''].filter(Boolean).join(' · ');
}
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

<style scoped>
.closure-field { display: grid; gap: 6px; }
.closure-code .av4-input { flex: 1; }
.closure-note { padding: 12px; border-radius: 8px; background: var(--av4-soft); }
.closure-note p { margin-top: 4px; color: var(--av4-muted); font-size: 12px; }
</style>
