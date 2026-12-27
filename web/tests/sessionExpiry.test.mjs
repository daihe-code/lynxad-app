import test from 'node:test';
import assert from 'node:assert/strict';
import { requestFailure } from '../src/api/apiErrors.ts';
import { withReadRetry } from '../src/api/readRetry.ts';
import { clearSession, expireSession, requestLifetime, sessionIdentity, sessionSignal, startSession, takeExpiryNotice } from '../src/api/session.ts';

function storage() {
  const map = new Map();
  return {getItem: key => map.get(key) ?? null, setItem: (key,value) => map.set(key,value), removeItem: key => map.delete(key)};
}

function fixture(pathname = '/accounts') {
  const events = [];
  globalThis.window = new EventTarget();
  window.addEventListener('lynx:session-expired', () => events.push('reset'));
  globalThis.location = {pathname, replace: path => events.push(path)};
  for (const key of ['localStorage','sessionStorage']) {
    Object.defineProperty(globalThis,key,{value:storage(),configurable:true});
  }
  startSession('token');
  return events;
}

test('concurrent expiry stops retries, clears the session and schedules one notice',async () => {
  const events = fixture(), signal = sessionSignal();
  let calls = 0;
  const read = withReadRetry(async () => { calls++; throw {code:'ERR_NETWORK',config:{method:'GET'}}; },
    {method:'GET',url:'/api/v1/identity/oauth/accounts',signal});
  await Promise.resolve();
  for (let i=0;i<3;i++) expireSession(signal, () => events.push('toast'));
  await assert.rejects(read,{kind:'CANCELLED'});
  assert.equal(calls,1);
  assert.equal(sessionIdentity(),'');
  assert.ok(signal.aborted);
  assert.deepEqual(events,['reset','/login']);
  assert.equal(takeExpiryNotice(),true);
  assert.equal(takeExpiryNotice(),false);
});

test('a later sign-in accepts new requests and ignores stale expiry even if the token is reused',async () => {
  const events = fixture('/login'), previous = sessionSignal();
  clearSession();
  startSession('token');
  expireSession(previous, () => events.push('stale'));
  assert.equal(sessionIdentity(),'token');
  const current = sessionSignal();
  assert.equal(await withReadRetry(async () => 'ok',{signal:current}), 'ok');
  for (let i=0;i<2;i++) expireSession(current, () => events.push('toast'));
  assert.deepEqual(events,['reset','toast']);
  assert.equal(takeExpiryNotice(),false);
});

test('page handlers cannot duplicate an API notification or toast a cancelled request', () => {
  const messages = [], show = text => messages.push(text);
  const error = requestFailure({code:401});
  error.notifyOnce(show);
  requestFailure(error).notifyOnce(show);
  requestFailure({code:'ERR_CANCELED'}).notifyOnce(show);
  assert.deepEqual(messages,['登录已失效，请重新登录。']);
});

test('individual page cancellation does not stop sibling requests, session cancellation does', () => {
  fixture();
  const nativeAny = AbortSignal.any;
  try {
    for (const any of [nativeAny, undefined]) {
      AbortSignal.any = any;
      startSession('token');
      const caller = new AbortController();
      const first = requestLifetime(sessionSignal(),caller.signal);
      const second = requestLifetime(sessionSignal(),new AbortController().signal);
      caller.abort();
      assert.ok(first.signal.aborted);
      assert.ok(!second.signal.aborted);
      first.dispose?.();
      clearSession();
      assert.ok(second.signal.aborted);
      second.dispose?.();
    }
  } finally { AbortSignal.any = nativeAny; }
});
