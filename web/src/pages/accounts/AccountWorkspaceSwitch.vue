<template>
  <el-dialog :model-value="true" title="切换个人或团队" class="account-v4 account-workspace-dialog"
    modal-class="account-workspace-overlay" width="min(620px, calc(100vw - 32px))" align-center
    append-to-body :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @close="emit('close')">
    <p class="workspace-switch-intro">只切换当前服务，不移动广告账户或积分。</p>
    <ul v-if="rows.length" class="workspace-switch-list" aria-label="可用服务">
      <li v-for="space in rows" :key="space.tenantId" class="workspace-switch-row"
        :class="{ 'workspace-switch-row--current': space.selected }" :aria-current="space.selected ? 'true' : undefined">
        <span class="av4-icon"><AccountIcon :name="space.icon" /></span>
        <div class="workspace-switch-service">
          <strong>{{ space.name }}</strong>
          <small v-if="space.description">{{ space.description }}</small>
        </div>
        <span v-if="space.selected" class="av4-badge">当前服务</span>
        <button v-else class="av4-button workspace-switch-action" type="button" :disabled="busy"
          :aria-label="`切换到${space.name}`" @click="choose(space.tenantId)">{{ pending === space.tenantId ? '切换中…' : '切换' }}</button>
      </li>
    </ul>
    <p v-else class="workspace-switch-intro" role="status">暂无其他可用服务</p>
    <div class="av4-callout workspace-switch-notice">
      <AccountIcon name="sparkle" />
      <span>个人与自有团队的套餐分别计费；加入他人团队无需额外购买。个人与团队不能重复绑定同一广告账户，确认任务时会再次核对所属服务。</span>
    </div>
    <p v-if="error" class="av4-error" role="alert">{{ error }}</p>
    <template #footer>
      <button class="av4-button av4-button--primary workspace-switch-done" type="button" :disabled="busy" @click="emit('close')">完成</button>
    </template>
  </el-dialog>
</template>
<script setup lang="ts">
import { computed,ref } from 'vue';
import { useQuery } from '@tanstack/vue-query';
import { useUserStore } from '@/stores/user';
import { useAccountWorkspaces } from '@/features/tenant/useAccountWorkspaces';
import { listWorkspaceSwitchOptions } from '@/features/tenant/workspaceApi';
import { workspaceSwitchRows } from '@/features/tenant/workspaceSwitchDisplay';
import { requestFailure } from '@/api/apiErrors';
import AccountIcon from './AccountIcon.vue';
import './account-v4.css';

const user=useUserStore(), {spaces,change}=useAccountWorkspaces(), emit=defineEmits<{close:[]}>();
const {data:details}=useQuery({
  queryKey:computed(()=>['account-workspace-switch-details',user.me?.userId,user.me?.tenantId]),
  enabled:computed(()=>!!user.me?.userId),
  queryFn:listWorkspaceSwitchOptions,
  staleTime:60_000,
  retry:false,
});
const rows=computed(()=>workspaceSwitchRows(spaces.value,details.value ?? [],user.me));
const pending=ref(''),busy=computed(()=>!!pending.value),error=ref('');
async function choose(id:string) {
  if(busy.value || id===user.me?.tenantId)return;
  pending.value=id;error.value='';
  try{await change(id);}catch(e){error.value=requestFailure(e).message;}
  finally{pending.value='';}
}
</script>
<style scoped>
:global(.account-workspace-overlay) { background: rgb(26 27 46 / 38%); backdrop-filter: blur(3px); }
:global(.account-workspace-dialog.el-dialog) {
  --el-dialog-padding-primary: 0px;
  display: flex; flex-direction: column; max-height: calc(100dvh - 32px); overflow: hidden;
  border-radius: 16px; background: var(--av4-card); color: var(--av4-ink);
}
:global(.account-workspace-dialog .el-dialog__header) { flex: none; padding: 24px 26px 0; }
:global(.account-workspace-dialog .el-dialog__title) { display: block; padding-right: 28px; color: var(--av4-ink); font-size: 20px; font-weight: 600; }
:global(.account-workspace-dialog .el-dialog__headerbtn) { top: 9px; right: 9px; }
:global(.account-workspace-dialog .el-dialog__headerbtn .el-dialog__close) { color: var(--av4-muted); }
:global(.account-workspace-dialog .el-dialog__body) { min-height: 0; overflow-y: auto; overscroll-behavior: contain; padding: 10px 26px 24px; }
:global(.account-workspace-dialog .el-dialog__footer) {
  flex: none; padding: 15px 26px; border-top: 1px solid var(--av4-line);
  background: color-mix(in srgb, var(--av4-soft) 35%, var(--av4-card));
}
.workspace-switch-intro { margin: 0 0 20px; color: var(--av4-muted); font-size: 13px; line-height: 1.6; }
.workspace-switch-list { display: grid; gap: 12px; margin: 0; padding: 0; list-style: none; }
.workspace-switch-row {
  display: grid; grid-template-columns: auto minmax(0, 1fr) auto; align-items: center; gap: 12px;
  box-sizing: border-box; min-height: 76px; padding: 14px 16px; border: 1px solid var(--av4-line); border-radius: 10px;
}
.workspace-switch-row--current {
  background: var(--av4-soft); border-color: color-mix(in srgb, var(--av4-brand) 24%, var(--av4-line));
}
.workspace-switch-service { display: grid; gap: 4px; color: var(--av4-ink); overflow-wrap: anywhere; }
.workspace-switch-service strong { font-size: 13px; font-weight: 600; }
.workspace-switch-service small { color: var(--av4-muted); font-size: 12px; word-break: keep-all; }
.workspace-switch-notice { margin-top: 15px; }
.av4-button.workspace-switch-action { min-height: 30px; padding-inline: 10px; }
.av4-button.workspace-switch-done { min-height: 38px; padding-inline: 14px; }
@media (max-width: 480px) {
  :global(.account-workspace-dialog .el-dialog__header) { padding: 20px 16px 0; }
  :global(.account-workspace-dialog .el-dialog__body) { padding: 10px 16px 20px; }
  :global(.account-workspace-dialog .el-dialog__footer) { padding: 12px 16px; }
  .workspace-switch-row { padding: 12px 10px; gap: 8px; }
  .av4-button.workspace-switch-action, .av4-button.workspace-switch-done { min-height: 44px; }
}
</style>
