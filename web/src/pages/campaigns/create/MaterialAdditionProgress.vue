<template>
  <ReferenceModal class="addition-progress" :class="{ finished, failed, 'image-addition': isImage, 'carousel-addition': isCarousel }" :title="title" :width="558" @close="emit('close')">
    <template #header-extra>
      <span class="status-icon" aria-hidden="true">
        <ReferenceIcon v-if="failed && (isImage || isCarousel)" name="close" />
        <b v-else-if="failed">!</b>
        <ReferenceIcon v-else-if="finished" name="check" />
        <span v-else class="ring" />
      </span>
      <p class="subtitle" role="status">
        <template v-if="failed">本次未生成{{ isCarousel ? '完整图文' : progress.name }}，未新增素材，已有素材不受影响。</template>
        <template v-else-if="finished">已生成 {{ isImage ? '1 张图片' : progress.quantity }}，并自动添加到当前计划的素材列表。</template>
        <template v-else>正在为当前商品生成 {{ progress.quantity }}{{ isCarousel ? '素材' : '' }}。</template>
      </p>
    </template>

    <div class="product">
      <img v-if="progress.product.imageUrl && !imageFailed" :src="progress.product.imageUrl" alt="" @error="imageFailed = true" />
      <div><span>当前商品</span><strong :title="progress.product.name">{{ progress.product.name }}</strong></div>
    </div>
    <template v-if="progress.phase === 'done'">
      <MaterialAdditionResult :progress="progress" />
      <p class="notice"><ReferenceIcon name="info" />{{ isCarousel ? '整套图文' : '新' + progress.name }}已加入素材列表，当前计划中的已有素材保持不变。</p>
      <p class="hint">{{ editing ? '素材已添加，保存修改后才会更新原计划。' : '素材已添加，广告尚未发布，发布前仍可查看和调整。' }}</p>
    </template>
    <template v-else-if="failed">
      <div class="failure" role="alert">
        <b v-if="isImage" aria-hidden="true">!</b>
        <span>{{ progress.job.status === 'CANCELLED' ? '生成已取消' : '失败原因' }}</span>
        <strong>{{ reason[0] }}</strong>
        <p>{{ reason[1] }}</p>
      </div>
      <p class="failure-cost">{{ additionBilling(progress.job).label }}</p>
      <p class="notice"><ReferenceIcon name="info" />重新生成成功后，{{ isCarousel ? '整套图文' : progress.name }}将自动加入当前计划的素材列表。</p>
      <p v-if="retryError" class="retry-error" role="alert">{{ retryError }}</p>
      <p v-else class="hint">关闭弹框后，可从当前商品的素材列表再次发起生成。</p>
    </template>
    <div v-else class="status" role="status" aria-live="polite">
      <span v-if="isImage || isCarousel" class="image-ring" aria-hidden="true">
        <svg class="arc" viewBox="0 0 110 110"><circle cx="55" cy="55" r="49" /><circle cx="55" cy="55" r="49" pathLength="100" stroke-dasharray="24 76" /></svg>
        <span v-if="isCarousel" class="carousel-symbol">
          <ReferenceIcon name="image" /><i /><ReferenceIcon name="music" />
        </span>
        <ReferenceIcon v-else name="image" />
      </span>
      <span v-else class="ring" aria-hidden="true" />
      <strong>{{ progress.label }}</strong>
      <p>{{ reconnecting && !finished ? '进度暂未更新，正在重新连接。' : progress.detail }}</p>
    </div>
    <ol v-if="!finished" aria-label="生成进度">
      <li v-for="(label, index) in stages" :key="index" :class="{ complete: index < step }"
        :aria-current="index === step ? 'step' : undefined">
        <span><ReferenceIcon v-if="index < step" name="check" /></span>{{ label }}
      </li>
    </ol>
    <template v-if="!finished">
      <p v-if="progress.job.type === 'VIDEO'" class="charge">{{ additionCharge(progress.job.type) }}</p>
      <p class="notice"><ReferenceIcon name="info" />关闭弹框不会中断生成，{{ isCarousel ? '整套图文' : '' }}完成后将自动加入当前计划的素材列表。</p>
    </template>
    <template #footer>
      <span v-if="!finished">可从当前商品的素材列表查看进度。</span>
      <button v-if="progress.phase === 'done'" class="confirm" type="button" @click="emit('view', progress.result)">确定</button>
      <template v-else-if="failed">
        <button type="button" @click="emit('close')">关闭</button>
        <button v-if="canRetry" class="confirm" type="button" :disabled="retrying" @click="emit('retry')">{{ retrying ? '提交中…' : '重新生成' }}</button>
      </template>
      <button v-else type="button" @click="emit('close')">收起，继续查看素材</button>
    </template>
  </ReferenceModal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import ReferenceModal from '../reference/ReferenceModal.vue';
import ReferenceIcon from '../reference/ReferenceIcon.vue';
import type { CreationMaterial } from '@/features/delivery/creationApi';
import { additionBilling, additionCharge, additionFailure, type AdditionProgress } from '@/features/delivery/materialAdditionProgress';
import MaterialAdditionResult from './MaterialAdditionResult.vue';

