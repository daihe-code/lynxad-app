<template>
  <el-dialog v-model="open" :title="copy.title" width="min(412px, calc(100vw - 28px))"
    class="asset-subscription-dialog" :modal-class="feature === 'upload' ? 'asset-upload-mask' : 'remake-preview-mask'"
    align-center append-to-body destroy-on-close>
    <template #header="{ titleId }">
      <h2 :id="titleId">
        <AssetIcon :name="copy.icon" :class="feature" />{{ copy.title }}
      </h2>
    </template>
    <p>{{ copy.description }}</p>
    <div class="benefit"><AssetIcon name="info-line" />{{ copy.note }}</div>
    <div class="actions">
      <button type="button" :class="{ renewal }" @click="open = false">{{ renewal ? '暂不续订' : '暂不开通' }}</button>
      <router-link to="/subscription">{{ renewal ? '查看续订方案' : '查看服务套餐' }}</router-link>
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import AssetIcon from './AssetIcon.vue';

const offers = {
  upload: {
    icon: 'upload',
    title: '开通服务套餐，上传和管理素材',
    description: '将已有的视频、图片和图文保存到素材库，创建投放计划时可直接选用。',
    note: '还可使用套餐内的 AI 素材生成与爆款复刻服务。',
  },
  remake: {
    icon: 'sparkle',
    title: '开通服务套餐，继续爆款复刻',
    description: 'AI 会结合参考视频的创意、镜头和节奏，为你的商品生成新的广告视频。',
    note: '生成视频将消耗积分，提交前可查看预计用量。',
  },
};
const props = defineProps<{ feature: keyof typeof offers; renewal?: boolean }>();
const open = defineModel<boolean>({ required: true });
const copy = computed(() => props.renewal ? {
  ...offers.upload,
  title: '服务套餐已到期',
  description: '续订服务后，即可继续上传素材。',
} : offers[props.feature]);
</script>

<style scoped>
:global(.asset-upload-mask.el-overlay) { background: #191b3366; }
:global(.asset-subscription-dialog.el-dialog) {
  --accent: #514df1;
  padding: 0;
  border-radius: 15px;
  display: flex;
  flex-direction: column;
  max-height: calc(100dvh - 28px);
  box-shadow: 0 22px 60px #191b3329;
}
:global(.asset-subscription-dialog .el-dialog__header) { padding: 21px 46px 15px 21px; margin: 0; }
:global(.asset-subscription-dialog .el-dialog__headerbtn) {
  top: 9px; right: 8px; width: 40px; height: 40px; font-size: 19px; --el-color-info: #8087aa;
}
:global(.asset-subscription-dialog .el-dialog__body) {
  overflow: auto; padding: 0 21px 21px; color: #606686; font-size: 13px; line-height: 21px;
}
h2 { display: flex; align-items: center; gap: 10px; margin: 0; color: #1a1c38; font-size: 16px; font-weight: 700; line-height: 24px; text-wrap: balance; }
svg { flex: none; width: 16px; height: 16px; box-sizing: border-box; }
h2 svg { width: 36px; height: 36px; padding: 7px; border-radius: 11px; color: var(--accent); background: #eeedff; }
h2 .remake { color: #8944fa; background: #f3ebff; }
p { margin: 0; }
.benefit {
  display: flex; align-items: center; gap: 8px; margin: 13px 0 21px; padding: 9px 12px;
  border-radius: 8px; background: #f6f7fc; font-size: 12px; line-height: 20px;
}
.actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 9px; }
button, a {
  padding: 0 15px; border: 1px solid #e1e4f6; border-radius: 8px; cursor: pointer;
  font: inherit; font-weight: 600; line-height: 34px; text-decoration: none; background: transparent; color: #404667;
}
a { background: var(--accent); color: #fff; border-color: transparent; }
button:hover { background: #f6f7fc; }
button.renewal { background: #f6f7fc; border-color: #d7daec; }
button.renewal:hover { background: #ebeef7; }
a:hover { background: #4348db; }
button:focus-visible, a:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
</style>
