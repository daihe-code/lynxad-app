<template>
  <section v-loading="loading" class="workspace-team" aria-label="子账户列表">
    <div class="heading">
      <span v-if="team" class="quota">已用名额 {{ team.used }} / {{ team.limit }}</span>
      <el-button class="team-primary" type="primary" :disabled="actionsDisabled || !team || team.used >= team.limit" @click="open()">添加成员</el-button>
    </div>
    <div v-if="loadError" class="load-error" role="status">
      {{ loadError }} <el-button text type="primary" :disabled="loading" @click="load">重试</el-button>
    </div>
    <el-table v-if="team" :data="team.members" row-key="id" empty-text="暂无子账户">
      <el-table-column prop="phone" label="手机号" min-width="125" />
      <el-table-column label="权限" min-width="130">
        <template #default="{ row }">{{ (row.roles || [row.role]).map((role: string) => workspaceRoles[role] || role).join('、') }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">{{ row.status === 'ACTIVE' ? '已启用' : '已停用' }}</template>
      </el-table-column>
      <el-table-column v-if="isOwner" label="累计净消耗" min-width="140" align="right">
        <template #default="{ row }">{{ formatLedgerPoints(row.netConsumed ?? null) }}</template>
      </el-table-column>
      <el-table-column label="操作" min-width="220">
        <template #default="{ row }">
          <el-button v-if="isOwner" text type="primary" :disabled="actionsDisabled" @click="open(row)">设置权限</el-button>
          <el-button v-if="isOwner && row.status === 'ACTIVE' && ['ADMIN', 'MEMBER'].includes(row.role)" text :disabled="actionsDisabled || transferring" @click="transfer(row)">转让所有权</el-button>
          <el-button text :disabled="actionsDisabled" @click="toggle(row)">{{ row.status === 'ACTIVE' ? '停用' : '启用' }}</el-button>
          <el-button v-if="row.status === 'DISABLED'" text type="danger" :disabled="actionsDisabled" @click="remove(row)">移除</el-button>
          <el-button v-if="row.userId" text type="primary" @click="ledgerAccount = row">积分明细</el-button>
        </template>
      </el-table-column>
    </el-table>
    <p v-if="actionError" class="action-error" role="alert">{{ actionError }}</p>
    <section v-if="closureQueue.length || closureQueueError" class="mt-5" aria-label="账号注销审批">
      <h2 class="text-base font-semibold">账号注销审批</h2>
      <p v-if="closureQueueError" role="alert">{{ closureQueueError }} <el-button text type="primary" @click="loadClosures">重试</el-button></p>
      <div v-for="item in closureQueue" :key="item.requestId" class="mt-2 flex flex-wrap items-center gap-2">
        <span>成员 {{ item.maskedPhone }} 申请注销本人账号</span>
        <el-button text type="primary" :disabled="!!closingId" @click="reviewClosure(item,true)">同意</el-button>
        <el-button text type="danger" :disabled="!!closingId" @click="reviewClosure(item,false)">拒绝</el-button>
      </div>
    </section>
    <el-dialog v-if="ledgerAccount?.userId" :model-value="true" :title="`积分明细 · ${ledgerAccount.phone}`"
      width="min(1050px, 96vw)" append-to-body @close="ledgerAccount = undefined">
      <PointLedgerTable :key="ledgerAccount.userId" :fetch-page="workspacePointHistory"
        :subject-account="ledgerAccount.userId" show-date-filter />
    </el-dialog>
    <el-dialog v-model="dialog" :title="editing ? '设置权限' : '添加成员'" width="min(550px, calc(100vw - 24px))"
      class="workspace-team-dialog" align-center append-to-body
      :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @closed="clearForm">
      <el-form id="workspace-team-form" label-position="top" @submit.prevent="submit">
        <el-form-item label="团队角色" :error="formError">
          <el-select v-model="fixedRole" :disabled="busy || !!challenge" :clearable="!!editing && !isFixedMember"
            placeholder="保留原权限，或改为固定团队角色">
            <el-option v-if="isOwner" label="团队管理员" value="ADMIN" />
            <el-option label="协作成员" value="MEMBER" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="editing && !fixedRole" label="原权限">
          <el-checkbox-group v-model="selectedRoles" :disabled="busy">
            <el-checkbox v-for="option in legacyRoles" :key="option" :value="option">{{ workspaceRoles[option] }}</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <template v-if="!editing">
          <el-form-item label="手机号" required :error="phoneError">
            <div class="team-input-row">
              <el-input v-model.trim="phone" inputmode="numeric" maxlength="11" autocomplete="off" :readonly="!!challenge" :disabled="busy" @input="phoneError = ''" />
              <el-button v-if="challenge" :disabled="busy" @click="changeDetails">更改手机号或角色</el-button>
            </div>
          </el-form-item>
          <el-form-item label="加入验证码" required :error="codeError">
            <div class="team-input-row">
              <el-input v-model.trim="code" inputmode="numeric" maxlength="6" autocomplete="one-time-code" :disabled="busy || !challenge" @input="codeError = ''" />
              <el-button type="primary" :disabled="busy || !fixedRole || remaining > 0" @click="send">{{ remaining ? `${remaining} 秒后重发` : '获取验证码' }}</el-button>
            </div>
          </el-form-item>
        </template>
      </el-form>
      <template #footer>
        <el-button :disabled="busy" @click="dialog = false">取消</el-button>
        <el-button class="team-primary" type="primary" form="workspace-team-form" native-type="submit" :loading="busy" :disabled="busy || !canSubmit">
          {{ editing ? '保存权限' : '添加成员' }}
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import PointLedgerTable from '@/components/PointLedgerTable.vue';
import { formatLedgerPoints } from '@/features/billing/pointLedger';
import { isCnMobile } from '@/utils/phone';
import { useUserStore } from '@/stores/user';
import { closureApprovals,decideClosure,type ClosureApproval } from '@/features/tenant/accountClosureApi';
import { workspacePointHistory, workspaceTeam, changeChild, removeChild, sendTeamJoinCode, joinTeam, cancelTeamJoinCode, sendOwnershipCode, confirmOwnership, cancelOwnership,
  workspaceRoles, childRoleDescriptions, type ChildRole, type FixedTeamRole, type WorkspaceChild, type WorkspaceTeam } from '@/features/tenant/workspaceApi';

