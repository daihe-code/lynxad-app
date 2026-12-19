<template>
  <section class="result" :class="{ 'image-result': isImage, 'carousel-result': isCarousel }">
    <MaterialAdditionCarousel v-if="isCarousel" :key="result.id" :material="result" />
    <div v-else class="preview" :class="{ square: isImage }">
      <template v-if="result.type === 'VIDEO' && result.previewUrl && !unavailable">
        <video controlslist="nodownload" @contextmenu.prevent ref="player" :src="playbackUrl" :poster="result.posterUrl" :class="{ poster: result.posterUrl && !playing }"
          :controls="playing" playsinline :preload="result.posterUrl ? 'none' : 'metadata'" @ended="playing = false" @error="unavailable = true" />
        <button v-if="!playing" type="button" aria-label="播放新视频" @click="play"><ReferenceIcon name="play" /></button>
        <span v-if="duration && !playing" class="time">{{ duration }}</span>
      </template>
      <template v-else-if="cover && !coverFailed">
        <img :src="cover" :alt="title" @error="coverFailed = true" @load="readImageSize" />
        <button v-if="isImage" type="button" class="zoom" @click="viewer?.showModal()"><ZoomIn />放大预览</button>
      </template>
      <span v-else>暂无预览</span>
      <span v-if="unavailable" class="unavailable">播放暂不可用</span>
    </div>
    <div class="summary">
      <span class="badge">生成完成</span>
      <strong :title="title">{{ title }}</strong>
      <p>{{ additionMetadata(result, imageSize) }}</p>
      <span class="badge ai">智能生成</span>
      <div v-if="isCarousel && result.text?.trim()" class="description">
        <b>图文描述</b>
        <p>{{ result.text.trim() }}</p>
      </div>
      <template v-if="result.type === 'VIDEO'">
        <div class="cost">{{ billing.label }}</div>
        <p v-if="billing.detail">{{ billing.detail }}</p>
      </template>
    </div>
    <dialog v-if="isImage" ref="viewer" class="image-viewer" aria-label="图片大图预览"
      @keydown.stop @click.self="viewer?.close()">
      <img :src="cover" :alt="title" />
      <button type="button" aria-label="关闭大图预览" @click="viewer?.close()"><ReferenceIcon name="close" /></button>
    </dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { ZoomIn } from '@element-plus/icons-vue';
import { additionBilling, additionMetadata, type AdditionProgress } from '@/features/delivery/materialAdditionProgress';
import ReferenceIcon from '../reference/ReferenceIcon.vue';
import MaterialAdditionCarousel from './MaterialAdditionCarousel.vue';

const props = defineProps<{ progress: Extract<AdditionProgress, { phase:'done' }> }>();
const result = computed(() => props.progress.result);
const title = computed(() => result.value.title || result.value.displayName || props.progress.name);
const billing = computed(() => additionBilling(props.progress.job));
const player = ref<HTMLVideoElement>();
// Polling refreshes signed URLs. Keep an in-progress playback on its original source.
const playing = ref(false), unavailable = ref(false), coverFailed = ref(false);
const activeSource = ref('');
const playbackUrl = computed(() => activeSource.value || result.value.previewUrl);
const isImage = computed(() => result.value.type === 'IMAGE');
const isCarousel = computed(() => result.value.type === 'CAROUSEL');
const viewer = ref<HTMLDialogElement>();
const imageSize = ref<{ width: number; height: number }>();
const cover = computed(() => isImage.value ? result.value.imageUrls?.[0] || result.value.posterUrl
  : result.value.posterUrl || result.value.imageUrls?.[0]);
function readImageSize(event: Event) {
  if (!isImage.value || !(event.currentTarget instanceof HTMLImageElement)) return;
  imageSize.value = { width: event.currentTarget.naturalWidth, height: event.currentTarget.naturalHeight };
}
const duration = computed(() => {
  const seconds = Math.round(result.value.durationSec || 0);
  return seconds > 0 ? [Math.floor(seconds / 60), seconds % 60].map(v => String(v).padStart(2, '0')).join(':') : '';
});
async function play() {
  if (!player.value) return;
  activeSource.value = result.value.previewUrl || '';
  try { await player.value.play(); playing.value = true; }
  catch { unavailable.value = true; }
}
</script>

