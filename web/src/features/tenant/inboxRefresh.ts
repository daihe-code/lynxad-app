export const INBOX_CHANGED = 'lynx:inbox-changed';
export const GENERATION_FINISHED = 'lynx:generation-finished';

export function requestInboxRefresh() {
  window.dispatchEvent(new Event(INBOX_CHANGED));
}
