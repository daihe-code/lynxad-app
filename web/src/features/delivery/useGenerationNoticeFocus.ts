import { computed, shallowRef, watch } from 'vue';
import { useRoute } from 'vue-router';
import { listInbox, type InboxMessage } from '@/features/tenant/inboxApi';
import { generationNotice } from '@/features/tenant/inboxGeneration';
import type { CreationState } from './creationApi';
import { generationNoticeTarget } from './generationNoticeTarget';

/** Inbox links can locate a result without rendering another notice on the material page. */
export function useGenerationNoticeFocus(state: () => CreationState,
  focus: (target: NonNullable<ReturnType<typeof generationNoticeTarget>>) => void) {
  const route = useRoute();
  const message = shallowRef<InboxMessage>();
  const noticeId = computed(() => typeof route.query.notice === 'string' ? route.query.notice : '');
  const target = computed(() => message.value ? generationNoticeTarget(state(), message.value) : null);

  watch([noticeId, () => state().planId], async ([id], _previous, onCleanup) => {
    message.value = undefined;
    if (!id) return;
    let active = true;
    onCleanup(() => { active = false; });
    try {
      const messages = await listInbox(true);
      if (active) message.value = messages.find(item => item.id === id && generationNotice(item));
    } catch {
      // Keep the material page usable without a banner or retry button.
    }
  }, { immediate: true });

  watch([() => message.value?.id, () => target.value?.materialId, () => target.value?.productId,
    () => target.value?.type], () => { if (target.value) focus(target.value); });
}