const user = useUserStore();
const closureQueue = ref<ClosureApproval[]>([]), closureQueueError = ref(''), closingId = ref('');
async function loadClosures() {
  if (!['OWNER','ADMIN'].includes(user.me?.memberRole || '')) return;
  closureQueueError.value = '';
  try { closureQueue.value = await closureApprovals(); }
  catch (error) { closureQueue.value = []; closureQueueError.value = requestFailure(error).message; }
}
async function reviewClosure(item: ClosureApproval, approve: boolean) {
  try {
    await ElMessageBox.confirm(approve
      ? '同意该成员的注销申请？所有相关团队审批通过后，将撤销成员权限，已有投放不会暂停。'
      : '拒绝该成员的注销申请？此操作不会撤销成员的现有权限。', '账号注销审批', { type: 'warning' });
  } catch { return; }
  if (closingId.value) return;
  closingId.value = item.requestId;
  try { await decideClosure(item.requestId,approve); await load(); }
  catch (error) { ElMessage.error(requestFailure(error).message); }
  finally { await loadClosures(); closingId.value = ''; }
}
const transferring = ref(false);
async function transfer(row: WorkspaceChild) {
  try {
    await ElMessageBox.confirm('向该成员发起所有权转让？对方本人接受之前，你仍是所有者。广告账户、投放和账务归属不变。', '转让所有权', { type: 'warning', confirmButtonText: '发送验证短信' });
  } catch { return; }
  transferring.value = true;
  let id: string | undefined;
  try {
    id = (await sendOwnershipCode(row.id)).id;
    const { value } = await ElMessageBox.prompt('请输入发到你本人手机的验证码，本次验证码只用于发起转让。', '验证本人', { inputPattern: /^\d{6}$/, inputErrorMessage: '请输入 6 位验证码' });
    await confirmOwnership(id, value);
    ElMessage.success('已发起转让，等待接收人确认');
  } catch (error) {
    if (error === 'cancel' || error === 'close') { if (id) await cancelOwnership(id).catch(() => {}); }
    else ElMessage.error(requestFailure(error).message);
  } finally { transferring.value = false; }
}
const isOwner = computed(() => user.me?.memberRole === 'OWNER');
const team = ref<WorkspaceTeam>();
const ledgerAccount = ref<WorkspaceChild>();
const dialog = ref(false), busy = ref(false), loading = ref(true);
const phone = ref(''), phoneError = ref(''), formError = ref('');
const challenge = ref(''), code = ref(''), codeError = ref('');
const remaining = ref(0);
let timer: ReturnType<typeof setInterval> | undefined;
const loadError = ref(''), actionError = ref('');
const editing = ref<WorkspaceChild>();
const legacyRoles = Object.keys(childRoleDescriptions) as ChildRole[];
const selectedRoles = ref<ChildRole[]>([]);
const fixedRole = ref<FixedTeamRole | ''>('');
const isFixedMember = computed(() => editing.value?.role === 'ADMIN' || editing.value?.role === 'MEMBER');
const actionsDisabled = computed(() => busy.value || loading.value || !!loadError.value);
const canSubmit = computed(() => {
  const row = editing.value;
  if (!row) return !!fixedRole.value && !!challenge.value && /^\d{6}$/.test(code.value);
  if (fixedRole.value) return row.role !== fixedRole.value;
  const saved = row.roles ?? [row.role];
  return !isFixedMember.value && selectedRoles.value.length > 0 &&
    (selectedRoles.value.length !== saved.length || selectedRoles.value.some(role => !saved.includes(role)));
});
async function load() {
  loading.value = true; loadError.value = '';
  try { team.value = await workspaceTeam(); }
  catch (error) { loadError.value = requestFailure(error).message; }
  finally { loading.value = false; }
}
function resetCode() {
  clearInterval(timer);
  challenge.value = ''; code.value = ''; codeError.value = ''; remaining.value = 0;
}
function clearForm() {
  if (challenge.value) void cancelTeamJoinCode(challenge.value).catch(() => undefined);
  resetCode();
  phoneError.value = ''; formError.value = ''; phone.value = '';
}
function open(row?: WorkspaceChild) {
  clearForm();
  editing.value = row;
  fixedRole.value = row ? row.role === 'ADMIN' || row.role === 'MEMBER' ? row.role : '' : 'MEMBER';
  selectedRoles.value = row ? legacyRoles.filter(value => row.roles?.includes(value) ?? value === row.role) : [];
  dialog.value = true;
}
async function send() {
  if (!fixedRole.value || busy.value || remaining.value) return;
  if (!isCnMobile(phone.value)) { phoneError.value = '请输入正确的手机号'; return; }
  busy.value = true; codeError.value = ''; phoneError.value = '';
  try {
    const result = await sendTeamJoinCode(phone.value,fixedRole.value);
    resetCode();
    challenge.value = result.id;
    remaining.value = result.cooldownSec;
    const until = Date.now() + remaining.value * 1000;
    timer = setInterval(() => {
      remaining.value = Math.max(0, Math.ceil((until - Date.now()) / 1000));
      if (!remaining.value) clearInterval(timer);
    }, 250);
  } catch (error) {
    const failure = requestFailure(error, { method: 'POST' });
    if (failure.code === 1911 || failure.code === 1001) phoneError.value = failure.message;
    else codeError.value = failure.message;
  } finally { busy.value = false; }
}
async function changeDetails() {
  if (!challenge.value || busy.value) return;
  busy.value = true;
  try { await cancelTeamJoinCode(challenge.value); resetCode(); }
  catch (error) { codeError.value = requestFailure(error, { method: 'DELETE' }).message; }
  finally { busy.value = false; }
}
async function submit() {
  if (!canSubmit.value || busy.value) return;
  busy.value = true; formError.value = ''; codeError.value = '';
  const row = editing.value;
  try {
    if (row) {
      await changeChild(row.id, fixedRole.value ? { role: fixedRole.value } : { roles: selectedRoles.value });
    } else if (fixedRole.value) {
      await joinTeam(challenge.value,phone.value,fixedRole.value,code.value);
      resetCode();
    }
    dialog.value = false;
    ElMessage.success(row ? '权限已保存' : '已添加成员');
    await load();
  } catch (error) {
    const failure = requestFailure(error, { method: row ? 'PUT' : 'POST' });
    if (row) formError.value = failure.message; else codeError.value = failure.message;
  } finally { busy.value = false; }
}
async function toggle(row: WorkspaceChild) {
  if (actionsDisabled.value) return;
  const active = row.status !== 'ACTIVE';
  if (!active) {
    try { await ElMessageBox.confirm(`停用 ${row.phone} 后，该成员不能操作本团队。已有投放不会暂停；恢复成员后，广告账户仍需本人重新授权。`, '停用子账户', { type: 'warning' }); } catch { return; }
  }
  await runAction(() => changeChild(row.id, { active }));
}
async function remove(row: WorkspaceChild) {
  if (actionsDisabled.value || row.status !== 'DISABLED') return;
  try { await ElMessageBox.confirm(`移除子账户 ${row.phone}？已有素材、账务和投放不会被删除。`, '移除子账户', { type: 'warning' }); } catch { return; }
  await runAction(() => removeChild(row.id));
}
async function runAction(action: () => Promise<unknown>) {
  if (actionsDisabled.value) return;
  busy.value = true; actionError.value = '';
  try { await action(); await load(); }
  catch (error) { actionError.value = requestFailure(error).message; }
  finally { busy.value = false; }
}
onMounted(load);
onMounted(loadClosures);
onBeforeUnmount(clearForm);
</script>

