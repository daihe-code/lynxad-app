<template>
  <ReferenceModal class="revision-dialog" :class="progress.phase" :title="title" :width="ready ? 580 : 566"
    :busy="busy && ready" @close="emit('close')">
    <template #header-extra>
      <span class="symbol" aria-hidden="true">
        <span v-if="progress.phase === 'running'" class="spinner" />
        <ReferenceIcon v-else-if="ready" name="check" /><span v-else>!</span>
      </span>
      <p class="subtitle" role="status">{{ subtitle }}</p>
    </template>

    <template v-if="progress.phase === 'ready'">
      <div class="comparison">
        <MaterialRevisionCard :material="source" label="原素材" />
        <MaterialRevisionCard :material="progress.version.material" label="新版本" />
      </div>
      <fieldset v-if="!previewOnly" :disabled="busy || applying">
        <legend>选择处理方式</legend>
        <label :class="{ selected: decision === 'REPLACE' }">
          <input v-model="decision" type="radio" value="REPLACE" name="material-version-decision" />
          <span><strong>替换原素材</strong><small>用新版本替换当前计划中的原素材，素材数量不变。</small></span>
        </label>
        <label :class="{ selected: decision === 'KEEP_BOTH', unavailable: materialCount >= 100 }">
          <input v-model="decision" type="radio" value="KEEP_BOTH" name="material-version-decision" :disabled="materialCount >= 100" />
          <span><strong>两者都保留</strong><small>{{ materialCount >= 100 ? '素材数量已达100条，可选择替换原素材。' : '原素材保留，新版本作为一条新素材加入当前计划。' }}</small></span>
        </label>
      </fieldset>
      <p class="note">{{ applying ? '正在核查投放计划中的保存结果，请勿重复提交。' : '确认前不会替换原素材；新版本已保留，可稍后处理。' }}</p>
    </template>

    <template v-else>
      <MaterialRevisionCard :material="source" />
      <template v-if="progress.phase === 'running'">
        <div class="progress" role="status">
          <span class="spinner" aria-hidden="true" />
          <strong>{{ progress.checking ? '正在确认生成进度' : progress.preparing ? '正在准备新版本' : '正在生成新版本' }}</strong>
          <p>{{ progress.checking ? '正在查询原任务，请勿重复提交。' : '新版本就绪后，你可以选择替换原素材或两者都保留。' }}</p>
        </div>
        <div v-if="progress.feedback" class="feedback">
          <strong>本次生成反馈</strong>
          <span v-for="reason in progress.feedback.reasons" :key="reason">{{ reason }}</span>
          <p v-if="progress.feedback.description">{{ progress.feedback.description }}</p>
        </div>
        <p class="note">原素材保持不变；关闭弹框后，任务仍会继续。</p>
      </template>
      <template v-else>
        <div class="failure" role="alert">
          <span>失败原因</span>
          <strong>{{ reason[0] }}</strong>
          <p>{{ reason[1] }}</p>
        </div>
        <strong class="charge">{{ progress.chargedPoints === 0 ? '本次未扣除积分' : progress.chargedPoints != null ? '本次扣除：' + progress.chargedPoints + ' 积分' : '本次积分结算请以积分明细为准。' }}</strong>
        <p class="note">重新生成成功后，你可以选择替换原素材或两者都保留。</p>
        <p class="hint">关闭弹框后，可从当前商品的素材列表再次查看。</p>
      </template>
    </template>
    <slot />
    <template #footer>
      <template v-if="progress.phase === 'running'">
        <small>可从当前素材查看生成进度</small>
        <button class="secondary" @click="emit('close')">收起，继续查看素材</button>
      </template>
      <template v-else-if="progress.phase === 'ready' && previewOnly">
        <button v-if="progress.version.material.status === 'FAILED' && progress.version.decision === 'PENDING'" class="secondary" :disabled="busy" @click="emit('confirm', progress.version.material.id, 'DISCARD')">放弃新版本</button>
        <button class="primary" @click="emit('close')">关闭</button>
      </template>
      <template v-else-if="progress.phase === 'ready'">
        <small v-if="!published">{{ decision === 'KEEP_BOTH' ? '保留后，计划素材将增加 1 条。' : '替换后需重新确认素材，再发布投放。' }}</small>
        <button class="secondary" :disabled="busy" @click="emit('close')">稍后处理</button>
        <button class="primary" :disabled="busy || applying || decision === 'KEEP_BOTH' && materialCount >= 100"
          @click="emit('confirm', progress.version.material.id, decision)">
          {{ busy ? '正在保存…' : applying ? '正在核查结果…' : decision === 'REPLACE' ? '确认替换' : '确认保留两者' }}
        </button>
      </template>
      <template v-else>
        <button class="secondary" @click="emit('close')">关闭</button>
        <template v-if="progress.version">
          <button class="secondary" :disabled="busy" @click="emit('confirm', progress.version.material.id, 'DISCARD')">放弃失败版本</button>
        </template>
        <button v-else-if="canRetry" class="primary" :disabled="busy" @click="emit('retry')">重新生成</button>
      </template>
    </template>
  </ReferenceModal>
