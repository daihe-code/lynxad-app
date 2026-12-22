<template>
  <WorkspaceTeam v-if="tab==='team'" />
  <AccountShell v-else :active="tab">
    <template v-if="tab==='workspace'" #head-actions><router-link class="av4-link" :to="accountLogsPath">操作记录</router-link></template>
    <template v-else-if="tab==='logs'" #head-actions>
      <router-link class="av4-button" to="/accounts?tab=workspace">返回概览</router-link>
    </template>
    <template v-else-if="tab==='oauth' && (user.paidAccess || user.me?.subscriptionPlanCode)" #head-actions>
      <button class="av4-button av4-button--primary" type="button" :disabled="!user.paidAccess" @click="router.push('/accounts?tab=oauth&modal=add')">＋ 绑定我的账户</button>
    </template>
    <AccountOverview v-if="tab==='workspace'" />
    <WorkspaceSettings v-else-if="tab==='workspace-tools'" />
    <WorkspaceRecharge v-else-if="tab==='recharge'" :key="user.me?.tenantId" />
    <AccountAdvertising v-else-if="tab==='oauth'" :key="user.me?.tenantId" />
    <AccountLogs v-else-if="tab==='logs'" :key="user.me?.tenantId" />
    <AccountBenefits v-else-if="tab==='benefits'" />
    <PersonalSecurity v-else-if="tab==='security'" />
    <AccountClosureFlow v-else-if="tab==='closure'" @close="router.push(accountSecurityPath)" />
    <AccountInfo v-else-if="tab==='info'" />
  </AccountShell>
</template>
<script setup lang="ts">
import { computed, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useUserStore } from '@/stores/user';
import { accountLogsPath,accountSecurityPath,canSuperviseTeam } from '@/features/tenant/accountNavigation';
import AccountShell from './AccountShell.vue';
import AccountOverview from './AccountOverview.vue';
import AccountBenefits from './AccountBenefits.vue';
import AccountClosureFlow from './AccountClosureFlow.vue';
import AccountInfo from './AccountInfo.vue';
import WorkspaceSettings from './WorkspaceSettings.vue';
import WorkspaceTeam from './WorkspaceTeam.vue';
import WorkspaceRecharge from './WorkspaceRecharge.vue';
import AccountAdvertising from './AccountAdvertising.vue';
import AccountLogs from './AccountLogs.vue';
import PersonalSecurity from './PersonalSecurity.vue';
const route = useRoute(), router = useRouter();
const user = useUserStore();
const isOwner = computed(() => user.me?.memberRole === 'OWNER');
const canManageTeam = computed(() => user.me?.teamWorkspace===true && canSuperviseTeam(user.me?.memberRole));
const tab = computed(() => {
  const requested = String(route.query.tab);
  if ((requested === 'team' && canManageTeam.value) || (requested === 'recharge' && isOwner.value)) return requested;
  if (requested==='oauth' && ['VIEWER','FINANCE'].includes(user.me?.memberRole ?? '')) return 'workspace';
  return ['workspace','workspace-tools','oauth','logs','benefits','info','security','closure'].includes(requested) ? requested : 'workspace';
});
watch([() => route.query.tab, isOwner, canManageTeam], ([value, owner, manager]) => {
  if (value === 'billing') void router.replace({ path: '/subscription', query: { ...route.query, tab: undefined } });
  if ((value === 'team' && !manager) || (value === 'recharge' && !owner)) void router.replace({ query: { ...route.query, tab: undefined } });
}, { immediate: true });
</script>
