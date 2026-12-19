<template>
  <AccountShell active="billing" class="subscription-reference-shell" title="订阅与积分" description="管理套餐订阅，查看积分使用、账单与发票。">
    <template #head-actions>
      <nav class="subscription-page-links" aria-label="订阅页快捷入口">
        <button class="obtn" type="button" @click="billingRules=true">查看计费规则 ↗</button>
      </nav>
    </template>
    <SubscriptionBilling :key="[user.me?.tenantId,user.me?.memberRole].join(':')" v-model:billing-rules="billingRules" />
  </AccountShell>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import AccountShell from "@/pages/accounts/AccountShell.vue";
import { useUserStore } from "@/stores/user";
import SubscriptionBilling from "./SubscriptionBilling.vue";
const user = useUserStore();
const billingRules = ref(false);
</script>

<style scoped>
.subscription-page-links { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 16px; }
.subscription-page-links .obtn { border-color: var(--av4-line); }
.subscription-reference-shell :deep(.acct-head) { margin-bottom: 18px; }
.subscription-reference-shell :deep(.acct-head__h) { font-size: 28px; line-height: 1.35; }
.subscription-reference-shell :deep(.acct-head__d) { margin-top: 6px; font-size: 14px; }
@media (min-width: 1024px) {
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-side) { width: clamp(162px,11.6vw,190px); padding: 27px 14px 36px; }
  .subscription-reference-shell :deep(.acct-menu__i) { min-height: 38px; }
  .subscription-reference-shell :deep(.acct-main) { padding: 32px 0 54px; }
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-wrap) { max-width: 1560px; padding-inline: clamp(28px,2.55vw,44px); }
}
</style>
