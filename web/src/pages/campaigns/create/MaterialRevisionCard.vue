<template>
  <article class="version-card" :class="{ compact: !label, fresh: label === '新版本' }">
    <div v-if="label" class="badges">
      <span>{{ label }}</span><span v-if="label === '新版本'" class="ready">✓ 就绪</span>
    </div>
    <div class="summary">
      <button type="button" class="cover" :disabled="!canPreview" :aria-label="(label || '原素材') + '：' + previewLabel"
        @click="open">
        <img v-if="poster && !broken" :src="poster" alt="" @contextmenu.prevent @error="broken = true" />
        <ReferenceIcon v-else :name="material.type === 'VIDEO' ? 'video' : material.type === 'IMAGE' ? 'image' : 'article'" />
        <span v-if="label && canPreview">{{ previewLabel }}</span>
        <span v-else-if="duration">{{ duration }}</span>
      </button>
      <div class="info">
        <strong :title="title">{{ title }}</strong>
        <p>{{ additionMetadata(material) }}</p>
      </div>
      <span v-if="!label" class="kept">原素材已保留</span>
    </div>
    <dialog ref="viewer" :aria-label="(label || '原素材') + '预览'" @close="playing = false" @keydown.stop @click.self="viewer?.close()">
      <div v-if="playing" class="preview">
        <div class="caption"><strong>{{ label || '原素材' }}</strong>
          <button type="button" aria-label="关闭预览" @click="viewer?.close()"><ReferenceIcon name="close" /></button>
        </div>
        <video v-if="material.type === 'VIDEO'" :poster="material.posterUrl" :src="material.previewUrl"
          controls controlslist="nodownload" autoplay playsinline @contextmenu.prevent />
        <img v-else-if="material.type === 'IMAGE'" :src="material.imageUrls?.[0] || poster" :alt="title" @contextmenu.prevent />
        <template v-else>
          <MaterialAdditionCarousel :material="material" />
          <p v-if="material.text">{{ material.text }}</p>
        </template>
      </div>
    </dialog>
  </article>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import type { CreationMaterial } from '@/features/delivery/creationApi';
import { additionMetadata } from '@/features/delivery/materialAdditionProgress';
import MaterialAdditionCarousel from './MaterialAdditionCarousel.vue';
import ReferenceIcon from '../reference/ReferenceIcon.vue';

const props = defineProps<{ material: CreationMaterial; label?: '原素材' | '新版本' }>();
const viewer = ref<HTMLDialogElement>();
const playing = ref(false), broken = ref(false);
const title = computed(() => props.material.displayName || props.material.title || '未命名素材');
const poster = computed(() => props.material.posterUrl || props.material.imageUrls?.[0]);
const previewLabel = computed(() => ({ VIDEO: '▶ 播放视频', IMAGE: '放大预览', CAROUSEL: '预览整套' })[props.material.type]);
const canPreview = computed(() => props.material.type === 'VIDEO' ? !!props.material.previewUrl
  : props.material.type === 'IMAGE' ? !!poster.value : !!props.material.imageUrls?.length);
const duration = computed(() => {
  const seconds = Math.round(props.material.durationSec || 0);
  return seconds && props.material.type === 'VIDEO'
    ? [Math.floor(seconds / 60), seconds % 60].map(n => String(n).padStart(2, '0')).join(':') : '';
});
function open() {
  playing.value = true;
  viewer.value?.showModal();
}
</script>
<style scoped>
.version-card { min-width:0; background:#f6f7fb; padding:14px; border-radius:9px; }
.fresh,.compact { background:#f4f3ff; }
.badges,.summary,.caption { display:flex; gap:9px; align-items:center; }
.badges { margin-bottom:10px; }
.badges span,.kept { background:#e8eaf2; border-radius:5px; padding:3px 8px; font-size:12px; font-weight:600; }
.fresh .badges span,.kept { background:#e6e3ff; color:var(--accent); }
.fresh .badges .ready { background:#dcf6df; color:#168135; }
.kept { flex:none; }
.cover { position:relative; display:grid; place-items:center; width:46%; aspect-ratio:1.08; overflow:hidden; flex:none; border-radius:8px; background:#e3e4ef; }
.cover img { width:100%; height:100%; object-fit:cover; position:absolute; }
.cover svg { width:28px; color:var(--muted); }
.cover span { position:absolute; bottom:7px; border-radius:16px; padding:4px 10px; font-size:12px; color:white; background:#000a; }
.info { min-width:0; }
.info strong { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow:hidden; overflow-wrap:anywhere; }
.info p { margin:7px 0 0; font-size:13px; color:var(--muted); }
.compact { padding:12px 14px; }
.compact .cover { width:82px; aspect-ratio:1.28; }
.compact .cover span { bottom:3px; right:4px; padding:1px 6px; }
.compact .summary { gap:15px; }
.compact .info { flex:1; font-size:15px; }
dialog { background:white; border:0; padding:0; border-radius:14px; width:min(540px,94vw); max-height:90dvh; margin:auto; color:var(--ink); }
dialog::backdrop { background:#12122ab5; }
.preview { padding:14px; }
.caption { justify-content:space-between; margin-bottom:10px; }
.caption button { padding:4px; }
.caption svg { width:20px; height:20px; }
.preview>video,.preview>img { width:100%; max-height:70dvh; object-fit:contain; border-radius:6px; }
.preview>p { font-size:14px; line-height:1.6; overflow-wrap:anywhere; }
@media(max-width:600px) {
  .version-card { padding:10px; }
  .summary { flex-wrap:wrap; gap:6px; }
  .compact .summary { gap:8px; }
  .compact .cover { width:65px; }
  .cover { width:100%; aspect-ratio:1.25; }
  .badges { gap:4px; }
  .badges span { font-size:11px; padding:3px 5px; }
  .info p { margin-top:3px; font-size:12px; }
}
</style>
