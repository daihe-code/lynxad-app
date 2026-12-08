<template>
  <AccountShell active="billing" title="订阅与套餐">
    <template #head-actions>
      <nav class="subscription-page-links" aria-label="订阅页快捷入口">
        <a v-if="user.me?.memberRole === 'OWNER'" class="link-act" href="#subscription-bills">账单记录</a>
        <a class="obtn" href="#subscription-billing-rules">计费规则</a>
      </nav>
    </template>
    <SubscriptionBilling :key="user.me?.tenantId" />
  </AccountShell>
</template>

<script setup lang="ts">
import AccountShell from "@/pages/accounts/AccountShell.vue";
import { useUserStore } from "@/stores/user";
import SubscriptionBilling from "./SubscriptionBilling.vue";
const user = useUserStore();
</script>

<style scoped>
.subscription-page-links { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 14px; }
</style>
