import { ref } from 'vue';
import { creationFeedback, creationGet, type CreationState } from './creationApi';
import type { MaterialFeedback } from '../creative/creativeApi';
import type { RevisionSubmission } from './materialRevision';

export function useRevisionDialog() {
  const revisionSourceId = ref('');
  const revisionSubmission = ref<RevisionSubmission>();

  async function submitRevision(state: CreationState, sourceId: string, feedback: MaterialFeedback,
    accept: (next: CreationState) => void) {
    revisionSubmission.value = { sourceId, feedback, sending: true };
    revisionSourceId.value = sourceId;
    const submission = revisionSubmission.value;
    try {
      const next = await creationFeedback(state, sourceId, 'regenerate', feedback).catch(async error => {
        // A rejected HTTP response may arrive after reservation. Read once; never replay a paid POST.
        const current = await creationGet(state.planId).catch(() => undefined);
        const receipt = current?.materialRevision;
        if (!current || receipt?.sourceId !== sourceId || !receipt.requestId ||
            receipt.requestId === state.materialRevision?.requestId) throw error;
        return current;
      });
      submission.requestId = next.materialRevision?.requestId;
      // Install the server receipt before removing the optimistic state (no focus loss or old failure flash).
      accept(next);
    } catch (error) {
      if (revisionSubmission.value === submission) revisionSourceId.value = '';
      throw error;
    } finally {
      submission.sending = false;
    }
  }
  return { revisionSourceId, revisionSubmission, submitRevision };
}