</template>
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import ReferenceIcon from '../reference/ReferenceIcon.vue';
import ReferenceModal from '../reference/ReferenceModal.vue';
import MaterialRevisionCard from './MaterialRevisionCard.vue';
import type { CreationMaterial } from '@/features/delivery/creationApi';
import type { RevisionProgress } from '@/features/delivery/materialRevision';
import { additionFailure, additionKinds } from '@/features/delivery/materialAdditionProgress';

const props = defineProps<{
  source: CreationMaterial; progress: RevisionProgress; busy: boolean; materialCount: number;
  published?: boolean; canRetry: boolean;
}>();
const emit = defineEmits<{
  close: []; retry: []; retrySync: [id: string];
  confirm: [id: string, decision: 'REPLACE' | 'KEEP_BOTH' | 'DISCARD'];
}>();
const ready = computed(() => props.progress.phase === 'ready');
const applying = computed(() => props.progress.phase === 'ready' && props.progress.version.decision?.startsWith('APPLYING_'));
const previewOnly = computed(() => 'previewOnly' in props.progress && props.progress.previewOnly);
const decision = ref<'REPLACE' | 'KEEP_BOTH'>(props.progress.phase === 'ready' &&
  props.progress.version.decision === 'APPLYING_KEEP_BOTH' ? 'KEEP_BOTH' : 'REPLACE');
watch(() => props.materialCount, n => { if (n >= 100 && !applying.value) decision.value = 'REPLACE'; });
const name = computed(() => additionKinds[props.source.type].name);
const reason = computed(() => {
  const p = props.progress;
  if (p.phase !== 'failed') return [];
  if (p.version) return ['新版本未能完成处理', '可放弃本次失败版本，保留原素材后再次生成。'];
  return additionFailure({ type: props.source.type, status: 'FAILED', error: p.error });
});
const title = computed(() => ready.value ? '新素材已生成' : props.progress.phase === 'failed'
  ? name.value + '生成失败' : '正在重新生成素材');
const subtitle = computed(() => previewOnly.value ? '原素材已保留。' : ready.value ? '请查看新版本，并选择如何处理原素材。' : props.progress.phase === 'failed'
  ? '本次未新增' + name.value + '，原素材和已有素材不受影响。'
  : (props.progress.feedback ? '我正在根据你的反馈生成' : '正在生成') + ({ VIDEO:'1条新视频。', IMAGE:'1张新图片。', CAROUSEL:'1套新图文。' })[props.source.type]);
