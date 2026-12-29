<template>
  <div class="remake-catalog">
    <div class="remake-search">
      <AssetIcon name="search" />
      <input v-model="keyword" type="search" aria-label="搜索视频名称或 ID" placeholder="搜索视频名称 / ID"
        :disabled="disabled" @keydown.enter.prevent="search">
    </div>
    <p v-if="error" class="remake-error" role="alert">{{ error }} <el-button link type="primary" @click="load(page)">重试</el-button></p>
    <p v-else-if="loading" class="remake-library-empty" role="status">正在加载视频…</p>
    <div v-else-if="!items.length" class="remake-library-empty">
      <AssetIcon name="folder" />
      <strong>{{ keyword ? '没有找到匹配视频' : '暂无可用视频' }}</strong>
      <el-button v-if="keyword" @click="keyword = ''">清空搜索</el-button>
    </div>
    <template v-else>
      <div class="remake-products">
        <button v-for="item in items" :key="item.id" type="button" class="remake-product"
          :aria-pressed="selected?.id === item.id" :disabled="disabled" @click="emit('pick', item)">
          <span class="remake-video-cover">
            <AssetThumbnail :item="item" fit="contain" />
            <small v-if="item.durationSec">{{ duration(item.durationSec) }}</small>
          </span>
          <span class="remake-product-meta">
            <strong :title="item.filename">{{ item.filename }}</strong>
            <small :title="assetIdentifier(item)">ID：{{ assetIdentifier(item) }}</small>
            <small>素材库</small>
          </span>
          <span class="remake-radio"></span>
        </button>
      </div>
      <nav class="remake-pager" aria-label="视频分页">
        <span>共 {{ total }} 条</span>
        <el-button class="remake-pager-arrow remake-pager-prev" aria-label="上一页" :disabled="disabled || page <= 1"
          @click="load(page - 1)"><AssetIcon name="chevron-right" /></el-button>
        <span>{{ page }} / {{ pages }}</span>
        <el-button class="remake-pager-arrow" aria-label="下一页" :disabled="disabled || page >= pages"
          @click="load(page + 1)"><AssetIcon name="chevron-right" /></el-button>
      </nav>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { listLibraryFull, type LibraryItemVo } from '@/features/creative/creativeApi';
import AssetIcon from './AssetIcon.vue';
import AssetThumbnail from './AssetThumbnail.vue';
import { assetIdentifier, duration } from './assetFormat';

defineProps<{ selected?: LibraryItemVo; disabled: boolean }>();
const emit = defineEmits<{ pick: [item: LibraryItemVo] }>();
const keyword = ref(''), items = ref<LibraryItemVo[]>([]), error = ref(''), loading = ref(true);
const total = ref(0), page = ref(1), pageSize = 4;
const pages = computed(() => Math.ceil(total.value / pageSize));
let controller: AbortController | undefined;
let timer: ReturnType<typeof setTimeout> | undefined;

async function load(next: number) {
  clearTimeout(timer);
  controller?.abort();
  controller = new AbortController();
  const { signal } = controller;
  loading.value = true;
  error.value = '';
  try {
    const result = await listLibraryFull({ type: 'VIDEO', selectable: true, q: keyword.value.trim(), page: next, pageSize },
      { signal, headers: { 'X-Quiet-Request': 'true' } });
    if (signal.aborted) return;
    items.value = result.items;
    total.value = result.pageInfo.total;
    page.value = next;
  } catch {
    if (!signal.aborted) error.value = '素材库暂时无法加载。';
  } finally {
    if (!signal.aborted) loading.value = false;
  }
}
function search() { void load(1); }
watch(keyword, () => {
  clearTimeout(timer);
  controller?.abort();
  timer = setTimeout(search, 280);
});
onUnmounted(() => { clearTimeout(timer); controller?.abort(); });
search();
</script>
