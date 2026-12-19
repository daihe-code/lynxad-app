<template>
  <section class="result">
    <div class="preview" :class="{ square: result.type === 'IMAGE' }">
      <template v-if="result.type === 'VIDEO' && result.previewUrl && !unavailable">
        <video controlslist="nodownload" @contextmenu.prevent ref="player" :src="playbackUrl" :poster="result.posterUrl" :class="{ poster: result.posterUrl && !playing }"
          :controls="playing" playsinline :preload="result.posterUrl ? 'none' : 'metadata'" @ended="playing = false" @error="unavailable = true" />
        <button v-if="!playing" type="button" aria-label="播放新视频" @click="play"><ReferenceIcon name="play" /></button>
        <span v-if="duration && !playing" class="time">{{ duration }}</span>
      </template>
      <img v-else-if="cover && !coverFailed" :src="cover" :alt="result.title" @error="coverFailed = true" />
      <span v-else>暂无预览</span>
      <span v-if="unavailable" class="unavailable">播放暂不可用</span>
    </div>
    <div class="summary">
      <span class="badge">生成完成</span>
      <strong :title="title">{{ title }}</strong>
      <p>{{ additionMetadata(result) }}</p>
      <span class="badge ai">智能生成</span>
      <div class="cost">{{ billing.label }}</div>
      <p v-if="billing.detail">{{ billing.detail }}</p>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { additionBilling, additionMetadata, type AdditionProgress } from '@/features/delivery/materialAdditionProgress';
import ReferenceIcon from '../reference/ReferenceIcon.vue';

const props = defineProps<{ progress: Extract<AdditionProgress, { phase:'done' }> }>();
const result = computed(() => props.progress.result);
const title = computed(() => result.value.title || result.value.displayName || props.progress.name);
const billing = computed(() => additionBilling(props.progress.job));
const player = ref<HTMLVideoElement>();
// Polling refreshes signed URLs. Keep an in-progress playback on its original source.
const playing = ref(false), unavailable = ref(false), coverFailed = ref(false);
const activeSource = ref('');
const playbackUrl = computed(() => activeSource.value || result.value.previewUrl);
const cover = computed(() => result.value.posterUrl || result.value.imageUrls?.[0]);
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
@media (max-width: 575px) {
  .result { padding: 0; gap: 14px; grid-template-columns: 37% minmax(0,1fr); font-size: 13px; }
  .summary strong { font-size: 15px; }
}
</style>
