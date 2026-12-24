import { computed, ref, watch, type Ref } from 'vue';
import type { InboxMessage } from './inboxApi';
import { inboxDigest, inboxReminder, inboxTodo } from './inboxPresentation';

export function useInboxReminders(inbox: Ref<InboxMessage[]>, panelOpen: Ref<boolean>, scope: string, takeLogin: (scope: string) => boolean) {
  const queue = ref<string[]>([]);
  const collapsed = ref('');
  const hidden = ref(document.hidden);
  const key = 'lynx.inbox.reminders:' + scope;
  const seen = new Set<string>();
  const loginIds = new Set<string>();
  const unreadSummary = new Set<string>();
  let initial = true;
  let previousUnread: Set<string> | undefined;

  // Keep only IDs, not message content. Restore pending risks, never dismissed cards.
  const dismissed = new Set<string>();
  const pinned = new Set<string>();
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) || '{}');
    if (Array.isArray(saved.unread)) previousUnread = new Set(saved.unread);
    if (Array.isArray(saved.dismissed)) saved.dismissed.forEach((id: string) => dismissed.add(id));
    if (Array.isArray(saved.pinned)) saved.pinned.forEach((id: string) => pinned.add(id));
    if (pinned.has(saved.collapsed)) collapsed.value = saved.collapsed;
  } catch { /* Storage is optional. */ }

  function dismiss(ids: string[]) {
    const removed = new Set(ids);
    queue.value = queue.value.filter(value => !removed.has(value));
    for (const id of removed) {
      if (!unreadSummary.delete(id)) dismissed.add(id);
    }
  }

  // Only successful list snapshots reach this watcher. Seed history without replaying a backlog.
  watch(() => inbox.value.filter(item => item.unread || item.decision?.pending), messages => {
    const login = initial && takeLogin(scope);
    // Older snapshots only persisted pinned risks. Don't replay a downgraded pin as a new digest.
    const restoringPins = initial && !previousUnread && pinned.size > 0;
    const eligible = new Set(messages.filter(item => loginIds.has(item.id)
      ? inboxTodo(item) !== null : item.unread).map(item => item.id));
    const next = queue.value.filter(id => eligible.has(id));
    const recent = Date.now() - 60_000;
    for (const item of messages) {
      if (seen.has(item.id) || (!login && !item.unread)) continue;
      seen.add(item.id);
      // A former pinned risk (e.g. account authorization) may now be a timed reminder.
      if (initial && pinned.has(item.id) && inboxReminder(item).kind !== 'risk') {
        pinned.delete(item.id);
        if (collapsed.value === item.id) collapsed.value = '';
      }
      if (login) {
        const reminder = inboxReminder(item);
        if (reminder.kind !== 'risk') {
          // Reading a recommendation does not resolve its pending decision.
          if (inboxTodo(item, reminder)) {
            loginIds.add(item.id);
            next.push(item.id);
          }
          continue;
        }
      }
      if (!dismissed.has(item.id) && (login || !initial || inboxReminder(item).kind === 'risk' || Date.parse(item.sentAt) >= recent))
        next.push(item.id);
    }
    // A restored session can have a badge but no recent notifications. Show one
    // summary instead of replaying old cards. Actual alerts and login tasks win.
    if (initial && !next.length && !panelOpen.value) {
      const unread = messages.filter(item => item.unread);
      const unseen = unread.some(item => !dismissed.has(item.id) && (login || !previousUnread?.has(item.id)));
      if (unseen && (login || !restoringPins)) {
        for (const item of unread) {
          unreadSummary.add(item.id);
          next.push(item.id);
        }
      }
    }
    for (const item of inbox.value) seen.add(item.id);
    initial = false;
    queue.value = next;
  });
  watch(panelOpen, open => {
    if (open && unreadSummary.size) dismiss([...unreadSummary]);
  });

  const queued = computed(() => {
    if (!queue.value.length) return [];
    const byId = new Map(inbox.value.map(item => [item.id, item]));
    return queue.value.flatMap(id => {
      const item = byId.get(id);
      return item && (loginIds.has(id) ? inboxTodo(item) !== null : item.unread)
        ? [{ item, reminder: inboxReminder(item), ids: [id], summary: unreadSummary.has(id) }] : [];
    });
  });
  // Dismissed risks still count as unread, but must not reappear as individual alerts.
  const risks = computed(() => queued.value.filter(entry => !entry.summary && entry.reminder.duration === null));
  watch([queue, collapsed], () => {
    const ids = risks.value.map(entry => entry.item.id);
    try {
      sessionStorage.setItem(key, JSON.stringify({
        dismissed: [...dismissed].slice(-100), pinned: ids, collapsed: collapsed.value,
        unread: inbox.value.filter(item => item.unread).map(item => item.id),
      }));
    } catch { /* In-memory only. */ }
  });
  const timed = computed(() => {
    const messages = queued.value.filter(entry => entry.summary || entry.reminder.duration !== null);
    const first = messages[0];
    if (!first) return;
    if (first.summary) {
      const ids = messages.filter(entry => entry.summary).map(entry => entry.item.id);
      return { item: first.item, ids, reminder: {
        ...inboxDigest(ids.length, [], false), title: `你有 ${ids.length} 条未读消息`,
      } };
    }
    // Keep messages arriving during the login card in a separate, live batch.
    const login = loginIds.has(first.item.id);
    const batch = messages.filter(entry => loginIds.has(entry.item.id) === login);
    if (!login && batch.length === 1) return first;
    const todos = batch.map(({ item, reminder }) => inboxTodo(item, reminder)).filter(todo => todo !== null);
    return { item: first.item, reminder: inboxDigest(batch.length, todos, login), ids: batch.map(entry => entry.item.id) };
  });
  const cards = computed(() => panelOpen.value || hidden.value ? [] : [
    ...risks.value.slice(0, 1), ...(timed.value ? [timed.value] : []),
  ]);

  // Identical refreshes must not extend a card. A changed batch gets its own timer.
  watch(() => panelOpen.value || hidden.value ? undefined : JSON.stringify(timed.value?.ids), (key, _, cleanup) => {
    const card = timed.value;
    if (!key || !card?.reminder.duration) return;
    const timer = window.setTimeout(() => dismiss(card.ids), card.reminder.duration);
    cleanup(() => window.clearTimeout(timer));
  });

  function nextRisk(id: string) {
    queue.value = [...queue.value.filter(value => value !== id), id];
    collapsed.value = '';
  }
  return { cards, risks, collapsed, hidden, dismiss, nextRisk };
}
