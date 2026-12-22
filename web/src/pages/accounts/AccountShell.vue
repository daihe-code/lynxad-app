<template>
  <div class="account-pages acct account-v4" :class="{ 'account-reference': ['workspace','oauth','logs','security','closure','team'].includes(active), 'acct--overview': active === 'workspace', 'acct--log': active === 'logs', 'acct--billing': active === 'billing' }">
    <div class="acct-shell">
      <aside class="acct-side">
        <div class="acct-side__brand"><span class="acct-side__ic"><AccountIcon name="grid" /></span><span class="acct-side__t">账户管理</span></div>
        <nav class="acct-menu" aria-label="账户管理导航">
          <router-link v-for="item in sideItems" :key="item.key" :to="item.to" class="acct-menu__i" :aria-current="(active === item.key || active === 'closure' && item.key === 'security') ? 'page' : undefined">
            <AccountIcon :name="item.icon" /><span>{{ item.key === 'workspace' ? '账户概览' : item.label }}</span>
          </router-link>
        </nav>
        <slot name="sidebar-context" :can-switch="canSwitch" :open-switch="openSwitch">
          <div v-if="user.me" class="account-v4__service">
            <strong>{{ accountServiceName(isTeam, user.me.tenantName, user.me.nickname) }}</strong>
            <small>{{ isTeam ? teamRoleLabel(user.me.memberRole)+' · '+(unopened?'服务未开通':'团队共享积分') : active==='billing'?'个人工作 · 仅本人使用':'仅本人使用' }}</small>
            <span v-if="user.me.displayPlanName || active!=='billing'" class="av4-badge">{{ active==='billing' || user.paidAccess ? user.me.displayPlanName : unopened?'未开通套餐':'套餐已到期' }}</span>
            <button v-if="canSwitch" class="av4-link" type="button" @click="openSwitch">切换个人或团队</button>
          </div>
        </slot>
        <div v-if="active==='billing'" class="subscription-aside-help"><span aria-hidden="true">✧</span>小灵和你一起<br>把投放这件事做好</div>
      </aside>
      <section class="acct-main"><div class="acct-wrap">
        <header class="acct-head" :class="{ 'acct-head--actions': $slots['head-actions'] }">
          <div><h1 class="acct-head__h">{{ title || current?.label }}</h1><p v-if="description || current?.description" class="acct-head__d">{{ description || subtitle }}</p></div>
          <slot name="head-actions" />
        </header>
        <slot />
      </div></section>
    </div>
    <AccountWorkspaceSwitch v-if="switching" @close="switching=false" />
    <AppFooter />
  </div>
</template>
<script setup lang="ts">
import { accountNavigationForRole,teamRoleLabel } from '@/features/tenant/accountNavigation';
import { useAccountWorkspaces } from '@/features/tenant/useAccountWorkspaces';
import { computed,ref } from 'vue';
import AppFooter from "@/components/AppFooter.vue";
import { accountServiceName } from './accountFormat';
import AccountIcon from './AccountIcon.vue';
import AccountWorkspaceSwitch from './AccountWorkspaceSwitch.vue';
import { useUserStore } from '@/stores/user';
import './account.css';
import './account-v4.css';
import './account-reference.css';
const props = defineProps<{
    active: string;
    title?: string;
    description?: string;
}>();
const user = useUserStore();
const isTeam = computed(() => user.me?.teamWorkspace ?? (!!user.me?.memberRole && user.me.memberRole !== 'OWNER'));
const unopened = computed(() => !user.paidAccess && !user.me?.subscriptionPlanCode);
const menus = computed(() => accountNavigationForRole(user.me?.memberRole, user.me?.memberRoles,isTeam.value));
const sideItems = computed(() => menus.value.filter(item => item.sidebar));
const current = computed(() => menus.value.find(item => item.key === props.active));
const subtitle = computed(() => {
  if (unopened.value && props.active==='workspace') return '查看服务开通状态，选择适合的套餐。';
  if (unopened.value && props.active==='oauth') return '当前服务尚未开通，暂无已绑定广告账户。';
  if (unopened.value && props.active==='logs') return '仅展示当前服务真实发生的操作。';
  return current.value?.description;
});
const {canSwitch}=useAccountWorkspaces(),switching=ref(false);
function openSwitch(){switching.value=true;}
</script>
<style scoped>
.acct-head--actions { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px 16px; }
.account-reference .account-v4__service .av4-badge { border: 1px solid var(--av4-selected); background: var(--av4-card); color: var(--av4-muted); }
@media (max-width: 639px) {
  .acct--overview .acct-menu { padding-inline: 12px; }
  .acct--overview .acct-menu__i { padding-inline: 4px; font-size: 13px; gap: 6px; }
  .acct--overview .acct-head--actions { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: start; }
  .acct--overview .acct-head--actions :slotted(a) { line-height: 28px; }
}
</style>
