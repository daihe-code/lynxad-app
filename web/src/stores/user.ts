import { defineStore } from "pinia";
import { computed, onScopeDispose, ref, watch } from "vue";
import { initializeAccount, fetchMe, logoutApi, passwordLogin, smsLogin, welcomeStatus, acknowledgeWelcome, type CurrentUser } from "@/features/tenant/authApi";
import { loginLandingPath } from "@/features/identity/oauthApi";
import { workspaceUseAllowed } from "@/features/billing/workspaceAccess";
import { clearSession, sessionIdentity, sessionSignal, startSession } from "@/api/session";

export const useUserStore = defineStore("user", () => {
  const token = ref(sessionIdentity());
  const syncSession = () => { token.value = sessionIdentity(); };
  window.addEventListener("lynx:session-replaced", syncSession);
  onScopeDispose(() => window.removeEventListener("lynx:session-replaced", syncSession));
  window.addEventListener("lynx:session-expired", resetUser);
  onScopeDispose(() => window.removeEventListener("lynx:session-expired", resetUser));
  const onStorage = (event: StorageEvent) => {
    if (event.key === 'lynx.token' && event.newValue !== token.value) window.location.reload();
  };
  window.addEventListener('storage', onStorage);
  onScopeDispose(() => window.removeEventListener('storage', onStorage));
  const me = ref<CurrentUser | null>(null);
  const welcomeAcknowledged = ref<boolean | null>(null);
  const inboxScope = computed(() => JSON.stringify([me.value?.tenantId, me.value?.userId]));
  // Only an explicit login arms a digest. Navigation, reload and token rotation do not.
  let inboxLogin = "";
  function takeInboxLogin(scope: string) {
    if (!inboxLogin || scope !== inboxLogin || scope !== inboxScope.value) return false;
    inboxLogin = "";
    return true;
  }

  const isLoggedIn = computed(() => Boolean(token.value));
  const demoMode = computed(() => Boolean(me.value?.demoMode));
  const trialActive = computed(() => !!me.value?.trialActive);
  // Invalidate cached permissions at the boundary, including tabs left open overnight.
  const clock = ref(Date.now());
  const refreshClock = () => { clock.value = Date.now(); };
  watch(me, (current, _, cleanup) => {
    let timer: number;
    function schedule() {
      refreshClock();
      const ends = [current?.periodStart, current?.periodEnd, current?.qianchuanAccess?.expiresAt]
        .map(value => Date.parse(value || '')).filter(t => t > clock.value);
      if (ends.length) timer = window.setTimeout(schedule, Math.min(Math.min(...ends) - clock.value, 2_000_000_000));
    }
    schedule();
    cleanup(() => window.clearTimeout(timer));
  }, { flush: 'sync' });
  window.addEventListener('focus', refreshClock);
  onScopeDispose(() => window.removeEventListener('focus', refreshClock));
  const paidAccess = computed(() => workspaceUseAllowed(me.value, clock.value));
  const subscriptionExpired = computed(() => {
    const current = me.value;
    if (!current || paidAccess.value) return false;
    // Free authorization has its own EXPIRED state; it is not a lapsed subscription.
    if (current.qianchuanAccess?.status === 'SUBSCRIPTION_ENDED' || current.subscriptionStatus === 'EXPIRED') return true;
    return (current.subscriptionStatus === 'ACTIVE' || current.subscriptionStatus === 'PENDING_DOWNGRADE')
      && Date.parse(current.periodEnd || '') <= clock.value;
  });
  const subscriptionUnopened = computed(() => !paidAccess.value && !subscriptionExpired.value && !me.value?.subscriptionPlanCode);
  const authorizationAccess = computed(() => {
    const auth = me.value?.qianchuanAccess;
    return paidAccess.value || auth?.status === 'ELIGIBLE' ||
      (auth?.status === 'ACTIVE' && Date.parse(auth.expiresAt || '') > clock.value);
  });
  const authorizationHint = computed(() => {
    if (paidAccess.value) return '';
    const auth = me.value?.qianchuanAccess;
    if (auth?.status === 'ELIGIBLE') return '首次绑定千川账户后可免费查看 3 天，购买套餐后可投放和制作素材。';
    if (auth?.status === 'ACTIVE' && authorizationAccess.value) {
      const end = new Date(auth.expiresAt!).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false });
      return '千川免费查看至 ' + end + '（北京时间），购买套餐后可投放和制作素材。';
    }
    return auth?.status === 'EXPIRED' || auth?.status === 'ACTIVE'
      ? '3 天免费授权已到期，购买套餐后可继续使用千川授权。'
      : '请购买或续订套餐后使用千川授权。';
  });

  function persist(next: string) {
    startSession(next);
    token.value = next;
  }

  async function afterLogin(res: { token: string }) {
    welcomeAcknowledged.value = null;
    inboxLogin = "";
    persist(res.token);
    me.value = null;
    const current = await loadMe();
    if (current) inboxLogin = inboxScope.value;
    return current;
  }

  async function loginBySms(phone: string, code: string) {
    return afterLogin(await smsLogin(phone, code));
  }

  async function loginByPassword(phone: string, password: string) {
    return afterLogin(await passwordLogin(phone, password));
  }

  async function loadMe() {
    if (!token.value) {
      return null;
    }
    let current = await fetchMe();
    if (current.needOnboarding || !current.tenantId) {
      const initialized = await initializeAccount();
      persist(initialized.token);
      welcomeAcknowledged.value = null;
      current = await fetchMe();
      if (current.needOnboarding || !current.tenantId) throw new Error("账户初始化未完成，请重新登录");
    }
    me.value = current;
    return me.value;
  }

  async function entryPath() {
    if (!me.value) await loadMe();
    if (welcomeAcknowledged.value === null) await loadWelcome();
    if (!welcomeAcknowledged.value) return "/welcome";
    if (me.value?.memberRole === 'VIEWER') return '/campaigns';
    return loginLandingPath();
  }

  async function loadWelcome() {
    welcomeAcknowledged.value = (await welcomeStatus()).acknowledged;
  }

  async function logout() {
    const session = sessionSignal();
    try { if (token.value && token.value === sessionIdentity()) await logoutApi(); } catch { /* Still sign out locally. */ }
    if (session.aborted || token.value !== sessionIdentity()) return false;
    clearLocalSession();
    return true;
  }

  function clearLocalSession() {
    clearSession();
    resetUser();
  }

  function resetUser() {
    inboxLogin = "";
    welcomeAcknowledged.value = null;
    token.value = "";
    me.value = null;
  }

  return {
    inboxScope,
    takeInboxLogin,
    welcomeAcknowledged,
    loadWelcome,
    async finishWelcome() { welcomeAcknowledged.value = (await acknowledgeWelcome()).acknowledged; },
    entryPath,
    token,
    me,
    isLoggedIn,
    demoMode,
    trialActive,
    paidAccess,
    subscriptionExpired,
    subscriptionUnopened,
    authorizationAccess,
    authorizationHint,
    loginBySms,
    loginByPassword,
    loadMe,
    logout,
    clearLocalSession,
  };
});
