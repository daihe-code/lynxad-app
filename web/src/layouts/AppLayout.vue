<template>
  <div class="app-shell" :class="{ 'campaign-shell': route.path === '/campaigns' || isReference, 'create-shell': isCreate, 'asset-shell': isAsset, 'account-shell': isAccount, 'account-reference-header': route.path === '/accounts', 'subscription-header': route.path === '/subscription', 'reference-content': isReference, 'reference-header': usesReferenceHeader }">
    <header class="topbar" :class="{ 'campaign-list-topbar': showAdvertisingAccount, 'overview-topbar': isOverview }">
      <div class="topbar-inner">
      <div class="left">
        <router-link :to="usesReferenceHeader ? '/' : '/campaigns'" class="brand" aria-label="拾个向">
          <img src="/shigexiang-logo.svg" alt="" width="32" height="32">
          <span class="brand-name">拾个向</span>
        </router-link>
        <el-menu id="app-navigation" mode="horizontal" :ellipsis="false" :default-active="active" @select="navOpen = false" :class="{ 'mobile-menu-open': usesReferenceHeader && navOpen }" router>
          <el-menu-item v-if="businessWriteRole" index="/campaigns">广告投放</el-menu-item>
          <el-menu-item v-if="businessWriteRole" index="/creatives">素材中心</el-menu-item>
          <el-menu-item v-if="businessWriteRole && !usesReferenceHeader" index="/analytics">数据分析</el-menu-item>
          <el-menu-item index="/accounts">账户管理</el-menu-item>
        </el-menu>
      </div>
      <div class="right">
        <button v-if="usesReferenceHeader" class="nav-toggle" type="button" :aria-label="navOpen ? '收起导航' : '展开导航'" aria-controls="app-navigation" :aria-expanded="navOpen" @click="navOpen = !navOpen"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 6h16M4 12h16M4 18h16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" /></svg></button>
        <AdvertisingAccountPicker v-if="showAdvertisingAccount" :campaign="route.path === '/campaigns'" />
        <span v-if="isAccount && !isOverview && user.me && user.subscriptionUnopened" class="account-header-status">未开通套餐</span>
        <NotificationCenter v-if="businessWriteRole && user.me" :key="user.inboxScope" :scope="user.inboxScope" />
        <UserMenu />
      </div>
      </div>
    </header>
    <div v-if="user.demoMode" class="demo-watermark">演示数据</div>
    <main class="main">
      <div v-if="showAdvertisingAccount && !advertisingAccounts.ready" class="account-context-loading" role="status">
        <template v-if="advertisingAccounts.error">{{ advertisingAccounts.error }} <el-button text type="primary" @click="advertisingAccounts.load">重试</el-button></template>
        <template v-else>正在加载广告账户…</template>
      </div>
      <router-view v-else />
    </main>
    <AppFooter v-if="route.path === '/campaigns' || !isReference" />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute } from "vue-router";
import UserMenu from "./UserMenu.vue";
import NotificationCenter from "./NotificationCenter.vue";
import AdvertisingAccountPicker from '@/components/AdvertisingAccountPicker.vue';
import { useAdvertisingAccountsStore } from '@/stores/advertisingAccounts';
import { useUserStore } from "@/stores/user";
import "@/pages/campaigns/campaign-ui.css";
import AppFooter from "@/components/AppFooter.vue";
import "@/pages/campaigns/reference/reference.css";

const user = useUserStore();
const businessWriteRole = computed(() => user.me?.memberRole === 'OWNER');
const route = useRoute();
const advertisingAccounts = useAdvertisingAccountsStore();
const showAdvertisingAccount = computed(() => ['/campaigns', '/creatives'].includes(route.path));
watch([showAdvertisingAccount, () => advertisingAccounts.preferenceKey], ([visible]) => { if (visible) void advertisingAccounts.load(); }, { immediate: true });
const isCreate = computed(() => route.path === "/campaigns/create");
const isAsset = computed(() => route.path === "/creatives");
const isAccount = computed(() => route.path === "/accounts" || route.path.startsWith("/subscription"));
const isOverview = computed(() => route.path === '/accounts' && (!route.query.tab || route.query.tab === 'workspace'));
const isReference = computed(() => isCreate.value || isAsset.value || isAccount.value || route.path.startsWith('/campaigns/') || route.path.startsWith('/authorization') || route.path === '/oauth/callback' || route.path === '/analytics');
// Navigation styling is shared independently of each page’s content layout.
const usesReferenceHeader = computed(() => isReference.value || route.path.startsWith("/campaigns"));
const navOpen = ref(false);
watch(() => route.fullPath, () => { navOpen.value = false; });
const active = computed(() => {
  if (route.path.startsWith("/creatives")) return "/creatives";
  if (route.path.startsWith("/analytics")) return "/campaigns";
  if (route.path.startsWith("/accounts") || route.path.startsWith("/subscription") || route.path.startsWith("/authorization") || route.path === "/oauth/callback") return "/accounts";
  return "/campaigns";
});

