<template>
  <div class="account-pages acct account-v4" :class="{ 'acct--log': active === 'logs', 'acct--billing': active === 'billing' }">
    <div class="acct-shell">
      <aside class="acct-side">
        <div class="acct-side__brand"><span class="acct-side__ic"><AccountIcon name="grid" /></span><span class="acct-side__t">账户管理</span></div>
        <nav class="acct-menu" aria-label="账户管理导航">
          <router-link v-for="item in sideItems" :key="item.key" :to="item.to" class="acct-menu__i" :aria-current="(active === item.key || active === 'closure' && item.key === 'security') ? 'page' : undefined">
            <AccountIcon :name="item.icon" /><span>{{ active !== 'billing' && item.key === 'workspace' ? '账户概览' : item.label }}</span>
          </router-link>
        </nav>
        <slot name="sidebar-context" :can-switch="canSwitch" :open-switch="openSwitch">
          <div v-if="user.me" class="account-v4__service">
            <strong>{{ user.me.tenantName || '当前服务' }}</strong>
            <small>{{ isTeam ? teamRoleLabel(user.me.memberRole)+' · 团队共享积分' : '仅本人使用' }}</small>
            <span v-if="user.me.displayPlanName" class="av4-badge">{{ user.me.displayPlanName }}</span>
            <button v-if="canSwitch" class="av4-link" type="button" @click="openSwitch">切换个人或团队</button>
          </div>
        </slot>
      </aside>
      <section class="acct-main"><div class="acct-wrap">
        <header class="acct-head" :class="{ 'acct-head--actions': $slots['head-actions'] }">
          <div><h1 class="acct-head__h">{{ title || current?.label }}</h1><p v-if="description || current?.description" class="acct-head__d">{{ description || current?.description }}</p></div>
          <slot name="head-actions" />
        </header>
        <slot />
      </div></section>
    </div>
    <AccountWorkspaceSwitch v-if="switching" @close="switching=false" />
    <footer class="mg-foot"><div class="container-page mg-foot__in"><span class="mg-foot__c">© 2026 拾个向 · 广告智能投放平台</span><div class="mg-foot__l"><button class="mg-foot__a" type="button" @click="ElMessage.info('帮助中心即将上线')">帮助中心</button><router-link class="mg-foot__a" to="/legal/terms">使用指南</router-link><router-link class="mg-foot__a" to="/legal/privacy">隐私政策</router-link></div></div></footer>
  </div>
</template>
<script setup lang="ts">
import { accountNavigationForRole,teamRoleLabel } from '@/features/tenant/accountNavigation';
import { useAccountWorkspaces } from '@/features/tenant/useAccountWorkspaces';
import { computed,ref } from 'vue';
import { ElMessage } from 'element-plus';
import AccountIcon from './AccountIcon.vue';
import AccountWorkspaceSwitch from './AccountWorkspaceSwitch.vue';
import { useUserStore } from '@/stores/user';
import './account.css';
import './account-v4.css';
const props = defineProps<{
    active: string;
    title?: string;
    description?: string;
}>();
const user = useUserStore();
const isTeam = computed(() => user.me?.teamWorkspace ?? (!!user.me?.memberRole && user.me.memberRole !== 'OWNER'));
const menus = computed(() => accountNavigationForRole(user.me?.memberRole, user.me?.memberRoles,isTeam.value));
const billingNav: Record<string,string> = {workspace:'账户信息',billing:'订阅与套餐',oauth:'广告投放授权',logs:'操作日志'};
const sideItems = computed(() => props.active === 'billing'
  ? menus.value.filter(item => Object.hasOwn(billingNav,item.key)).map(item=>({ ...item,label:billingNav[item.key] }))
  : menus.value.filter(item => item.sidebar));
const current = computed(() => menus.value.find(item => item.key === props.active));
const {canSwitch}=useAccountWorkspaces(),switching=ref(false);
function openSwitch(){switching.value=true;}
</script>
<style scoped>
.acct-head--actions { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px 16px; }
</style>