<style scoped>
.workspace-team { min-height: 160px; }
.heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 16px; }
.heading .el-button { margin-left: auto; }
.el-button.team-primary { background: #575cf6; border: 1px solid #575cf6; color: white; padding-inline: 16px; }
.el-button.team-primary:hover:not(:disabled) { background: #494de2; border-color: #494de2; color: white; }
.el-button.team-primary:disabled { background: #bfc0f6; border-color: #bfc0f6; color: white; }
.el-button.team-action { color: #575cf6; }
.el-button.team-action:disabled { opacity: 0.55; }
.quota { color: #676b84; font-size: 14px; }
.load-error, .action-error { color: #c23c45; font-size: 14px; }

.team-dialog-title, .team-section-heading { display: flex; align-items: center; gap: 12px; }
.team-dialog-title { flex-wrap: wrap; }
.team-dialog-title h2 { margin: 0; color: #1f2333; font-size: 20px; font-weight: 650; }
.team-dialog-icon { display: grid; flex: none; width: 40px; height: 40px; place-items: center; border-radius: 12px; background: var(--color-primary-soft); color: var(--color-primary); font-size: 21px; }
.team-seat-count { padding: 4px 9px; border-radius: 999px; background: #f0f1fc; color: #525884; font-size: 12px; font-variant-numeric: tabular-nums; }
.team-dialog-section { padding: 14px 16px 16px; border: 1px solid #e6e7f3; border-radius: 12px; background: #f8f9fe; }
.team-dialog-section + .team-dialog-section { margin-top: 12px; }
.team-dialog-section h3 { margin: 0 0 12px; color: #242740; font-size: 15px; line-height: 20px; }
.team-section-heading { justify-content: space-between; margin-bottom: 12px; }
.team-section-heading h3 { margin: 0; }
.team-section-heading > span { color: #62698b; font-size: 12px; }
.team-dialog-section :deep(.el-form-item) { margin: 0; }
.team-dialog-section :deep(.el-form-item.is-error) { margin-bottom: 16px; }
.team-dialog-section :deep(.el-form-item__error) { line-height: 1.3; }
.team-dialog-section :deep(.el-form-item__label) { margin-bottom: 6px; color: #373b56; font-size: 13px; }
.team-dialog-section :deep(.el-input__wrapper) { box-sizing: border-box; min-height: 38px; border-radius: 8px; }
.team-dialog-section :deep(.el-input__inner:focus) { outline: none; box-shadow: none; }
.team-input-row { display: flex; align-items: center; gap: 8px; width: 100%; }
.team-input-row .el-input { min-width: 0; }
.team-input-row .team-secondary { flex: none; height: 38px; padding-inline: 12px; border-radius: 8px; }
.team-sms-row { gap: 10px; max-width: 300px; }
.team-sms-row .el-input { flex: 1; width: auto; }
.el-button.team-sms-button {
  --el-button-border-color: var(--color-primary-dark);
  flex: none;
  min-width: 104px;
  height: 38px;
  padding-inline: 10px;
  border: 1px solid var(--el-button-border-color);
  border-radius: 8px;
}
.team-dialing-code { padding-right: 8px; border-right: 1px solid #e2e4f1; color: #565d79; font-size: 13px; line-height: 16px; }
.team-account-summary { display: flex; align-items: center; flex-wrap: wrap; gap: 12px 24px; }
.team-account-summary > div { display: grid; gap: 4px; }
.team-account-summary span { color: #62698b; font-size: 12px; }
.team-account-summary strong { color: #242740; font-size: 14px; font-variant-numeric: tabular-nums; }
.team-account-summary .el-tag { margin-inline-start: auto; }
.team-permissions { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; width: 100%; }
.team-permission-card { box-sizing: border-box; display: flex; align-items: flex-start; height: auto; min-width: 0; min-height: 78px; margin: 0; padding: 10px; border: 1px solid #dfe2f1; border-radius: 9px; background: #fff; white-space: normal; transition: border-color 150ms, background-color 150ms; }
.team-permission-card:hover:not(.is-disabled) { border-color: var(--el-color-primary-light-3); }
.team-permission-card.is-checked { border-color: var(--color-primary); background: var(--color-primary-soft); }
.team-permission-card :deep(.el-checkbox__input) { margin-top: 2px; }
.team-permission-card :deep(.el-checkbox__inner) { border: 1px solid var(--el-color-primary-light-3); }
.team-permission-card :deep(.el-checkbox__inner::after) { border-width: 0 1px 1px 0; }
.team-permission-card :deep(.el-checkbox__label) { display: grid; gap: 4px; min-width: 0; line-height: 1.4; white-space: normal; }
.team-permission-name { font-weight: 600; }
.team-permission-description { color: #565d79; font-size: 12px; }
.team-activation-fields { display: grid; grid-template-columns: 1.08fr 1fr; align-items: start; gap: 12px; }
.team-activation-fields .el-form-item { min-width: 0; }
.team-password-rules { display: flex; flex-wrap: wrap; gap: 4px 12px; margin-top: 7px; color: #62698b; }
.team-password-rules span, .team-code-status { display: inline-flex; align-items: center; gap: 4px; font-size: 12px; line-height: 17px; }
.team-code-status { margin-top: 7px; }
.team-password-rules .rule-met, .team-code-status { color: #147750; }

@media (max-width: 590px) {
  .team-activation-fields { grid-template-columns: 1fr; }
  .team-permissions { grid-template-columns: 1fr; }
  .team-permission-card { min-height: 0; }
  .team-permission-card :deep(.el-checkbox__label) { display: flex; flex-wrap: wrap; align-items: baseline; gap: 2px 8px; }
  .team-dialog-section { padding: 12px; }
}
</style>

<style>
.workspace-team-dialog.el-dialog { display: flex; flex-direction: column; max-height: calc(100dvh - 24px); margin: auto; padding: 0; border-radius: 18px; box-shadow: 0 20px 64px #27245330; }
.workspace-team-dialog .el-dialog__header { margin: 0; padding: 16px 52px 16px 20px; border-bottom: 1px solid #eceef7; }
.workspace-team-dialog .el-dialog__headerbtn { top: 10px; right: 8px; }
.workspace-team-dialog .el-dialog__body { min-height: 0; overflow: auto; padding: 14px 20px; }
.workspace-team-dialog .el-dialog__footer { padding: 12px 20px; border-top: 1px solid #eceef7; }
.workspace-team-dialog .el-dialog__footer .el-button { min-height: 38px; border-radius: 8px; }
@media (max-width: 590px) {
  .workspace-team-dialog .el-dialog__header { padding-inline-start: 14px; }
  .workspace-team-dialog .el-dialog__body, .workspace-team-dialog .el-dialog__footer { padding-inline: 14px; }
}
</style>
