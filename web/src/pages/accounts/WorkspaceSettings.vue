<template>
  <div v-loading="loading" class="workspace-settings">
    <template v-if="overview">
      <section class="acct-card workspace-overview" aria-labelledby="workspace-name">
        <header class="workspace-heading">
          <span class="workspace-mark"><AccountIcon name="grid" /></span>
          <div class="workspace-identity">
            <h2 id="workspace-name">{{ overview.name }}</h2>
            <el-tag v-if="roleLabel" class="workspace-role" effect="light" size="small">{{ roleLabel }}</el-tag>
          </div>
          <div class="workspace-quota">
            <AccountIcon name="douyin" />
            <span>千川账户</span>
            <strong>{{ overview.accountsUsed }} / {{ overview.accountLimit }}</strong>
          </div>
          <el-button v-if="!isOwner" text type="danger" :disabled="teamBusy" @click="leave">退出团队</el-button>
          <el-button v-else-if="overview.isTeam" text type="danger" @click="terminateOpen=true">终止团队</el-button>
        </header>
        <div v-if="ownership" class="group-actions">
          <span>{{ ownership.canAccept ? '你收到了团队所有权转让请求' : '所有权转让待接收人确认' }}</span>
          <el-button v-if="ownership.canAccept" text type="primary" :disabled="teamBusy" @click="respondOwnership(true)">接受转让</el-button>
          <el-button v-else text :disabled="teamBusy" @click="respondOwnership(false)">撤回转让</el-button>
        </div>
        <section v-if="overview.wallet || isOwner" class="wallet-grid" aria-label="工作空间积分">
          <div class="wallet-available">
            <div class="wallet-value">
              <span><AccountIcon name="wallet" />可用积分</span>
              <strong>{{ overview.wallet ? number(overview.wallet.available) : '—' }}</strong>
              <button v-if="overview.wallet" class="link-act" type="button" @click="batchesOpen=true">查看积分批次</button>
            </div>
            <router-link v-if="isOwner" :to="pointRechargePath" class="workspace-recharge-link">
              <AccountIcon name="plus" />积分充值
            </router-link>
          </div>
          <dl v-if="overview.wallet" class="wallet-usage">
            <div><dt>预占积分</dt><dd>{{ number(overview.wallet.frozen) }}</dd></div>
            <div><dt>已消耗积分</dt><dd>{{ number(overview.wallet.consumed) }}</dd></div>
          </dl>
        </section>
        <el-alert v-if="pointsWarning" class="wallet-warning" :title="pointsWarning" type="warning" show-icon :closable="false" />
      </section>

      <section class="acct-card" aria-labelledby="workspace-groups-heading">
        <header class="section-heading">
          <h2 id="workspace-groups-heading" class="acct-card__t">客户分组</h2>
          <button v-if="canManage" type="button" class="workspace-add-group" @click="editClient()">
            <AccountIcon name="plus" />新增分组
          </button>
        </header>
        <ul v-if="overview.clientSpaces.length" class="client-groups">
          <li v-for="client in overview.clientSpaces" :key="client.id" class="client-group">
            <div class="client-group-title">
              <span class="group-mark"><AccountIcon name="folder" /></span>
              <strong>{{ client.name }}</strong>
              <span v-if="client.is_default" class="group-default">默认</span>
            </div>
            <div v-if="canManage" class="group-actions">
              <button type="button" @click="editClient(client)">重命名</button>
              <button v-if="!client.is_default" type="button" class="group-remove" @click="removeClient(client)">删除</button>
            </div>
          </li>
        </ul>
        <p v-else class="workspace-empty">暂无客户分组</p>
      </section>

      <section class="acct-card" aria-labelledby="workspace-bindings-heading">
        <header class="section-heading">
          <h2 id="workspace-bindings-heading" class="acct-card__t">账户绑定</h2>
          <el-button v-if="overview.isTeam" text type="primary" @click="crossTeamOpen = true">跨团队交接</el-button>
        </header>
        <el-table :data="accounts" row-key="id" class="account-bindings" empty-text="暂无绑定的广告账户">
          <el-table-column label="广告账户" min-width="180">
            <template #default="{ row }">
              <strong class="binding-name">{{ row.account_name }}</strong>
              <span class="binding-id">ID {{ row.advertiser_id }}</span>
            </template>
          </el-table-column>
          <el-table-column label="绑定状态" min-width="100">
            <template #default="{ row }">
              <el-tag size="small" effect="light" :type="bindingStatus[row.status]?.type || 'info'">
                {{ row.cross_team_pending ? '跨团队交接中' : bindingStatus[row.status]?.label || row.status }}
              </el-tag>
              <span v-if="row.reusable_at && ['RELEASING', 'HANDOFF_PENDING'].includes(row.status)" class="binding-id">最早 {{ date(row.reusable_at) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="授权" min-width="90">
            <template #default="{ row }">
              <el-tag size="small" effect="light" :type="row.authorization_status === 'ACTIVE' && row.status !== 'MEMBER_SUSPENDED' ? 'success' : 'info'">
                {{ row.authorization_status === 'ACTIVE' && row.status !== 'MEMBER_SUSPENDED' ? '已授权' : '未生效' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="authorization_paths" label="授权路径" min-width="90" />
          <el-table-column label="客户分组" min-width="145">
            <template #default="{ row }">
              <el-select v-if="row.bound_user_id === user.me?.userId && row.status === 'ACTIVE'" :model-value="row.client_space_id"
                :aria-label="`${row.account_name}的客户分组`" @change="(id: string) => assign(row, id)">
                <el-option v-for="client in overview.clientSpaces" :key="client.id" :label="client.name" :value="client.id" />
              </el-select>
              <span v-else>{{ overview.clientSpaces.find(client => client.id === row.client_space_id)?.name || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" min-width="146">
            <template #default="{ row }">
              <span v-if="row.cross_team_pending">请到跨团队交接查看</span>
              <el-button v-else-if="row.status === 'HANDOFF_PENDING' && row.handoff_membership_id === overview.membershipId" text type="primary" :disabled="teamBusy" @click="takeOver(row)">本人授权接手</el-button>
              <el-button v-else-if="(['ACTIVE', 'MEMBER_SUSPENDED', 'RELEASING', 'HANDOFF_PENDING'].includes(row.status) && row.bound_user_id === user.me?.userId) || (isOwner && ['MEMBER_SUSPENDED', 'RELEASING', 'HANDOFF_PENDING'].includes(row.status))" text :disabled="teamBusy" @click="editHandoff(row)">{{ row.status === 'HANDOFF_PENDING' ? '变更接收人' : '交接账户' }}</el-button>
            </template>
          </el-table-column>
        </el-table>
      </section>

      <PointTaskDetails :key="`${overview.tenantId}:${overview.membershipId}`" :owner="isOwner" :refresh-key="ledgerRefresh" />
      <section v-if="overview.wallet" class="acct-card workspace-ledger">
        <header class="section-heading"><h2 class="acct-card__t">积分流水</h2></header>
        <PointLedgerTable :key="overview.tenantId" :fetch-page="workspacePointHistory" :refresh-key="ledgerRefresh" show-date-filter />
      </section>
    </template>
    <el-button v-else-if="!loading" @click="load">重新加载</el-button>
    <PointBatchDetails v-if="batchesOpen && overview?.wallet" :key="overview.tenantId" :focus-batch="focusedBatch" @close="closeBatches" />
    <WorkspaceTerminationModal v-if="terminateOpen && overview" :tenant="overview.tenantId" @close="terminateOpen=false" />
    <CrossTeamHandoffs v-if="crossTeamOpen && overview?.isTeam" :key="overview.tenantId" :tenant-id="overview.tenantId"
      :owner="isOwner" :accounts="accounts" @updated="load" @close="crossTeamOpen = false" />
    <el-dialog v-model="clientDialog" :title="editing ? '重命名分组' : '新增分组'" width="min(420px, calc(100vw - 32px))">
      <el-input v-model="clientName" maxlength="128" placeholder="分组名称" aria-label="分组名称" />
      <p v-if="clientError" class="field-error" role="alert">{{ clientError }}</p>
      <template #footer>
        <el-button @click="clientDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveClient">保存</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="handoffOpen" title="账户交接 · 接收人重新授权" width="min(520px, calc(100vw - 32px))">
      <dl v-if="handoffRow" class="av4-kv">
        <div><dt>实际广告账户</dt><dd>{{ handoffRow.account_name }} · {{ handoffRow.advertiser_id }}</dd></div>
        <div><dt>所属服务</dt><dd>{{ overview?.name }}</dd></div>
        <div><dt>当前状态</dt><dd>{{ serviceState(handoffRow) }}</dd></div>
        <div><dt>接收条件</dt><dd>具备本人平台操作权限，且符合当前团队名额</dd></div>
      </dl>
      <el-select v-model="recipient" placeholder="选择接收人" aria-label="选择接收人">
        <el-option v-for="item of recipients" :key="item.membership_id" :value="item.membership_id" :label="item.nickname ? `${item.nickname} · ${item.phone}` : item.phone" />
      </el-select>
      <p class="av4-callout">发起后停止原绑定的新操作，核实在途请求。不会自动暂停已有投放，保护期结束后由接收人使用自己的千川账号授权，不继承原授权。</p>
      <template #footer>
        <el-button @click="handoffOpen = false">取消</el-button>
        <el-button type="primary" :disabled="!recipient" :loading="teamBusy" @click="saveHandoff">确认交接</el-button>
      </template>
    </el-dialog>
  </div>
</template>
<script setup lang="ts">
import WorkspaceTerminationModal from './WorkspaceTerminationModal.vue';
import CrossTeamHandoffs from './CrossTeamHandoffs.vue';
import { computed, onMounted, ref, watch } from 'vue';
import { serviceState } from '@/features/tenant/accountBindingDisplay';
import { useRoute, useRouter } from 'vue-router';
import { isPointBatchId } from '@/features/tenant/inboxPresentation';
import { ElMessage, ElMessageBox } from 'element-plus';
import { useUserStore } from '@/stores/user';
import PointLedgerTable from '@/components/PointLedgerTable.vue';
import PointTaskDetails from './PointTaskDetails.vue';
import PointBatchDetails from './PointBatchDetails.vue';
import AccountIcon from './AccountIcon.vue';
import { pointRechargePath } from '@/features/tenant/accountNavigation';
import { getGenerationAccess, pointsBalanceWarning } from '@/features/billing/billingApi';
import { requestFailure } from '@/api/apiErrors';
import { oauthUrl } from '@/features/identity/oauthApi';
import { workspaceOverview, workspaceAccounts, workspacePointHistory, saveClientSpace, deleteClientSpace, assignClientSpace, workspaceAccountLabel,
  pendingOwnership, acceptOwnership, cancelOwnership, leaveTeam, handoffRecipients, requestHandoff,
  type PendingOwnership, type HandoffRecipient, type WorkspaceOverview, type AccountBinding, type ClientSpace } from '@/features/tenant/workspaceApi';
const user = useUserStore(), overview = ref<WorkspaceOverview>(), accounts = ref<AccountBinding[]>([]), loading = ref(true);
const terminateOpen = ref(false);
const crossTeamOpen = ref(false);
const route=useRoute(),router=useRouter();
const batchesOpen = ref(false);
const focusedBatch=computed(()=>isPointBatchId(route.query.pointBatch)?route.query.pointBatch:undefined);
watch(focusedBatch,(next,previous)=>{if(next)batchesOpen.value=true;else if(previous)batchesOpen.value=false;},{immediate:true});
function closeBatches(){
  batchesOpen.value=false;
  if(focusedBatch.value)void router.replace({ query:{ ...route.query,pointBatch:undefined } });
}
const ledgerRefresh = ref(0);
const isOwner = computed(() => overview.value?.role === 'OWNER');
const roleLabel = computed(() => workspaceAccountLabel(overview.value?.role));
const canManage = computed(() => ['OWNER', 'ADMIN'].includes(overview.value?.role || ''));
const bindingStatus: Record<string, { label: string; type: 'success' | 'warning' | 'info' }> = {
  ACTIVE: { label: '已绑定', type: 'success' },
  REVIEW_REQUIRED: { label: '待核验', type: 'warning' },
  MEMBER_SUSPENDED: { label: '待本人重新授权', type: 'warning' },
  HANDOFF_PENDING: { label: '待交接', type: 'warning' },
  RELEASING: { label: '解绑保护期', type: 'warning' },
  RELEASED: { label: '已解绑', type: 'info' },
};
const number = (value: number) => Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 4 });
const pointsWarning = ref('');
const date = (value: string) => new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false });
const ownership = ref<PendingOwnership | null>(null), teamBusy = ref(false);
const handoffOpen = ref(false), recipient = ref(''), handoffRow = ref<AccountBinding>(), recipients = ref<HandoffRecipient[]>([]);
async function leave() {
  try { await ElMessageBox.confirm('退出后将立即失去当前团队的操作权限。已有千川投放不会自动暂停。', '退出团队', { type: 'warning', confirmButtonText: '确认退出' }); } catch { return; }
  teamBusy.value = true;
  try { await leaveTeam(); await user.logout(); window.location.replace('/login'); }
  catch (error) { ElMessage.error(requestFailure(error).message); }
  finally { teamBusy.value = false; }
}
async function respondOwnership(accept: boolean) {
  if (!ownership.value) return;
  const id = ownership.value.id;
  if (accept) {
    try { await ElMessageBox.confirm('接受后你将成为当前团队所有者，已有账务、账户绑定和投放不变。', '接受所有权', { type: 'warning' }); } catch { return; }
  }
  teamBusy.value = true;
  try { if (accept) { await acceptOwnership(id); await user.loadMe(); } else await cancelOwnership(id); await load(); }
  catch (error) { ElMessage.error(requestFailure(error).message); }
  finally { teamBusy.value = false; }
}
async function editHandoff(row: AccountBinding) {
  teamBusy.value = true;
  try {
    recipients.value = (await handoffRecipients()).filter(item => item.user_id !== row.bound_user_id);
    if (!recipients.value.length) { ElMessage.info('当前团队没有可接手的成员'); return; }
    recipient.value = row.handoff_membership_id || ''; handoffRow.value = row; handoffOpen.value = true;
  } catch (error) { ElMessage.error(requestFailure(error).message); }
  finally { teamBusy.value = false; }
}
async function saveHandoff() {
  if (!handoffRow.value || !recipient.value) return;
  teamBusy.value = true;
  try { await requestHandoff(handoffRow.value.id, recipient.value); handoffOpen.value = false; await load(); }
  catch (error) { ElMessage.error(requestFailure(error).message); }
  finally { teamBusy.value = false; }
}
async function takeOver(row: AccountBinding) {
  teamBusy.value = true;
  try {
    const { url } = await oauthUrl('QIANCHUAN', '/accounts?tab=oauth', row.id);
    const destination = new URL(url);
    if (destination.protocol !== 'https:' || destination.hostname !== 'qianchuan.jinritemai.com') throw new Error('千川授权链接无效');
    window.location.assign(destination.href);
  } catch (error) { ElMessage.error(requestFailure(error).message); }
  finally { teamBusy.value = false; }
}
async function load() {
  loading.value = true;
  try {
    const next = await workspaceOverview();
    if (overview.value?.tenantId === next.tenantId) ledgerRefresh.value++;
    overview.value = next;
    if (overview.value.wallet) {
      const access = await getGenerationAccess().catch(() => undefined);
      pointsWarning.value = pointsBalanceWarning(access);
    } else {
      pointsWarning.value = '';
    }
    [accounts.value, ownership.value] = await Promise.all([workspaceAccounts(), pendingOwnership().catch(() => null)]);
  } finally {
    loading.value = false;
  }
}
const clientDialog = ref(false), clientName = ref(''), clientError = ref(''), editing = ref<string>(), saving = ref(false);
function editClient(client?: ClientSpace) { editing.value = client?.id; clientName.value = client?.name || ''; clientError.value = ''; clientDialog.value = true; }
async function saveClient() { if (!clientName.value.trim()) { clientError.value = '请输入分组名称'; return; } saving.value = true; try { await saveClientSpace(clientName.value.trim(), editing.value); clientDialog.value = false; await load(); } finally { saving.value = false; } }
async function removeClient(client: ClientSpace) { try { await ElMessageBox.confirm(`删除分组“${client.name}”？`, '删除分组', { type: 'warning' }); } catch { return; } await deleteClientSpace(client.id); await load(); ElMessage.success({ message: '删除成功', duration: 3000 }); }
async function assign(account: AccountBinding, client: string) { await assignClientSpace(account.id, client); account.client_space_id = client; }
onMounted(() => { void load().catch(() => {}); });
</script>
<style scoped>
.workspace-settings { min-width: 0; color: rgb(var(--c-text-1)); }
.workspace-heading, .section-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.workspace-heading { flex-wrap: wrap; }
.workspace-mark, .group-mark {
  display: inline-grid; flex: none; place-items: center; color: rgb(var(--c-primary-ink));
  background: rgb(var(--c-primary-soft)); border-radius: 12px;
}
.workspace-mark { width: 44px; height: 44px; }
.workspace-mark svg { width: 22px; height: 22px; }
.workspace-identity { display: flex; flex: 1 1 140px; align-items: center; flex-wrap: wrap; min-width: 0; gap: 8px; }
.workspace-identity h2 { margin: 0; font-size: 21px; font-weight: 700; line-height: 1.3; overflow-wrap: anywhere; }
.workspace-role { border: 0; border-radius: 6px; }
.workspace-quota {
  display: inline-flex; flex: none; align-items: center; gap: 7px; padding: 8px 10px;
  border: 1px solid rgb(var(--c-border)); border-radius: 10px; color: rgb(var(--c-text-3)); font-size: 13px;
}
.workspace-quota svg { width: 16px; height: 16px; color: rgb(var(--c-primary-ink)); }
.workspace-quota strong { color: rgb(var(--c-text-1)); font-variant-numeric: tabular-nums; }
.wallet-grid { display: grid; grid-template-columns: minmax(0, 1.55fr) minmax(0, 1fr); gap: 12px; margin-top: 20px; }
.wallet-available {
  display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px;
  padding: 18px; border: 1px solid rgb(var(--c-primary) / .13); border-radius: 14px;
  background: linear-gradient(110deg, #efedff, #f8f7ff);
}
.wallet-available:only-child { grid-column: 1 / -1; }
.wallet-value { display: grid; min-width: 0; gap: 5px; }
.wallet-value span { display: inline-flex; gap: 7px; align-items: center; color: rgb(var(--c-primary-ink)); font-size: 14px; font-weight: 600; }
.wallet-value span svg { width: 16px; height: 16px; }
.wallet-value strong { font-size: 32px; line-height: 1.2; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.workspace-recharge-link {
  display: inline-flex; align-items: center; justify-content: center; gap: 7px; min-height: 44px; padding: 9px 16px;
  border-radius: 10px; background: rgb(var(--c-primary)); color: #fff; font-size: 14px; font-weight: 700;
  box-shadow: 0 4px 10px rgb(var(--c-primary) / .22); white-space: nowrap;
}
.workspace-recharge-link:hover { background: rgb(var(--c-primary-hover)); }
.workspace-recharge-link svg { width: 17px; height: 17px; }
.wallet-usage {
  display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); align-items: center;
  margin: 0; padding: 13px 0; border: 1px solid rgb(var(--c-border)); border-radius: 14px; background: #fafafe;
}
.wallet-usage > div { display: grid; gap: 7px; padding: 4px 15px; }
.wallet-usage > div + div { border-left: 1px solid rgb(var(--c-border)); }
.wallet-usage dt { color: rgb(var(--c-text-3)); font-size: 13px; }
.wallet-usage dd { margin: 0; font-size: 21px; font-weight: 700; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.wallet-warning { margin-top: 14px; }
.section-heading { flex-wrap: wrap; margin-bottom: 16px; }
.section-heading h2 { margin: 0; }
.workspace-add-group {
  display: inline-flex; align-items: center; gap: 5px; min-height: 34px; padding: 5px 10px;
  border: 1px solid rgb(var(--c-border)); border-radius: 8px; color: rgb(var(--c-primary-ink)); font-size: 13px; font-weight: 600;
}
.workspace-add-group:hover { background: rgb(var(--c-primary-soft-3)); }
.workspace-add-group svg { width: 15px; height: 15px; }
.client-groups { display: grid; grid-template-columns: repeat(auto-fill, minmax(min(100%, 210px), 1fr)); gap: 12px; margin: 0; padding: 0; list-style: none; }
.client-group { padding: 12px 14px; border: 1px solid rgb(var(--c-border)); border-radius: 12px; background: #fafafe; }
.client-group-title { display: flex; align-items: center; gap: 8px; }
.group-mark { width: 32px; height: 32px; border-radius: 8px; }
.group-mark svg { width: 17px; height: 17px; }
.client-group-title strong { font-size: 14px; font-weight: 600; overflow-wrap: anywhere; }
.group-default { flex: none; padding: 2px 5px; border-radius: 5px; background: rgb(var(--c-primary-soft)); color: rgb(var(--c-primary-ink)); font-size: 11px; }
.group-actions { display: flex; flex-wrap: wrap; gap: 14px; margin-top: 8px; }
.group-actions button { min-height: 28px; color: rgb(var(--c-primary-ink)); font-size: 13px; }
.group-actions .group-remove { color: var(--el-color-danger); }
.group-actions button:hover { text-decoration: underline; text-underline-offset: 3px; }
.workspace-empty { margin: 0; color: rgb(var(--c-text-3)); font-size: 14px; }
.account-bindings { --el-table-header-bg-color: #f7f8fc; --el-table-border-color: #eceef6; border-radius: 10px; }
.account-bindings :deep(.el-table__cell) { padding-block: 10px; }
.account-bindings :deep(.el-tag--success) { --el-tag-text-color: #1a6b4c; }
.account-bindings :deep(.el-tag--warning) { --el-tag-text-color: #885019; }
.account-bindings :deep(.el-tag--info) { --el-tag-text-color: #616781; }
.binding-name, .binding-id { display: block; overflow-wrap: anywhere; }
.binding-name { color: rgb(var(--c-text-1)); font-weight: 600; }
.binding-id { margin-top: 3px; color: rgb(var(--c-text-3)); font-size: 12px; font-variant-numeric: tabular-nums; }
.workspace-ledger :deep(.ledger-filters .el-select) { width: 178px; }
.workspace-ledger :deep(.ledger-filters .el-date-editor) { flex: 0 1 258px; }
.workspace-ledger :deep(.ledger-filters .el-button) {
  padding-inline: 12px; border: 1px solid rgb(var(--c-border)); border-radius: 8px; font-size: 13px;
}
.workspace-ledger :deep(.ledger-filters .el-button:hover) { color: rgb(var(--c-primary-ink)); }
.field-error { margin-top: 8px; color: var(--el-color-danger); font-size: 13px; }
@media (max-width: 700px) {
  .wallet-grid { grid-template-columns: minmax(0, 1fr); }
  .wallet-value strong { font-size: 27px; }
}
@media (max-width: 400px) {
  .wallet-available { padding: 13px; gap: 8px; }
  .workspace-recharge-link { padding-inline: 11px; }
}
</style>
