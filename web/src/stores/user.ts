import { defineStore } from "pinia";
import { computed, onScopeDispose, ref } from "vue";
import { initializeAccount, fetchMe, logoutApi, passwordLogin, smsLogin, welcomeStatus, acknowledgeWelcome, type CurrentUser } from "@/features/tenant/authApi";
import { loginLandingPath } from "@/features/identity/oauthApi";
import { workspaceUseAllowed } from "@/features/billing/workspaceAccess";

export const useUserStore = defineStore("user", () => {
  const token = ref(localStorage.getItem("lynx.token") || "");
  const syncSession = () => { token.value = localStorage.getItem("lynx.token") || ""; };
  window.addEventListener("lynx:session-replaced", syncSession);
  onScopeDispose(() => window.removeEventListener("lynx:session-replaced", syncSession));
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
  const paidAccess = computed(() => workspaceUseAllowed(me.value));

  function persist(next: string) {
    token.value = next;
    localStorage.setItem("lynx.token", next);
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

  async function loginBySms(phone: string, code: string, invite?: string) {
    return afterLogin(await smsLogin(phone, code, invite));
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
    if (me.value?.memberRole === 'FINANCE') return '/accounts?tab=workspace';
    if (me.value?.memberRole === 'VIEWER') return '/campaigns';
    return loginLandingPath();
  }

  async function loadWelcome() {
    welcomeAcknowledged.value = (await welcomeStatus()).acknowledged;
  }

  async function logout() {
    try { if (token.value) await logoutApi(); } catch { /* Local sign-out still completes when the service is unavailable. */ }
    clearLocalSession();
  }

  function clearLocalSession() {
    inboxLogin = "";
    welcomeAcknowledged.value = null;
    token.value = "";
    me.value = null;
    localStorage.removeItem("lynx.token");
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
    loginBySms,
    loginByPassword,
    loadMe,
    logout,
    clearLocalSession,
  };
});
