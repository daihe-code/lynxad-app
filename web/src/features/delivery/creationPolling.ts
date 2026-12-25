import type { ApiRequestError } from '../../api/apiErrors.ts';
import { pollRecoveryDelay } from '../../api/readRetry.ts';
import type { CreationState } from './creationApi';
import { activeGenerationAddition } from './generationSelection.ts';
import { displayMedia } from './materialProcessing.ts';

export function generationInProgress(state: CreationState) {
  return !!activeGenerationAddition(state)
    || ['QUEUED','RUNNING','REVISING','SUBMITTING','UNCERTAIN','IMPORTING'].includes(state.generationStatus);
}

export function creationPollDelay(state: CreationState) {
  if (state.generationResultStatus === 'UNCERTAIN') return 30000;
  if (generationInProgress(state) || ['QUEUED','SENDING','WAITING_MEDIA'].includes(state.publishStatus)
      || (state.titleGeneration && ['SENDING','PROCESSING'].includes(state.titleGeneration.status))
      || displayMedia(state).some(m => m.status === 'PROCESSING'
        || (['REVIEW','REGISTRATION','VALIDATION'].includes(m.processing?.stage ?? '')
          && !['REJECTED','FAILED','MANUAL_REVIEW'].includes(m.processing?.reviewStatus ?? '')
          && m.status !== 'FAILED'))) return 2500;
  return 15000;
}

// Only the GET for the current draft can be repeated. A concurrent import
// may advance its revision while the server is reading the draft.
export function creationReadBackoff(failure: ApiRequestError, failures: number) {
  if (failure.kind === 'CONFLICT' || failure.kind === 'UNKNOWN' || failure.kind === 'UNCERTAIN') {
    if ((failure.retryAfterMs ?? 0) > 300000) return;
    return Math.max(failure.retryAfterMs ?? 0, failures === 1 ? 3000 : failures === 2 ? 15000 : 60000);
  }
  return pollRecoveryDelay(failure, failures);
}