</script>
<style scoped>
.revision-dialog { --accent:#5140fa; --ink:#181936; --muted:#626891; }
.revision-dialog :deep(.reference-modal__box) { box-sizing:border-box; padding:20px 24px; color:var(--ink); line-height:1.55; }
.revision-dialog :deep(header) { display:grid; grid-template-columns:auto minmax(0,1fr) auto; gap:3px 14px; }
.revision-dialog :deep(header h2) { grid-column:2; font-size:20px; font-weight:700; }
.revision-dialog :deep(header button) { grid-area:1 / 3; color:var(--muted); }
.revision-dialog :deep(.reference-modal__body) { margin:16px 0; }
.revision-dialog :deep(footer) { align-items:center; flex-wrap:wrap; border-top:1px solid #e6e6f6; padding-top:16px; gap:10px; }
.symbol { grid-area:1 / 1 / 3 / 2; align-self:start; width:42px; height:42px; display:grid; place-items:center; border-radius:50%; background:#edebff; }
.ready .symbol { background:#dcf9e5; color:#139b35; }
.ready .symbol svg { width:25px; height:25px; }
.failed .symbol { background:#ffe0e6; color:#db1b3d; font-size:24px; font-weight:700; }
.revision-dialog p { margin:0; }
.subtitle { grid-column:2; color:var(--muted); }
.comparison { display:grid; grid-template-columns:1fr 1fr; gap:10px; }
fieldset { border:0; min-width:0; padding:0; margin:18px 0 0; }
legend,.feedback strong { padding:0; font-weight:600; font-size:15px; }
label { display:flex; align-items:flex-start; gap:16px; padding:13px 16px; border-radius:9px; border:1px solid #dbddef; margin-top:10px; cursor:pointer; }
label.selected { background:#f4f3ff; border-color:var(--accent); }
label input { width:20px; height:20px; flex:none; margin:2px 0 0; accent-color:var(--accent); }
small { color:var(--muted); font-size:13px; margin-right:auto; }
label small { display:block; margin-top:4px; }
label strong,.charge { font-size:15px; }
.unavailable,button:disabled { opacity:.55; cursor:not-allowed; }
.primary,.secondary { border:1px solid var(--accent); border-radius:7px; min-height:40px; padding:0 22px; font-size:14px; font-weight:600; cursor:pointer; }
.primary { background:var(--accent); color:white; }
.secondary { color:var(--accent); background:white; }
.primary:hover:not(:disabled) { background:#4134db; }
.secondary:hover:not(:disabled) { background:#f3f2ff; }
.revision-dialog .note { display:flex; gap:12px; padding:10px 15px; margin-top:15px; border-radius:7px; background:#efeeff; color:#4533ec; font-size:13px; }
.note::before { content:'i'; margin-top:2px; border-radius:50%; border:1.5px solid; font-weight:700; line-height:14px; width:16px; height:16px; flex:none; text-align:center; }
.progress { display:grid; justify-items:center; text-align:center; padding:20px 0 28px; gap:6px; }
.progress strong { font-size:18px; }
.progress p,.feedback p,.failure p,.hint { color:var(--muted); }
.spinner { width:46px; height:46px; border-radius:50%; border:5px solid #e7e4ff; border-right-color:var(--accent); border-top-color:var(--accent); margin-bottom:8px; animation:spin 1s linear infinite; }
.symbol .spinner { width:21px; height:21px; border-width:2.5px; margin:0; border-bottom-color:var(--accent); }
@keyframes spin { to { transform:rotate(360deg); } }
@media(prefers-reduced-motion:reduce) { .spinner { animation:none; } }
.feedback { display:flex; flex-wrap:wrap; gap:9px; overflow-wrap:anywhere; }
.feedback strong,.feedback p { width:100%; }
.feedback span { color:#4c478e; background:#eeedff; padding:5px 12px; font-size:13px; border-radius:6px; }
.failure { padding:14px 18px; margin:17px 0; background:#fff0f3; border:1px solid #ff778b; border-radius:9px; }
.failure span { background:#ffd6de; color:#b91533; padding:3px 10px; border-radius:14px; font-weight:600; font-size:13px; }
.failure strong { display:block; margin:8px 0 4px; font-size:17px; }
.revision-dialog .hint { margin-top:12px; font-size:13px; }
@media(max-width:600px) {
  .revision-dialog { padding:10px; }
  .revision-dialog :deep(.reference-modal__box) { padding:16px; max-height:calc(100dvh - 20px); }
  .revision-dialog :deep(header) { gap:4px 8px; }
  .symbol { width:34px; height:34px; }
  .subtitle { grid-column:2/-1; font-size:13px; }
  .revision-dialog :deep(footer) { gap:7px; }
  .primary,.secondary { padding:0 12px; }
  small { width:100%; }
  .comparison { gap:6px; }
  label { gap:10px; padding:10px; }
}
</style>
