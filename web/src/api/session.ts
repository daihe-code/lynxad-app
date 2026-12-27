// Requests share one cancellation boundary per sign-in, including retry delays.
let requests = new AbortController();
const noticeKey = 'lynx.session-expired';

export function sessionIdentity(): string {
  try { return localStorage.getItem('lynx.token') || ''; } catch { return ''; }
}

export function sessionSignal() { return requests.signal; }

/** Keep page-level cancellation as well as sign-out on browsers without AbortSignal.any. */
export function requestLifetime(session?: AbortSignal, caller?: AbortSignal): { signal?: AbortSignal; dispose?: () => void } {
  if (!session || !caller) return { signal: session ?? caller };
  if (typeof AbortSignal.any === 'function') return { signal: AbortSignal.any([session, caller]) };
  const controller = new AbortController();
  const cancel = () => controller.abort();
  if (session.aborted || caller.aborted) cancel();
  else {
    session.addEventListener('abort', cancel);
    caller.addEventListener('abort', cancel);
  }
  return { signal: controller.signal, dispose() {
    session.removeEventListener('abort', cancel);
    caller.removeEventListener('abort', cancel);
  } };
}

export function startSession(token: string) {
  localStorage.setItem('lynx.token', token);
  const previous = requests;
  requests = new AbortController();
  previous.abort();
}

export function clearSession() {
  requests.abort();
  try { localStorage.removeItem('lynx.token'); } catch { /* Browser storage may be disabled. */ }
}

/** Only the first failed request from the current session owns the redirect. */
export function expireSession(signal: AbortSignal, notifyHere: () => void) {
  if (signal !== requests.signal || signal.aborted) return;
  clearSession();
  window.dispatchEvent(new Event('lynx:session-expired'));
  if (location.pathname === '/login') return notifyHere();
  // A full navigation shuts down page pollers. Show the notice on the destination, not both pages.
  try { sessionStorage.setItem(noticeKey, '1'); } catch { notifyHere(); }
  location.replace('/login');
}

export function takeExpiryNotice(): boolean {
  try {
    if (sessionStorage.getItem(noticeKey) !== '1') return false;
    sessionStorage.removeItem(noticeKey);
    return !sessionIdentity();
  } catch { return false; }
}
