<script setup lang="ts">
import type { TemplateInfo } from '@/features/creative/studioApi';

defineProps<{ source?: TemplateInfo }>();
</script>

<template>
  <div class="source">
    <div v-if="source" class="links">
      <strong>{{ source.market }} · {{ source.format }} · {{ source.hook }}</strong>
      <a :href="source.url" target="_blank" rel="noopener noreferrer">查看原视频 ↗</a>
      <a :href="source.detail" target="_blank" rel="noopener noreferrer">Clipcat 案例 ↗</a>
    </div>
    <div>
      来源：Clipcat · <a href="https://github.com/Clipcat-ai/awesome-tiktok-shop-video-prompts"
        target="_blank" rel="noopener noreferrer">Awesome TikTok Shop Video Prompts</a> ·
      <a href="https://creativecommons.org/licenses/by/4.0/" target="_blank" rel="noopener noreferrer">CC BY 4.0</a>
      · 已整理改编，不含原口播
    </div>
  </div>
</template>

<style scoped>
.source { font-size: 12px; color: var(--el-text-color-secondary); margin: 8px 0; line-height: 1.7; }
.links { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 12px; margin-bottom: 4px; }
strong { color: var(--el-text-color-regular); }
a { color: var(--el-color-primary); text-decoration: none; }
a:hover { text-decoration: underline; }
</style>