const props = defineProps<{ progress: AdditionProgress; reconnecting?: boolean; editing?: boolean; canRetry?: boolean; retrying?: boolean; retryError?: string }>();
const emit = defineEmits<{ close: []; view: [material: CreationMaterial]; retry: [] }>();
const imageFailed = ref(false);
const isImage = computed(() => props.progress.job.type === 'IMAGE');
const isCarousel = computed(() => props.progress.job.type === 'CAROUSEL');
const failed = computed(() => props.progress.phase === 'failed');
const finished = computed(() => props.progress.phase === 'done' || failed.value);
const reason = computed(() => additionFailure(props.progress.job));
const title = computed(() => failed.value ? props.progress.name + props.progress.label
  : finished.value ? props.progress.name + '已生成' : '正在生成' + props.progress.name);
const stages = computed(() => ['商品信息已准备', (isImage.value || isCarousel.value ? '当前' : '') + props.progress.name + '生成中', '生成完成']);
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
.finished .status-icon { color: var(--accent); background: #d2f6d8; font-size: 25px; }
.finished .status-icon svg { width: 26px; height: 26px; stroke-width: 3; }
.failed .status-icon { background: #ffdae0; color: #e31130; }
.failure { margin-top: 16px; border-radius: 9px; border: 1px solid #ff8693; background: #fff0f3; padding: 12px 18px; }
.failure span { font-size: 12px; font-weight: 600; border-radius: 12px; color: #bd1530; background: #ffced6; padding: 3px 10px; }
.failure strong { display: block; margin: 7px 0 2px; font-size: 18px; }
.failure p, .hint { color: var(--muted); }
.failure-cost { margin: 14px 0; font-size: 16px; font-weight: 600; }
.hint, .retry-error { margin-top: 9px; font-size: 13px; }
.retry-error { color: #bd1530; }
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
.finished :deep(footer button) { border-color: #bdbde8; color: var(--ink); min-width: 82px; }
.finished :deep(footer .confirm) { color: white; background: #5135f4; border-color: transparent; min-width: 94px; }
.finished :deep(footer .confirm:hover) { background: #4127d9; }
.finished :deep(footer .confirm:disabled) { opacity: .55; }
.image-ring { width: 110px; margin: auto; display: grid; place-items: center; color: var(--accent); }
.image-ring > * { grid-area: 1 / 1; }
.image-ring .arc { width: 100%; fill: none; stroke: #eceaff; stroke-width: 8; transform: rotate(-90deg); }
.image-ring circle + circle { stroke: currentColor; stroke-linecap: round; }
.image-ring > svg:last-child { width: 40px; }
@media (prefers-reduced-motion: no-preference) {
  .image-ring .arc { animation: spin 1.2s linear infinite; }
}
.image-addition .status { margin: 16px auto 26px; }
.image-addition .status strong { font-size: 24px; }
.image-addition ol { margin-bottom: 22px; padding-inline: 26px; }
.image-addition .failure { position: relative; border-color: #ffd6dc; padding: 14px 16px 14px 54px; }
.image-addition .failure b { position: absolute; left: 17px; top: 15px; width: 22px; height: 22px; border: 1.5px solid; border-radius: 50%; color: #d11229; text-align: center; }
.image-addition .failure span { background: none; padding: 0; font-size: 16px; }
.image-addition .failure strong { font-size: 16px; margin: 4px 0; }
.failed .status-icon svg { color: #e31130; }
.carousel-addition .status { display: grid; grid-template-columns: 122px auto; gap: 4px 24px; justify-content: center; text-align: left; margin: 22px 0 26px; }
.carousel-addition .status strong { align-self: end; font-size: 23px; }
.carousel-addition .image-ring { grid-row: span 2; width: 100%; }
.carousel-addition .arc { stroke: #ded6ff; }
.carousel-symbol { display: grid; grid-template-columns: 26px 24px; align-items: center; }
.carousel-symbol svg:first-child { grid-column: span 2; justify-self: center; width: 38px; }
.carousel-symbol svg:last-child { width: 24px; }
.carousel-symbol i { width: 70%; height: 2px; background: currentColor; box-shadow: 0 -7px, 0 7px; }
.carousel-addition ol { margin-bottom: 42px; }
.carousel-addition .failure { margin-top: 20px; background: #fcecf1; padding: 14px 20px; border: 0; }
.carousel-addition .failure span { font-size: 17px; background: none; padding: 0; }
.carousel-addition .failure strong { font-size: 16px; }
.carousel-addition .failure-cost { margin: 18px 0; }
.carousel-addition.finished:not(.failed) :deep(.reference-modal__box) { display: flex; flex-direction: column; overflow: hidden; }
.carousel-addition.finished:not(.failed) :deep(.reference-modal__body) { min-height: 0; overflow-y: auto; overscroll-behavior: contain; margin-bottom: 8px; }
.carousel-addition.finished:not(.failed) :deep(footer) { flex: none; padding-top: 6px; }
.carousel-addition.finished .notice { padding-block: 7px; }
.carousel-addition .hint { margin-top: 6px; }
@media (max-width: 575px) {
  .carousel-addition .status { grid-template-columns: 80px minmax(0,1fr); column-gap: 14px; }
  .carousel-addition .status strong { font-size: 18px; margin-top: 0; }
  .carousel-addition .carousel-symbol { transform: scale(.74); }
  .carousel-addition ol { margin-bottom: 20px; }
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
  .addition-progress :deep(footer button) { flex: 1; }
}
</style>
