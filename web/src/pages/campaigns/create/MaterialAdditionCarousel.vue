<template>
  <div class="gallery" role="group" aria-label="本次生成的图文"
    @keydown.left.prevent="move(-1)" @keydown.right.prevent="move(1)">
    <div class="frame">
      <template v-if="current && !broken.has(current)">
        <img class="backdrop" alt="" :src="current" />
        <img class="photo" :src="current" :alt="`图文第 ${index + 1} 张`" @contextmenu.prevent @error="broken.add(current)" />
      </template>
      <span v-else role="status">图片暂不可预览</span>
      <template v-if="images.length > 1">
        <button type="button" class="arrow previous" aria-label="上一张配图" @click="move(-1)"><ArrowLeftBold /></button>
        <button type="button" class="arrow next" aria-label="下一张配图" @click="move(1)"><ArrowRightBold /></button>
        <span class="counter" aria-live="polite">{{ index + 1 }} / {{ images.length }}</span>
      </template>
      <template v-if="material.previewUrl">
        <audio ref="audio" :src="audioSource || material.previewUrl" preload="none" controlslist="nodownload"
          @contextmenu.prevent @playing="playing = true" @pause="playing = false" @ended="playing = false" @error="playbackError" />
        <button type="button" class="listen" @click="toggleAudio">
          <ReferenceIcon v-if="playing" name="pause" /><FeedPreviewIcon v-else name="volume" />
          {{ playing ? '暂停音频' : audioFailed ? '重试音频' : '播放音频' }}
        </button>
      </template>
    </div>
    <div v-if="images.length > 1" ref="strip" class="thumbs">
      <button v-for="(url, i) in images" :key="i" type="button" :aria-current="i === index ? 'true' : undefined"
        :aria-label="`查看第 ${i + 1} 张配图`" @click="index = i">
        <img v-if="!broken.has(url)" :src="url" alt="" @contextmenu.prevent @error="broken.add(url)" />
        <span v-else>{{ i + 1 }}</span>
      </button>
    </div>
    <p v-if="audioFailed" role="alert">音频暂时无法播放，请稍后重试。</p>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { ArrowLeftBold, ArrowRightBold } from '@element-plus/icons-vue';
import type { CreationMaterial } from '@/features/delivery/creationApi';
import FeedPreviewIcon from './FeedPreviewIcon.vue';
import ReferenceIcon from '../reference/ReferenceIcon.vue';

const props = defineProps<{ material: CreationMaterial }>();
const images = computed(() => props.material.imageUrls || []);
const index = ref(0);
const current = computed(() => images.value[index.value] || props.material.posterUrl || '');
const broken = ref(new Set<string>());
const strip = ref<HTMLDivElement>();

function move(delta: number) {
  const count = images.value.length;
  if (count > 1) index.value = (index.value + delta + count) % count;
}
watch(() => images.value.length, count => { if (index.value >= count) index.value = 0; });
watch(index, () => {
  const row = strip.value;
  const thumb = row?.children[index.value];
  if (!row || !(thumb instanceof HTMLElement)) return;
  // Scroll only the thumbnails, never the dialog body or the underlying plan.
  row.scrollLeft = thumb.offsetLeft - (row.clientWidth - thumb.offsetWidth) / 2;
}, { flush: 'post' });

const audio = ref<HTMLAudioElement>();
const playing = ref(false), audioFailed = ref(false);
const audioSource = ref('');
function playbackError() {
  playing.value = false;
  audioFailed.value = true;
}
async function toggleAudio() {
  const media = audio.value;
  if (!media) return;
  if (!media.paused) { media.pause(); return; }
  // Polling renews signed URLs. Keep the playing track stable while browsing the pictures.
  if (!audioSource.value || audioFailed.value) audioSource.value = props.material.previewUrl || '';
  if (audioFailed.value) media.load();
  audioFailed.value = false;
  try { await media.play(); }
  catch (error) {
    if (media === audio.value && !(error instanceof DOMException && error.name === 'AbortError')) playbackError();
  }
}
onBeforeUnmount(() => audio.value?.pause());
</script>
<style scoped>
.gallery { min-width: 0; }
.frame { display: grid; place-items: center; position: relative; aspect-ratio: 222 / 181; background: #f1f1fa; border-radius: 9px; isolation: isolate; overflow: hidden; color: var(--muted); }
.frame img { position: absolute; inset: 0; width: 100%; height: 100%; z-index: -1; }
.backdrop { object-fit: cover; filter: blur(12px); opacity: .55; transform: scale(1.2); }
.photo { object-fit: contain; }
.frame button { position: absolute; display: flex; align-items: center; justify-content: center; background: #fffffff5; box-shadow: 0 1px 6px #20253926; }
.arrow { width: 26px; height: 26px; border-radius: 50%; color: var(--ink); }
.previous { left: 8px; }
.next { right: 8px; }
.arrow svg { width: 13px; }
.listen { top: 7px; right: 8px; border-radius: 14px; padding: 4px 9px; gap: 4px; font-size: 12px; font-weight: 600; color: #4736dd; }
.listen svg { width: 15px; height: 15px; }
.counter { position: absolute; bottom: 5px; border-radius: 12px; padding: 1px 8px; color: white; background: #151529aa; font-size: 12px; }
.thumbs { position: relative; display: flex; gap: 6px; margin: 6px 6px 0; padding-bottom: 2px; overflow-x: auto; scrollbar-width: thin; }
.thumbs button { flex: 0 0 calc((100% - 12px) / 3); height: 54px; border-radius: 7px; overflow: hidden; background: #f1f1fa; }
.thumbs img { display: block; width: 100%; height: 100%; object-fit: cover; }
.thumbs button[aria-current] { outline: 2px solid #5441ff; outline-offset: -2px; }
.gallery p { font-size: 12px; color: #bd1530; }
</style>
