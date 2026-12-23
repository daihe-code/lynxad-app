import { computed, ref, watch, type Ref } from 'vue';
import type { InboxMessage } from './inboxApi';
import { inboxReminder } from './inboxPresentation';

export function useInboxReminders(inbox: Ref<InboxMessage[]>, panelOpen: Ref<boolean>, scope: string) {
  const queue = ref<string[]>([]);
  const collapsed = ref('');
  const hidden = ref(document.hidden);
  const key = 'lynx.inbox.reminders:' + scope;
  const seen = new Set<string>();
  let initial = true;

  // Keep only IDs, not message content. Restore pending risks, never dismissed cards.
  const dismissed = new Set<string>();
  const pinned = new Set<string>();
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) || '{}');
    if (Array.isArray(saved.dismissed)) saved.dismissed.forEach((id: string) => dismissed.add(id));
    if (Array.isArray(saved.pinned)) saved.pinned.forEach((id: string) => pinned.add(id));
    if (pinned.has(saved.collapsed)) collapsed.value = saved.collapsed;
  } catch { /* Storage is optional. */ }

  function dismiss(id: string) {
    queue.value = queue.value.filter(value => value !== id);
    dismissed.add(id);
  }

  // Only successful list snapshots reach this watcher. Seed history without replaying a backlog.
  watch(() => inbox.value.filter(item => item.unread), messages => {
    const unread = new Set(messages.map(item => item.id));
    const next = queue.value.filter(id => unread.has(id));
    const recent = Date.now() - 60_000;
    for (const item of messages) {
      if (seen.has(item.id) || dismissed.has(item.id)) continue;
      if (!initial || pinned.has(item.id) || Date.parse(item.sentAt) >= recent) next.push(item.id);
    }
    for (const item of inbox.value) seen.add(item.id);
    initial = false;
    queue.value = next;
  });

  const queued = computed(() => {
    if (!queue.value.length) return [];
    const byId = new Map(inbox.value.map(item => [item.id, item]));
    return queue.value.flatMap(id => {
      const item = byId.get(id);
      return item?.unread ? [{ item, reminder: inboxReminder(item) }] : [];
    });
  });
  const risks = computed(() => queued.value.filter(entry => entry.reminder.duration === null));
  watch([queue, collapsed], () => {
    const ids = risks.value.map(entry => entry.item.id);
    try {
      sessionStorage.setItem(key, JSON.stringify({
        dismissed: [...dismissed].slice(-100), pinned: ids, collapsed: collapsed.value,
      }));
    } catch { /* In-memory only. */ }
  });
  const timed = computed(() => queued.value.find(entry => entry.reminder.duration !== null));
  const cards = computed(() => panelOpen.value || hidden.value ? [] : [
    ...risks.value.slice(0, 1), ...(timed.value ? [timed.value] : []),
  ]);

  // Watch identity, not the refreshed object. Polling must never extend a card's lifetime.
  watch(() => panelOpen.value || hidden.value ? undefined : timed.value?.item.id, (id, _, cleanup) => {
    const duration = timed.value?.reminder.duration;
    if (!id || !duration) return;
    const timer = window.setTimeout(() => dismiss(id), duration);
    cleanup(() => window.clearTimeout(timer));
  });

  function nextRisk(id: string) {
    queue.value = [...queue.value.filter(value => value !== id), id];
    collapsed.value = '';
  }
  return { cards, risks, collapsed, hidden, dismiss, nextRisk };
}
