<template>
  <el-dialog :model-value="true" title="爆款复刻" width="min(880px, calc(100vw - 28px))"
    class="remake-preview-dialog" modal-class="remake-preview-mask" append-to-body align-center
    :close-on-press-escape="!detailOpen" @close="emit('close')">
    <div class="workspace" @dragover.prevent @drop.prevent="offer" @paste.prevent="offer">
      <div class="notice">
        <AssetIcon name="info-line" />
        <p>可先预览复刻流程，开通服务套餐后即可生成视频。</p>
        <router-link to="/subscription">查看服务套餐</router-link>
      </div>
      <div class="panels">
        <section>
          <ol aria-label="复刻流程">
            <li aria-current="step"><span>1</span> 选择参考视频</li>
            <li><button type="button" @click="offer"><span>2</span> 选择目标商品</button></li>
            <li><button type="button" @click="offer"><span>3</span> 确认生成</button></li>
          </ol>
          <h3>选择参考视频</h3>
          <p>参考视频的镜头、构图和节奏，为你的商品制作新视频。</p>
          <div class="sources" role="group" aria-label="参考视频来源">
            <button v-for="source in ['本地上传', '从素材库选择', '粘贴链接']" :key="source" type="button" @click="offer">{{ source }}</button>
          </div>
          <div class="drop-zone">
            <template v-if="sample">
              <strong>夏日气泡水.mp4</strong>
              <p>竖屏 9:16　·　15 秒　·　仅演示</p>
              <button type="button" @click="sample = false">重新选择</button>
            </template>
            <template v-else>
              <button class="upload" type="button" @click="offer">
                <AssetIcon name="upload" />
                <strong>点击选择或拖入参考视频</strong>
                <span>MP4 / MOV / WebM · <span class="duration">4–120 秒</span> · 最大 50 MB</span>
              </button>
              <button type="button" @click="useSample">选用示例视频</button>
            </template>
          </div>
          <div class="actions">
            <button type="button" @click="showExample">查看复刻示例</button>
            <button type="button" disabled>下一步</button>
          </div>
        </section>
        <section>
          <h3>复刻示例 · 蜜桃气泡水</h3>
          <button type="button" class="example" aria-label="放大查看蜜桃气泡水复刻示例" @click="showExample">
            <WelcomePreview kind="drink" strip />
          </button>
          <h3>成片设置</h3>
          <p>画幅和时长跟随参考视频，分辨率 720p。</p>
          <p class="note">预览示例不扣积分，生成后按实际成片扣分。</p>
        </section>
      </div>
    </div>
    <el-dialog v-model="detailOpen" append-to-body align-center destroy-on-close
      class="remake-preview-detail" modal-class="remake-preview-mask"
      :title="title"
      :width="isExample ? 'min(530px, calc(100vw - 28px))' : 'min(412px, calc(100vw - 28px))'">
      <template #header="{ titleId, titleClass }">
        <div :id="titleId" :class="titleClass">
          <AssetIcon v-if="!isExample" name="sparkle" />{{ title }}
        </div>
      </template>
      <div v-if="isExample" class="example-detail">
        <WelcomePreview kind="drink" expanded />
        <p>借鉴柠檬饮料的冰块、果片与气泡飞溅构图，突出蜜桃气泡水的清爽口感。图片为设计示意。</p>
        <button type="button" @click="detailOpen = false">返回</button>
      </div>
      <div v-else class="offer">
        <p>AI 会结合参考视频的创意、镜头和节奏，为你的商品生成新的广告视频。</p>
        <div class="notice"><AssetIcon name="info-line" />生成视频将消耗积分，提交前可查看预计用量。</div>
        <div class="actions">
          <button type="button" @click="detailOpen = false">暂不开通</button>
          <router-link to="/subscription">查看服务套餐</router-link>
        </div>
      </div>
    </el-dialog>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import WelcomePreview from '../onboarding/WelcomePreview.vue';
import AssetIcon from './AssetIcon.vue';

const emit = defineEmits<{ close: [] }>();
const sample = ref(false);
const isExample = ref(false);
const detailOpen = ref(false);
const title = computed(() => isExample.value ? '蜜桃气泡水 · 复刻示意' : '开通服务套餐，继续爆款复刻');
function showExample() { isExample.value = true; detailOpen.value = true; }
function offer() { isExample.value = false; detailOpen.value = true; }
function useSample() {
  sample.value = true;
  offer();
}
</script>

