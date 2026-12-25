import assert from 'node:assert/strict';
import test from 'node:test';
import { nextTick, ref } from 'vue';
import { usePreviewUrl } from '../src/features/delivery/usePreviewUrl.ts';

test('仅签名续期不打断预览，换素材、换版本或撤下文件立即更新', async () => {
  const scope = ref('carousel:5');
  const source = ref('/a.jpg?version=1&OSSAccessKeyId=k&Expires=1&Signature=a');
  const { url } = usePreviewUrl(() => scope.value, () => source.value);
  const first = url.value;
  source.value = '/a.jpg?version=1&OSSAccessKeyId=k&Expires=2&Signature=b';
  await nextTick();
  assert.equal(url.value, first);
  scope.value = 'other:0';
  await nextTick();
  assert.equal(url.value, source.value);
  source.value = '/a.jpg?version=2&Signature=c';
  await nextTick();
  assert.equal(url.value, source.value);
  source.value = undefined;
  await nextTick();
  assert.equal(url.value, '');
});

test('本地媒体同路径不同文件可切换，加载失败后接受新签名', async () => {
  const media = '/api/v1/creative/media?token=shop%7C';
  const source = ref(media + 'a%7C100.abc');
  const { url, retryWithLatest } = usePreviewUrl(() => 'card', () => source.value);
  source.value = media + 'a%7C200.def';
  await nextTick();
  assert.equal(url.value, media + 'a%7C100.abc');
  assert.equal(retryWithLatest(), true);
  assert.equal(url.value, source.value);
  assert.equal(retryWithLatest(), false);
  source.value = media + 'a%7C300.ghi';
  await nextTick();
  assert.equal(url.value, source.value);
  source.value = media + 'b%7C300.xyz';
  await nextTick();
  assert.equal(url.value, source.value);
});