</script>

<style scoped>
.app-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}
.campaign-shell { background: #f7f7ff; --el-color-primary: #575cf6; }
.campaign-shell > .app-footer { margin-top: 48px; }
.campaign-shell .main { padding: 20px 24px 40px; }
@media (max-width: 950px) {
  .campaign-shell .main { padding: 16px 12px 28px; }
}
/* Keep the campaign filters clear even while the bell panel temporarily hides the reminder. */
.campaign-shell .campaign-list-topbar:has(.has-quiet-risk) ~ .main { padding-top: 40px; }
.topbar {
  position: sticky;
  top: 0;
  z-index: 100;
  flex-shrink: 0;
  height: 64px;
  background: #fff;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 20px;
  border-bottom: 1px solid #eef0f6;
}
.left {
  display: flex;
  align-items: center;
  gap: 16px;
}
.brand {
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
  font-weight: 800;
  font-size: 22px;
  color: var(--color-primary);
}
.topbar .brand:focus:not(:focus-visible),
.topbar .brand:focus-visible { outline: none; }
.topbar .brand:focus-visible .brand-name {
  text-decoration: underline;
  text-decoration-thickness: 2px;
  text-underline-offset: .22em;
}
.right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.campaign-list-topbar :deep(.user-menu-name) { max-width: 96px; }
.account-context-loading { padding: 40px 24px; text-align: center; color: #7c7f99; font-size: 14px; }
.main {
  flex: 1;
  padding: 20px 24px 40px;
}
:deep(.el-menu) {
  border-bottom: none;
}
.topbar-inner { display: contents; }
:is(.create-shell, .asset-shell, .account-shell) { font-family: system-ui, -apple-system, "Segoe UI", Roboto, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Helvetica Neue", Arial, sans-serif; }
.reference-header .topbar { height: 60px; padding: 0; box-sizing: border-box; font-family: system-ui, -apple-system, "Segoe UI", Roboto, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Helvetica Neue", Arial, sans-serif; }
.reference-header .left { flex: 1; }
.reference-header .topbar-inner { box-sizing: border-box; position: relative; display: flex; align-items: center; width: 100%; max-width: none; height: 100%; margin: auto; padding: 0 24px; }
.reference-header .brand { display: flex; align-items: center; white-space: nowrap; gap: 8px; font-size: 17px; font-weight: 600; letter-spacing: -.025em; color: #1a1b2e; }
.brand img { display: block; flex-shrink: 0; }
.reference-header :deep(.el-menu) { position: absolute; left: 50%; transform: translateX(-50%); height: auto; background: transparent; --el-menu-bg-color: transparent; --el-menu-horizontal-height: 31px; --el-menu-active-color: #575cf6; --el-menu-hover-bg-color: #f7f8fe; gap: 4px; }
.reference-header :deep(.el-menu-item) { height: 31px; padding: 8px 12px; font-size: 15px; font-weight: 500; line-height: 1; border-bottom: 0; border-radius: 8px; color: #2b2e45; }
.reference-header :deep(.el-menu-item.is-active) { color: #4348db; font-weight: 500; background: transparent; }
@media (min-width: 1024px) {
  .account-shell :deep(.el-menu-item.is-active::after) { content: ''; position: absolute; height: 3px; bottom: -15px; inset-inline: 12px; border-radius: 3px 3px 0 0; background: var(--color-primary); }
}
.reference-header .right { gap: 12px; font-size: 12px; }
.account-header-status { color: var(--color-muted); white-space: nowrap; font-size: 12px; max-width: 11em; overflow: hidden; text-overflow: ellipsis; }
@media (max-width: 640px) { .account-header-status { display: none; } }
.reference-header .right :deep(.el-button.is-circle) { width: 36px; height: 36px; border: 0; background: transparent; color: #7c7f99; font-size: 21px; }
:is(.create-shell, .asset-shell, .account-shell, .reference-content) .main { padding: 0; }
@media (max-width: 950px) {
  :is(.create-shell, .asset-shell, .account-shell) .main { padding: 0; }
}

:is(.asset-shell, .account-shell) .main { display: flex; flex-direction: column; }
.app-shell:has(> .main > .plan-workspace--view) { height: 100dvh; min-height: 0; }
.app-shell:has(> .main > .plan-workspace--view) > .main {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.reference-header .topbar { z-index: 40; background: rgba(255,255,255,.9); backdrop-filter: blur(12px); }
:is(.asset-shell, .account-shell) .main > * { flex: 1; }
.nav-toggle { display: none; }
@media (max-width: 1199px) {
  .reference-header .campaign-list-topbar .nav-toggle { display: grid; place-items: center; padding: 0; border: 0; background: transparent; width: 36px; height: 36px; color: #7c7f99; cursor: pointer; }
  .campaign-list-topbar .nav-toggle svg { width: 20px; height: 20px; }
  .reference-header .campaign-list-topbar :deep(.el-menu) { display: none; position: absolute; left: 0; top: 60px; transform: none; width: 100%; height: auto; padding: 12px 24px; box-sizing: border-box; background: #fff; border-bottom: 1px solid #e6e8f2; z-index: 1; }
  .reference-header .campaign-list-topbar :deep(.el-menu.mobile-menu-open) { display: flex; flex-direction: column; align-items: stretch; }
  .reference-header .campaign-list-topbar :deep(.el-menu-item) { justify-content: flex-start; width: 100%; }
}
@media (max-width: 1023px) {
  .reference-header .topbar { height: 60px; min-height: 60px; padding: 0; }
  .reference-header .topbar-inner { padding: 0 24px; flex-wrap: nowrap; }
  .reference-header .left { display: flex; }
  .reference-header .nav-toggle { display: grid; place-items: center; padding: 0; border: 0; background: transparent; width: 36px; height: 36px; color: #7c7f99; cursor: pointer; }
  .nav-toggle svg { width: 20px; height: 20px; }
  .reference-header :deep(.el-menu) { display: none; position: absolute; left: 0; top: 60px; transform: none; width: 100%; height: auto; padding: 12px 24px; box-sizing: border-box; background: #fff; border-bottom: 1px solid #e6e8f2; z-index: 1; }
  .reference-header :deep(.el-menu.mobile-menu-open) { display: flex; flex-direction: column; align-items: stretch; }
  .reference-header :deep(.el-menu-item) { justify-content: flex-start; width: 100%; }
}
@media (max-width: 639px) { .reference-header .right { gap: 4px; } }
@media (max-width: 639px) {
  .subscription-header .topbar-inner { padding: 0 12px; }
  .subscription-header :deep(.user-menu-name), .subscription-header :deep(.um-caret) { display: none; }
  .reference-header .campaign-list-topbar .topbar-inner { padding: 0 12px; }
  .reference-header .campaign-list-topbar :deep(.user-menu-name) { display: none; }
  .reference-header .campaign-list-topbar :deep(.user-menu-trigger) { padding-right: 4px; }
}
@media (max-width: 374px) {
  .reference-header .campaign-list-topbar .brand-name { display: none; }
}
@media (min-width: 1024px) {
  .subscription-header .topbar { height: 76px; }
  .subscription-header :deep(.el-menu-item) { font-size: 14px; font-weight: 600; }
  .subscription-header :deep(.el-menu-item.is-active::after) { bottom: -23px; }
  .account-reference-header .topbar:not(.overview-topbar) { height: 72px; }
  .account-reference-header :deep(.el-menu) { gap: 10px; }
  .account-reference-header :deep(.el-menu-item) { font-weight: 600; }
  .account-reference-header .topbar:not(.overview-topbar) :deep(.el-menu-item.is-active::after) { bottom: -21px; }
}
</style>
