import test from 'node:test';
import assert from 'node:assert/strict';
import { creationPollDelay, generationInProgress, creationReadBackoff } from '../src/features/delivery/creationPolling.ts';
import { canRequestPublish } from '../src/features/delivery/materialProcessing.ts';

const item = (id, status = 'READY') => ({ id, productId: 'sku', status });
const draft = {
  products: [{ qcProductId: 'sku' }], publishStatus: 'NONE', generationStatus: 'SUCCEEDED',
  materials: [item('video'), item('image'), item('carousel')],
};

test('an addition is polled even after the original batch succeeded', () => {
  const adding = { ...draft, generationAdditions: [{ status: 'RUNNING' }] };
  assert.equal(generationInProgress(adding), true);
  assert.equal(creationPollDelay(adding), 2500);
  const reviewing = { ...draft, heldMaterials: [{ ...item('second'), processing: { stage: 'REVIEW' } }] };
  assert.equal(creationPollDelay(reviewing), 2500);
  assert.equal(canRequestPublish(reviewing), false);
  const done = { ...draft, materials: [...draft.materials, item('second')] };
  assert.equal(generationInProgress(done), false);
  assert.equal(canRequestPublish(done), true);
  assert.equal(creationPollDelay(done), 15000);
  assert.equal(canRequestPublish({ ...draft, materials: [...draft.materials, item('second','FAILED')] }), false);
});

test('processing, title generation and publish preparation keep polling; uncertain submissions back off', () => {
  assert.equal(creationPollDelay({ ...draft, materials: [item('video','PROCESSING')] }), 2500);
  assert.equal(creationPollDelay({ ...draft, titleGeneration: { status: 'PROCESSING' } }), 2500);
  assert.equal(creationPollDelay({ ...draft, publishStatus: 'WAITING_MEDIA' }), 2500);
  assert.equal(creationPollDelay({ ...draft, generationResultStatus: 'UNCERTAIN' }), 30000);
});

test('draft GET recovers after conflicts and transient errors, respecting rate and access limits', () => {
  assert.equal(creationReadBackoff({ kind: 'CONFLICT' }, 1), 3000);
  assert.equal(creationReadBackoff({ kind: 'UNKNOWN' }, 2), 15000);
  assert.equal(creationReadBackoff({ kind: 'NETWORK' }, 5), 60000);
  assert.equal(creationReadBackoff({ kind: 'RATE_LIMIT', retryAfterMs: 90000 }, 1), 90000);
  for (const kind of ['LOGIN', 'PERMISSION', 'AUTHORIZATION', 'CANCELLED', 'VALIDATION']) {
    assert.equal(creationReadBackoff({ kind }, 1), undefined);
  }
});
