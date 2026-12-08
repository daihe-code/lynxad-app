<template>
  <AccountShell active="billing" title="订阅与套餐">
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
import { useUserStore } from "@/stores/user";
import SubscriptionBilling from "./SubscriptionBilling.vue";
const user = useUserStore();
const billingRules = ref(false);
</script>

<style scoped>
.subscription-page-links { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 14px; }
</style>
