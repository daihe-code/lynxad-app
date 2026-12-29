<template>
  <AccountShell active="billing" class="subscription-reference-shell" title="订阅与积分" description="管理套餐订阅，查看积分使用、账单与发票。">
    <template #head-actions>
      <nav class="subscription-page-links" aria-label="订阅页快捷入口">
        <button v-if="billing?.showTopUp" class="av4-button av4-button--primary" type="button" @click="billing.topUp()">增购积分</button>
        <button v-else class="link-act" type="button" @click="billingRules=true">积分有效期与常见问题 ↗</button>
      </nav>
    </template>
    <SubscriptionBilling ref="billing" header-actions :key="[user.me?.tenantId,user.me?.memberRole].join(':')" v-model:billing-rules="billingRules" />
  </AccountShell>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import AccountShell from "@/pages/accounts/AccountShell.vue";
import { useUserStore } from "@/stores/user";
import SubscriptionBilling from "./SubscriptionBilling.vue";
const user = useUserStore();
const route = useRoute(), router = useRouter();
const billingRules = ref(false);
watch(() => route.hash, hash => { billingRules.value = hash === '#points-rules'; }, { immediate: true });
watch(billingRules, open => {
  if (!open && route.hash === '#points-rules') void router.replace({ query: route.query, hash: '' });
});
const billing = ref<InstanceType<typeof SubscriptionBilling>>();
</script>

<style scoped>
.subscription-page-links .link-act { font-size: 13px; color: var(--av4-brand); }
.subscription-reference-shell :deep(.acct-shell) {
  font: 14px/1.65 -apple-system, BlinkMacSystemFont, "PingFang SC", "Microsoft YaHei", sans-serif;
  color: var(--av4-ink);
}
:global(html:not(.dark) .subscription-reference-shell .acct-shell) {
  --av4-brand: #6656f6;
  --av4-line: #eceaf5;
  --av4-ink: #24253c;
  --av4-muted: #9290a8;
  --av4-soft: #f7f5ff;
  --av4-selected: #f1edff;
  background: #f7f7fd;
}
.subscription-reference-shell :deep(.acct-head) { margin-bottom: 24px; }
.subscription-reference-shell :deep(.acct-head__h) { font-size: 29px; line-height: 1.65; letter-spacing: -.6px; }
.subscription-reference-shell :deep(.acct-head__d) { margin-top: 5px; font-size: 14px; }
.subscription-reference-shell :deep(.subscription-aside-help) { margin: 75px 12px 0; font-size: 12px; color: var(--av4-muted); line-height: 1.9; }
.subscription-reference-shell :deep(.subscription-aside-help span) { display: block; font-size: 28px; color: var(--av4-brand); }
@media (min-width: 1024px) {
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-side) { width: 224px; padding: 32px 16px; }
  .subscription-reference-shell :deep(.acct-side__brand) { padding: 0 10px 30px; margin: 0; }
  .subscription-reference-shell :deep(.acct-side__ic) { width: 40px; height: 40px; }
  .subscription-reference-shell :deep(.acct-side__t) { font-size: 17px; }
  .subscription-reference-shell :deep(.acct-menu) { gap: 8px; }
  .subscription-reference-shell :deep(.acct-menu__i) { min-height: 49px; gap: 14px; padding: 13px 16px; font-size: 14px; }
  .subscription-reference-shell :deep(.account-v4__service) { margin: 60px 10px 0; padding: 20px 0 0; border-top: 1px solid var(--av4-line); }
  .subscription-reference-shell :deep(.acct-main) { padding: 38px 0 48px; }
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-wrap) { max-width: 1580px; padding-inline: 44px; }
}
@media (min-width: 1800px) {
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-wrap) { padding-inline: 58px; }
}
@media (min-width: 1024px) and (max-width: 1450px) {
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-side) { width: 210px; }
  .subscription-reference-shell.acct--billing.account-v4 :deep(.acct-wrap) { padding-inline: 28px; }
  .subscription-reference-shell :deep(.acct-main) { padding-top: 32px; }
}
@media (max-width: 1023px) {
  .subscription-reference-shell :deep(.subscription-aside-help) { display: none; }
  .subscription-reference-shell :deep(.acct-head__h) { font-size: 23px; }
}
@media (max-width: 720px) {
  .subscription-reference-shell.account-v4 :deep(.acct-shell) { flex-direction: row; }
  .subscription-reference-shell.account-v4 :deep(.acct-side) { width: 64px; flex: none; padding: 25px 7px; }
  .subscription-reference-shell :deep(.acct-side__brand) { display: flex; padding: 0 4px 25px; margin: 0; gap: 0; }
  .subscription-reference-shell :deep(.acct-side__ic) { width: 38px; height: 38px; }
  .subscription-reference-shell :deep(.acct-side__t) { display: none; }
  .subscription-reference-shell :deep(.acct-menu) { display: flex; flex-direction: column; gap: 8px; padding: 0; }
  .subscription-reference-shell :deep(.acct-menu__i) { justify-content: center; min-height: 46px; padding: 11px; }
  .subscription-reference-shell :deep(.acct-menu__i span) { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
  .subscription-reference-shell :deep(.acct-menu__i svg) { width: 19px; height: 19px; }
  .subscription-reference-shell :deep(.acct-main) { min-width: 0; flex: 1; }
  .subscription-reference-shell :deep(.acct-head) { display: grid; grid-template-columns: minmax(0,1fr) auto; gap: 5px; align-items: start; }
  .subscription-reference-shell :deep(.acct-head__d) { font-size: 12px; }
  .subscription-page-links .link-act { font-size: 11px; }
}
</style>