<style scoped>
.result { display: grid; grid-template-columns: 136px minmax(0,1fr); align-items: center; gap: 32px; margin: 10px 0; padding-left: 50px; }
.preview { position: relative; width: 100%; aspect-ratio: 9/16; display: grid; place-items: center; color: var(--muted); background: #f1f1fa; border-radius: 9px; overflow: hidden; }
.preview img, .preview video { position: absolute; width: 100%; height: 100%; object-fit: contain; }
.preview video { background: #101124; }
.preview video.poster { object-fit: cover; }
.preview.square { aspect-ratio: 1; }
.preview button { position: absolute; display: grid; place-items: center; border-radius: 50%; width: 38px; height: 38px; color: white; border: 1px solid white; background: #12132f70; }
.preview svg { width: 20px; }
.time, .unavailable { position: absolute; right: 6px; bottom: 5px; font-size: 12px; color: white; padding: 2px 6px; background: #09091ac2; border-radius: 8px; }
.badge { display: inline-block; font-size: 12px; font-weight: 600; line-height: 22px; padding: 0 9px; border-radius: 12px; color: #0d7820; background: #d4f8da; }
.ai { color: #5034de; background: #eeebff; }
.summary strong { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow-wrap: anywhere; overflow: hidden; font-size: 18px; margin-top: 7px; }
.summary p { color: var(--muted); margin: 4px 0; }
.cost { margin-top: 12px; border-top: 1px solid #e5e4f6; padding-top: 12px; font-weight: 600; }
.image-result { padding: 0 6px; grid-template-columns: 222px minmax(0, 1fr); gap: 24px; align-items: start; margin: 12px 0; }
.image-result .summary { padding: 16px 0; border-bottom: 1px solid #e5e4f6; }
.image-result .summary p { font-size: 15px; margin: 6px 0; }
.preview .zoom { inset: auto 6px 5px auto; display: flex; gap: 5px; font-size: 13px; width: auto; height: auto; padding: 4px 9px; border: 0; border-radius: 16px; background: #111126b8; }
.preview .zoom svg { width: 16px; }
.image-viewer { position: fixed; inset: 0; margin: auto; padding: 0; border: 0; border-radius: 10px; }
.image-viewer::backdrop { background: #10102fcc; }
.image-viewer img { display: block; max-width: 92vw; max-height: 88dvh; object-fit: contain; }
.image-viewer button { position: absolute; top: 10px; right: 10px; border-radius: 50%; background: #10102fbf; padding: 6px; color: white; }
.image-viewer svg { width: 21px; }
.carousel-result { grid-template-columns: 222px minmax(0,1fr); padding: 0; align-items: start; margin: 12px 0; }
.carousel-result .summary { padding-top: 7px; }
.description { border-top: 1px solid #e5e4f6; padding-top: 10px; margin-top: 12px; }
.description p { font-size: 13px; line-height: 1.65; color: #44476a; white-space: pre-wrap; overflow-wrap: anywhere; }
@media (min-width: 576px) {
  .description p { max-height: 108px; overflow-y: auto; scrollbar-width: thin; }
}
@media (max-width: 575px) {
  .image-result .summary { padding-top: 0; }
  .image-result .summary p { font-size: 13px; }
  .preview .zoom { font-size: 12px; padding: 4px 6px; }
  .result { padding: 0; gap: 14px; grid-template-columns: 37% minmax(0,1fr); font-size: 13px; }
  .carousel-result { grid-template-columns: minmax(0, 1fr); gap: 6px; }
  .carousel-result .gallery { width: min(100%, 240px); justify-self: center; }
  .carousel-result .summary { padding-top: 0; }
  .carousel-result .summary strong { margin-top: 4px; }
  .description { margin-top: 8px; padding-top: 6px; }
  .summary strong { font-size: 15px; }
}
</style>