<style scoped>
:global(.remake-preview-mask.el-overlay) { background: #191b3347; }
:global(.remake-preview-dialog.el-dialog), :global(.remake-preview-detail.el-dialog) {
  --accent: #514df1;
  --secondary: #606686;
  --border: #e1e4f6;
  --ink: #1a1c38;
  padding: 0;
  border-radius: 15px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  max-height: calc(100dvh - 28px);
  box-shadow: 0 22px 60px #191b3329;
}
:global(.remake-preview-dialog .el-dialog__header) { margin: 0; padding: 17px 50px 17px 22px; border-bottom: 1px solid var(--border); }
:global(.remake-preview-dialog .el-dialog__title) { color: var(--ink); font-weight: 700; font-size: 18px; line-height: 24px; }
:global(.remake-preview-dialog .el-dialog__headerbtn), :global(.remake-preview-detail .el-dialog__headerbtn) {
  top: 9px; right: 8px; width: 40px; height: 40px; font-size: 19px; --el-color-info: #8087aa;
}
:global(.remake-preview-dialog .el-dialog__body), :global(.remake-preview-detail .el-dialog__body) {
  min-height: 0; overflow: auto; font-size: 13px; line-height: 21px; color: var(--secondary);
}
:global(.remake-preview-detail .el-dialog__header) { margin: 0; padding: 21px 46px 15px 21px; }
.el-dialog__title { display: flex; align-items: center; gap: 10px; color: var(--ink); font-size: 16px; font-weight: 700; line-height: 24px; text-wrap: balance; }
.el-dialog__title svg { width: 36px; height: 36px; padding: 7px; color: #8944fa; border-radius: 11px; background: #f3ebff; }
.workspace { padding: 16px 21px 21px; background: #f7f8ff; }
h3, p, ol { margin: 0; }
h3 { color: var(--ink); font-size: 14px; font-weight: 700; line-height: 22px; }
button, a {
  cursor: pointer; background: transparent; border: 0; padding: 0;
  color: var(--accent); font: inherit; font-weight: 600; text-decoration: none;
}
button:focus-visible, a:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
button:not(:disabled):hover, a:hover { filter: brightness(.84); }
svg { flex: none; width: 16px; height: 16px; box-sizing: border-box; }
.notice { display: flex; align-items: center; gap: 8px; background: #eeedff; padding: 9px 13px; line-height: 19px; font-size: 12px; border-radius: 8px; }
.notice a { flex: none; margin-left: auto; }
.panels { display: grid; grid-template-columns: minmax(0, 1.65fr) minmax(0, 1fr); gap: 14px; margin-top: 14px; }
section { background: #fff; padding: 16px; border: 1px solid var(--border); border-radius: 13px; }
ol, .sources { display: grid; grid-template-columns: repeat(3, 1fr); font-size: 12px; }
ol { gap: 5px; padding: 0 0 13px; list-style: none; border-bottom: 1px solid var(--border); margin-bottom: 12px; }
li { background: #f6f7fc; line-height: 35px; border-radius: 7px; text-align: center; }
li[aria-current] { color: var(--accent); background: #eeedff; font-weight: 600; }
li button { width: 100%; color: inherit; font-weight: 400; }
li button:hover, .sources button:hover { color: var(--accent); }
ol + h3 + p { margin: 15px 0 11px; }
.sources { padding: 4px; background: #f1f2fa; border-radius: 8px; }
.sources button { color: var(--secondary); line-height: 30px; border-radius: 6px; }
.sources button:first-child { background: #fff; color: var(--accent); box-shadow: 0 2px 4px #2827660a; }
.drop-zone, .upload { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px; }
.drop-zone { background: #fafaff; border: 1px dashed #b8b7ff; border-radius: 10px; margin: 11px 0 12px; min-height: 123px; text-align: center; }
.upload { width: 100%; font-weight: 400; }
.upload svg { width: 21px; height: 21px; margin-bottom: 2px; }
.drop-zone strong { color: var(--ink); }
.upload span, .note { color: #6b7294; font-size: 12px; }
.actions { display: flex; justify-content: space-between; align-items: center; gap: 9px; }
.actions button:disabled {
  color: #8589a0; background: #ebeef6; cursor: not-allowed; border-radius: 8px; line-height: 36px; padding: 0 17px;
}
.example { display: block; width: 100%; margin: 14px 0; padding-bottom: 13px; border-bottom: 1px solid var(--border); color: var(--secondary); font-weight: 400; cursor: zoom-in; }
.example + h3 { margin-bottom: 2px; }
.note { margin-top: 12px; }
.offer, .example-detail { padding: 0 21px 21px; }
.offer .notice { margin: 13px 0 21px; background: #f6f7fc; }
.offer .actions { justify-content: flex-end; }
.offer .actions > *, .example-detail button { border-radius: 8px; padding: 0 15px; line-height: 34px; border: 1px solid var(--border); }
.offer button { color: #404667; }
.offer a { background: var(--accent); color: #fff; border-color: transparent; }
.example-detail { text-align: center; }
.example-detail p { margin: 14px 0 18px; text-wrap: balance; }
.example-detail button { min-width: 110px; border-color: var(--accent); }
@media (max-width: 740px) {
  .workspace { padding: 12px; }
  .upload > span { padding: 0 5px; text-wrap: balance; }
  .duration { white-space: nowrap; }
  .panels { grid-template-columns: 1fr; gap: 10px; margin-top: 10px; }
  section { padding: 12px; }
  .example { max-width: 320px; margin-inline: auto; }
  .notice { flex-wrap: wrap; gap: 4px 6px; padding: 9px; }
  .notice p { flex: 1 1 180px; }
  .offer .notice { flex-wrap: nowrap; }
  li { display: grid; align-items: center; min-height: 36px; line-height: 18px; }
  li button { height: 100%; }
  .actions { flex-wrap: wrap; }
}
@media (max-width: 370px) {
  li { display: block; padding-block: 3px; }
  li span { display: block; }
  .sources { font-size: 11px; }
}
</style>
