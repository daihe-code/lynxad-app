import type { InjectionKey, ShallowRef } from 'vue';
import type { InboxMessage } from './inboxApi';
import type { unreadAdditionResults } from './inboxGeneration';

export interface AdditionInbox {
  additionResults: ReturnType<typeof unreadAdditionResults>;
  visit: (item: InboxMessage) => Promise<void>;
}
export const additionInboxKey: InjectionKey<ShallowRef<AdditionInbox | null>> = Symbol('additionInbox');

export const INBOX_CHANGED = 'lynx:inbox-changed';

export function requestInboxRefresh() {
  window.dispatchEvent(new Event(INBOX_CHANGED));
}
