<template>
  <span v-if="user.me && !user.me.subscriptionPlanCode && !user.paidAccess" class="account-header-team">未开通套餐</span>
  <router-link v-else-if="showBalance && balance != null" class="account-header-balance" :class="{ 'is-debt': balance < 0 }" to="/accounts?tab=benefits"><span aria-hidden="true">✦</span>{{ formatted }} 积分{{ balance < 0 ? '（欠分）' : '' }}</router-link>
  <span v-else-if="user.me?.teamWorkspace && !showBalance" class="account-header-team">{{ user.me.tenantName }}</span>
</template>
<script setup lang="ts">
import { computed } from 'vue';
import { useQuery } from '@tanstack/vue-query';
import { workspaceOverview } from '@/features/tenant/workspaceApi';
import { canSuperviseTeam } from '@/features/tenant/accountNavigation';
import { useUserStore } from '@/stores/user';
const user=useUserStore();
const showBalance=computed(()=>canSuperviseTeam(user.me?.memberRole)||user.me?.memberRoles?.includes('FINANCE'));
const {data}=useQuery({queryKey:computed(()=>['account-header-balance',user.me?.tenantId,user.me?.userId,user.me?.memberRole]),
  queryFn:({signal})=>workspaceOverview(signal),enabled:computed(()=>!!user.me?.tenantId&&showBalance.value),staleTime:60_000,retry:false});
const balance=computed(()=>data.value?.wallet?.available??data.value?.availablePoints);
const formatted=computed(()=>Number(balance.value).toLocaleString('zh-CN',{maximumFractionDigits:4}));
</script>
<style scoped>
.account-header-balance { display:inline-flex;align-items:center;gap:6px;white-space:nowrap;border:1px solid var(--el-color-primary-light-8);padding:6px 11px;border-radius:99px;background:var(--color-primary-soft);color:var(--color-text);font-size:12px; }
.account-header-balance.is-debt { color:var(--el-color-danger);background:var(--el-color-danger-light-9); }
.account-header-team { color:var(--color-muted);white-space:nowrap;font-size:12px;max-width:11em;overflow:hidden;text-overflow:ellipsis; }
@media(max-width:640px){.account-header-balance,.account-header-team{display:none}}
</style>
