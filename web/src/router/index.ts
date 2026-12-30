import { createRouter, createWebHistory } from "vue-router";
import { useUserStore } from "@/stores/user";
import { requestFailure } from "@/api/apiErrors";
import { ElMessage } from 'element-plus';
import { hasUsableAweme, listAccounts } from "@/features/identity/oauthApi";
import { hasAdminToken, loadAdminMe, clearAdminSession } from '@/features/admin/adminApi';

const router = createRouter({
  history: createWebHistory(),
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition;
    if (to.path === '/campaigns' && from.path === '/campaigns') return false;
    // This hash selects a tab, not a scroll target.
    if (to.path === '/subscription' && to.hash === '#subscription-points') return { top: 0 };
    if (to.hash) {
      const top = to.path === "/" && (to.hash === "#features" || to.hash === "#industries")
        ? document.querySelector(".home-page > header")?.getBoundingClientRect().height
        : undefined;
      return { el: to.hash, top, behavior: "smooth" };
    }
    return { top: 0 };
  },
  routes: [
    { path: '/admin/login', component: () => import('@/pages/admin/Login.vue'), meta: { public: true } },
    {
      path: '/monitoring',
      redirect: ({ query }) => ({
        path: '/campaigns',
        query: typeof query.planId === 'string' && query.planId
          ? { plan: query.planId, tab: 'optimization-history' }
          : {},
      }),
    },
    { path: "/", component: () => import("@/pages/landing/Index.vue"), meta: { public: true } },
    { path: "/login", component: () => import("@/pages/login/Login.vue"), meta: { public: true } },
    { path: "/account-closure-progress", component: () => import("@/pages/accounts/AccountClosureProgress.vue"), meta: { public: true } },
    { path: "/account-access-appeal", component: () => import("@/pages/accounts/AccountAccessAppeal.vue"), meta: { public: true } },
    { path: "/team-termination-progress", component: () => import("@/pages/accounts/WorkspaceTerminationProgress.vue"), meta: { public: true } },
    { path: "/onboarding", redirect: "/welcome" },
    { path: "/welcome", component: () => import("@/pages/onboarding/Welcome.vue"), meta: { auth: true } },
    { path: "/legal/terms", component: () => import("@/pages/legal/Terms.vue"), meta: { public: true } },
    { path: "/legal/guide", component: () => import("@/pages/legal/ServiceGuide.vue"), meta: { public: true } },
    { path: "/legal/privacy", component: () => import("@/pages/legal/Privacy.vue"), meta: { public: true } },
    {
      path: "/campaigns",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [
        { path: "", component: () => import("@/pages/campaigns/List.vue") },
        { path: "create", component: () => import("@/pages/campaigns/Create.vue"), meta: { requireAweme: true } },
        { path: "manage/create", component: () => import("@/pages/campaigns/reference/PlanForm.vue"), meta: { requireAweme: true } },
        { path: ":id/analysis", component: () => import("@/pages/campaigns/reference/PlanAnalysis.vue") },
        { path: ":id/edit", component: () => import("@/pages/campaigns/PlanWorkspace.vue"), props: { mode: "edit" } },
        { path: ":id/transfer", component: () => import("@/pages/campaigns/PlanWorkspace.vue"), props: { mode: "transfer" } },
        { path: ":id/result", component: () => import("@/pages/campaigns/reference/PlanResult.vue") },
        { path: ":id/overview", component: () => import("@/pages/campaigns/reference/PlanOverview.vue") },
        { path: ":id", component: () => import("@/pages/campaigns/PlanWorkspace.vue"), props: { mode: "view" } },
      ],
    },
    {
      path: "/authorization",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [
        { path: "", component: () => import("@/pages/authorization/Authorization.vue") },
        { path: "authorizing", component: () => import("@/pages/authorization/Authorization.vue") },
      ],
    },
    {
      path: "/oauth",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [{ path: "callback", component: () => import("@/pages/authorization/Authorization.vue") }],
    },
    {
      path: "/creatives",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [{ path: "", component: () => import("@/pages/creatives/Index.vue") }],
    },
    {
      path: "/accounts",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [{ path: "", component: () => import("@/pages/accounts/Index.vue") }],
    },
    {
      path: "/subscription",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [
        { path: "", component: () => import("@/pages/subscription/Index.vue") },
        { path: 'alipay-checkout', name: 'alipay-checkout', component: () => import('@/pages/subscription/AlipayCheckout.vue') },
        { path: "payment-result", name: 'payment-result', component: () => import("@/pages/subscription/PaymentResult.vue") },
      ],
    },
    {
      path: "/analytics",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [{ path: "", component: () => import("@/pages/analytics/Index.vue") }],
    },
    {
      path: "/finance",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [{ path: "", component: () => import("@/pages/shell/ComingSoon.vue"), props: { title: "财务中心" } }],
    },
    {
      path: "/settings",
      component: () => import("@/layouts/AppLayout.vue"),
      meta: { auth: true },
      children: [{ path: "", component: () => import("@/pages/shell/ComingSoon.vue"), props: { title: "系统设置" } }],
    },
    {
      path: "/admin",
      component: () => import('@/pages/admin/Console.vue'),
      meta: { adminAuth: true },
    },
  ],
});

router.beforeEach(async (to) => {
  if (to.name === 'payment-result' && Object.keys(to.query).some(key => key !== 'order' && key !== 'kind')) {
    return { name: 'payment-result', query: { order: to.query.order, kind: to.query.kind }, replace: true };
  }
  if (to.meta.adminAuth || to.matched.some(r => r.meta.adminAuth)) {
    if (!hasAdminToken()) return '/admin/login';
    try { await loadAdminMe(); return true; }
    catch { clearAdminSession(); return '/admin/login'; }
  }
  const user = useUserStore();
  if (to.meta.public) {
    return true;
  }
  if (to.meta.auth || to.matched.some((r) => r.meta.auth)) {
    if (!user.isLoggedIn) {
      return { path: "/login", query: { redirect: to.fullPath } };
    }
    try {
      if (!user.me) await user.loadMe();
      if (user.welcomeAcknowledged === null) await user.loadWelcome();
    } catch (error) {
      // Session expiry owns its redirect. Never issue a second, unauthenticated logout.
      if (!user.isLoggedIn || requestFailure(error).kind === 'CANCELLED') return false;
      return "/login";
    }
    if (!user.welcomeAcknowledged && to.path !== '/welcome') return '/welcome';
    if (user.me?.memberRole === 'VIEWER') {
      if (to.meta.requireAweme || /\/(?:edit|transfer)$/.test(to.path)) return '/campaigns';
      if (!to.path.startsWith('/campaigns') && !['/accounts','/welcome'].includes(to.path)) return '/campaigns';
    }
    if (!user.paidAccess && to.path.startsWith('/campaigns') &&
        (to.meta.requireAweme || /\/(?:edit|transfer)\/?$/.test(to.path) ||
         to.query.tab === 'controls' || String(to.query.tab || '').startsWith('optimization'))) {
      ElMessage.warning('请先购买或续订套餐后使用此功能。');
      return '/campaigns';
    }
    if (to.meta.requireAweme) {
      try {
        if (!hasUsableAweme(await listAccounts())) {
          return { path: "/authorization", query: { redirect: to.fullPath } };
        }
      } catch (error) {
        if (!user.isLoggedIn || requestFailure(error).kind === 'CANCELLED') return false;
        throw error;
      }
    }
  }
  return true;
});

export default router;
