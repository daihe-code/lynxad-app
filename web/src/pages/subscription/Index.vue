<template>
  <AccountShell active="billing" class="subscription-reference-shell" title="订阅与套餐"
    description="按素材用量、广告账户与协作人数，选择适合你的方案。">
    <template #sidebar-context="{ canSwitch, openSwitch }">
      <div class="subscription-sidebar-help">
        <span class="subscription-sidebar-help__mark"><AccountIcon name="sparkle" /></span>
        <p>小灵和你一起<br>把投放这件事做好</p>
        <a class="av4-link" :href="`mailto:${CONTACT_EMAIL}`">联系支持 ↗</a>
        <button v-if="canSwitch" class="av4-link" type="button" @click="openSwitch">切换个人或团队</button>
      </div>
    </template>
    <template #head-actions>
      <nav class="subscription-page-links" aria-label="订阅页快捷入口">
        <a v-if="user.me?.memberRole === 'OWNER'" class="link-act" href="#subscription-bills">账单记录</a>
        <button class="obtn" type="button" @click="billingRules=true">计费规则 ↗</button>
      </nav>
    </template>
    <SubscriptionBilling :key="user.me?.tenantId" v-model:billing-rules="billingRules" />
  </AccountShell>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import AccountShell from "@/pages/accounts/AccountShell.vue";
import AccountIcon from "@/pages/accounts/AccountIcon.vue";
import { CONTACT_EMAIL } from "@/features/notify/notifyApi";
import { useUserStore } from "@/stores/user";
import SubscriptionBilling from "./SubscriptionBilling.vue";
const user = useUserStore();
const billingRules = ref(false);
</script>

<style scoped>
.subscription-page-links { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 16px; }
.subscription-page-links .obtn { border-color: var(--av4-line); }
.subscription-reference-shell :deep(.acct-head) { margin-bottom: 18px; }
.subscription-reference-shell :deep(.acct-head__h) { font-size: 24px; line-height: 1.35; }
.subscription-reference-shell :deep(.acct-head__d) { margin-top: 6px; font-size: 12px; }
.subscription-reference-shell :deep(.mg-foot) {
  margin-top: 0; padding: 20px 0; background: #222135; border-color: transparent;
}
.subscription-reference-shell :deep(.mg-foot__in) { max-width: none; padding-inline: 32px; }
.subscription-reference-shell :deep(.mg-foot__a), .subscription-reference-shell :deep(.mg-foot__c) { color: #d6d2e2; font-size: 10px; }
.subscription-sidebar-help { display: grid; justify-items: start; gap: 7px; margin: 48px 8px 0; padding: 20px 8px 0; border-top: 1px solid var(--av4-line); }
.subscription-sidebar-help p { margin: 3px 0 0; font-size: 11px; line-height: 1.65; color: var(--av4-muted); }
.subscription-sidebar-help__mark { display: grid; place-items: center; width: 27px; height: 27px; border-radius: 7px; color: var(--av4-brand); background: var(--av4-soft); }
.subscription-sidebar-help__mark svg { width: 15px; height: 15px; }
.subscription-sidebar-help .av4-link { font-size: 11px; }
@media (min-width: 1024px) {
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-side) { width: clamp(162px,11.6vw,190px); padding: 27px 14px 36px; }
  .subscription-reference-shell :deep(.acct-menu__i) { min-height: 38px; }
  .subscription-reference-shell :deep(.acct-main) { padding: 32px 0 54px; }
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-wrap) { max-width: 1560px; padding-inline: clamp(28px,2.55vw,44px); }
}
@media (max-width: 1023px) {
  .subscription-sidebar-help { display: none; }
  .subscription-sidebar-help:has(button) { display: flex; justify-content: flex-end; margin: 0; padding: 6px 24px 10px; border: 0; }
  .subscription-sidebar-help:has(button) > :not(button) { display: none; }
}
</style>
