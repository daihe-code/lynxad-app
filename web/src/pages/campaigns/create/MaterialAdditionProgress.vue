<template>
  <ReferenceModal class="addition-progress" :class="{ finished, failed }" :title="title" :width="558" @close="emit('close')">
    <template #header-extra>
      <span class="status-icon" aria-hidden="true">
        <ReferenceIcon v-if="finished" :name="failed ? 'close' : 'check'" />
        <span v-else class="ring" />
      </span>
      <p v-if="!finished" class="subtitle">正在为当前商品生成 {{ progress.quantity }}。</p>
    </template>

    <div class="product">
      <img v-if="progress.product.imageUrl && !imageFailed" :src="progress.product.imageUrl" alt="" @error="imageFailed = true" />
      <div><span>当前商品</span><strong :title="progress.product.name">{{ progress.product.name }}</strong></div>
    </div>
    <div class="status" role="status" aria-live="polite">
      <ReferenceIcon v-if="finished" class="result-icon" :name="failed ? 'close' : 'check'" />
      <span v-else class="ring" aria-hidden="true" />
      <strong>{{ progress.label }}</strong>
      <p>{{ reconnecting && !finished ? '进度暂未更新，正在重新连接。' : progress.detail }}</p>
    </div>
    <ol v-if="!failed" aria-label="生成进度">
      <li v-for="(label, index) in stages" :key="index" :class="{ complete: finished || index < step }"
        :aria-current="!finished && index === step ? 'step' : undefined">
        <span><ReferenceIcon v-if="finished || index < step" name="check" /></span>{{ label }}
      </li>
    </ol>
    <template v-if="!finished">
      <p class="charge">{{ additionCharge(progress.job.type) }}</p>
      <p class="notice"><ReferenceIcon name="info" />关闭弹框不会中断生成，完成后会自动添加至当前商品。</p>
    </template>
    <template #footer>
      <span v-if="!finished">可从当前商品的素材列表查看进度</span>
      <button v-if="progress.phase === 'done'" type="button" @click="emit('view', progress.result)">查看新增素材</button>
      <button v-else type="button" @click="emit('close')">{{ failed ? '返回素材列表' : '收起，继续查看素材' }}</button>
    </template>
  </ReferenceModal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import ReferenceModal from '../reference/ReferenceModal.vue';
import ReferenceIcon from '../reference/ReferenceIcon.vue';
import type { CreationMaterial } from '@/features/delivery/creationApi';
import { additionCharge, type AdditionProgress } from '@/features/delivery/materialAdditionProgress';

const props = defineProps<{ progress: AdditionProgress; reconnecting?: boolean }>();
const emit = defineEmits<{ close: []; view: [material: CreationMaterial] }>();
const imageFailed = ref(false);
const failed = computed(() => props.progress.phase === 'failed');
const finished = computed(() => props.progress.phase === 'done' || failed.value);
const title = computed(() => finished.value ? props.progress.name + props.progress.label : '正在生成' + props.progress.name);
const stages = computed(() => ['商品信息已准备', props.progress.name + '生成中', '生成完成']);
const step = computed(() => props.progress.phase === 'queued' ? 0 : 1);
</script>
<style scoped>
.addition-progress { --accent: #5342ff; --muted: #636992; --ink: #1b1c3c; }
.addition-progress.finished { --accent: #159633; }
.addition-progress.failed { --accent: #d84454; }
.addition-progress :deep(.reference-modal__box) { padding: 20px 25px; color: var(--ink); line-height: 1.5; }
.addition-progress :deep(header) { display: grid; grid-template-columns: auto minmax(0, 1fr) auto; gap: 3px 14px; }
.addition-progress :deep(header h2) { grid-column: 2; font-size: 20px; font-weight: 700; }
.addition-progress :deep(header button) { grid-area: 1 / 3; color: var(--muted); }
.addition-progress :deep(.reference-modal__body) { margin: 16px 0; }
.status-icon { grid-area: 1 / 1 / 3 / 2; align-self: start; width: 40px; height: 40px; display: grid; place-items: center; border-radius: 50%; background: #edebff; }
.status-icon svg { width: 22px; color: var(--accent); }
.subtitle { grid-column: 2; color: var(--muted); }
.product { display: flex; align-items: center; gap: 18px; padding: 7px 24px 7px 40px; color: var(--muted); font-size: 12px; background: #f4f4fe; border-radius: 8px; }
.product img { width: 78px; height: 70px; flex: none; object-fit: contain; background: white; border: 1px solid #e0dcff; border-radius: 8px; }
.product img + div { border-left: 1px solid #deddf7; padding-left: 16px; }
.product strong { margin-top: 5px; font-weight: 600; font-size: 13px; color: #333665; line-height: 1.6; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; overflow-wrap: anywhere; }
.status { margin: 12px auto 24px; text-align: center; }
.ring { display: block; width: 48px; height: 48px; margin: auto; border: 5px solid #e6e3ff; border-right-color: var(--accent); border-top-color: var(--accent); border-bottom-color: transparent; border-radius: 50%; animation: spin 1s linear infinite; }
.status-icon .ring { width: 21px; height: 21px; border-width: 2px; }
@keyframes spin { to { transform: rotate(360deg); } }
@media (prefers-reduced-motion: reduce) { .ring { animation: none; } }
.result-icon { margin: auto; color: var(--accent); height: 44px; width: 44px; }
.status strong { display: block; margin: 10px 0 2px; font-size: 20px; font-weight: 700; }
.status p { color: var(--muted); }
.addition-progress ol { display: flex; align-items: center; padding: 0 32px; }
li { display: flex; align-items: center; font-size: 13px; font-weight: 600; color: var(--muted); white-space: nowrap; }
li + li { flex: 1; }
li + li::before { content: ''; height: 1px; flex: 1; margin: 0 12px; background: #cccaef; }
li span { width: 20px; height: 20px; border: 1px solid #a09dcb; border-radius: 50%; display: grid; place-items: center; margin-right: 8px; }
li svg { width: 14px; }
li.complete { color: var(--ink); }
li.complete span { color: white; background: #24b32a; border: none; }
li[aria-current] { color: var(--accent); }
li[aria-current]::before { background: #877dff; }
li[aria-current] span { border: 6px solid var(--accent); }
.charge { text-align: center; font-size: 13px; margin: 18px 0 12px; color: var(--muted); }
.notice { display: flex; align-items: center; gap: 10px; padding: 10px 16px; border-radius: 8px; font-size: 13px; background: #efedff; color: #493add; }
.notice svg { width: 19px; flex: none; }
.addition-progress :deep(footer) { border-top: 1px solid #dfdef4; padding-top: 15px; align-items: center; flex-wrap: wrap; }
.addition-progress :deep(footer span) { margin-right: auto; font-size: 13px; color: var(--muted); }
.addition-progress :deep(footer button) { border: 1px solid currentColor; color: #5141eb; padding: 8px 22px; border-radius: 7px; font-weight: 600; }
.addition-progress :deep(footer button:hover) { background: #f4f4fe; }
@media (max-width: 575px) {
  .addition-progress { padding: 12px; grid-template-columns: minmax(0, 1fr); }
  .addition-progress :deep(.reference-modal__box) { padding: 18px 16px; }
  .product { padding: 10px; gap: 10px; }
  .product img { width: 54px; height: 54px; }
  .product img + div { padding-left: 10px; }
  .addition-progress ol { padding: 0; justify-content: space-between; gap: 6px; align-items: start; }
  li { flex-direction: column; white-space: normal; text-align: center; font-size: 12px; }
  li span { margin: 0 auto 5px; }
  li + li { flex: 0 1 auto; }
  li + li::before { display: none; }
  .addition-progress :deep(footer button) { width: 100%; }
}
</style>
