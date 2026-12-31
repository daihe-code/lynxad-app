<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { studio, type TemplateList } from '@/features/creative/studioApi';
import ClipcatSource from './ClipcatSource.vue';

const props = defineProps<{ productId: string; binding: string; aweme: string; disabled: boolean }>();
const choice = defineModel<string>({ required: true });
const catalog = ref<TemplateList>();
const loading = ref(false), error = ref('');
const language = ref<'zh' | 'en'>('zh');
const query = ref(''), vertical = ref(''), style = ref(''), page = ref(1);
const selected = computed(() => catalog.value?.items.find(item => item.id === choice.value));
const script = computed(() => selected.value?.[language.value]);
const filtered = computed(() => !!(query.value || vertical.value || style.value));
const pages = computed(() => Math.ceil((catalog.value?.total || 0) / 5));

async function load(p = 1) {
  if (loading.value) return;
  loading.value = true;
  error.value = '';
  choice.value = '';
  page.value = p;
  try {
    catalog.value = await studio.templates({
      binding: props.binding, aweme: props.aweme, productId: props.productId, query: query.value.trim(),
      vertical: vertical.value, style: style.value, page: p,
    });
  } catch (e) {
    error.value = e instanceof Error ? e.message : '模板暂时不可用';
  } finally {
    loading.value = false;
  }
}
function reset() {
  query.value = '';
  vertical.value = '';
  style.value = '';
  void load();
}
onMounted(() => load());
</script>

<template>
  <fieldset class="catalog" :disabled="disabled || loading" :aria-busy="loading">
    <div class="row">
      <b>{{ filtered ? '筛选案例' : '商品推荐' }}</b>
      <span class="muted">Clipcat · {{ catalog?.count ?? '—' }} 个案例</span>
      <button v-if="filtered" type="button" @click="reset">恢复推荐</button>
    </div>
    <form @submit.prevent="load()">
      <div class="row">
        <input v-model="query" type="search" maxlength="60" aria-label="搜索创意案例" placeholder="搜风格、商品或场景" />
        <button type="submit">搜索</button>
      </div>
      <div class="row">
        <select v-model="vertical" aria-label="模板类目" @change="load()">
          <option value="">不限类目</option>
          <option v-for="(label, key) in catalog?.categories" :key="key" :value="key">{{ label }}</option>
        </select>
        <select v-model="style" aria-label="拍摄形式" @change="load()">
          <option value="">不限拍摄形式</option>
          <option v-for="(label, key) in catalog?.formats" :key="key" :value="key">{{ label }}</option>
        </select>
      </div>
    </form>
    <div v-if="loading" role="status">正在匹配创意案例…</div>
    <div v-else-if="error" role="alert">{{ error }} <button @click="load(page)">重试</button></div>
    <div v-else-if="!catalog?.items.length" class="muted">
      暂无匹配，试试其他类目或商品直创。
    </div>
    <template v-else>
      <div class="options" aria-label="选择 Clipcat 案例">
        <button v-for="item in catalog.items" :key="item.id" type="button"
          :aria-pressed="item.id === choice" @click="choice = item.id">
          <b>{{ item.format }} · {{ item.hook }}</b>
          <span>{{ item.market }} · {{ item.category }} · {{ item.seconds }} 秒</span>
          <span class="scene">{{ item.zh.shots[0].scene }}</span>
          <small>{{ item.id === choice ? '✓ 已选 · ' : '' }}{{ item.reason }}</small>
        </button>
      </div>
      <div v-if="pages > 1" class="row">
        <span>共 {{ catalog.total }} 条 · {{ page }} / {{ pages }}</span>
        <button type="button" :disabled="page <= 1" @click="load(page - 1)">上一组</button>
        <button type="button" :disabled="page >= pages" @click="load(page + 1)">下一组</button>
      </div>
      <ClipcatSource :source="selected" />
      <details v-if="script" :key="choice">
        <summary>查看模板提示词与分镜 · {{ script.shots.length }} 镜</summary>
        <div class="row">
          <button :aria-pressed="language === 'zh'" @click="language = 'zh'">中文</button>
          <button :aria-pressed="language === 'en'" @click="language = 'en'">English</button>
        </div>
        <div class="outline" tabindex="0">
          <p><b>风格</b> {{ script.style }}</p>
          <p><b>场景</b> {{ script.setting }}</p>
          <p><b>节奏</b> {{ script.pace }}</p>
          <p><b>运镜</b> {{ script.camera }}</p>
          <p><b>布光</b> {{ script.light }}</p>
          <p v-for="(shot, i) in script.shots" :key="i">
            <b>{{ i + 1 }} · {{ shot.type }} · {{ shot.time }}</b><br />{{ shot.scene }}
          </p>
        </div>
      </details>
      <span v-else class="muted">选择一条案例，查看原视频和分镜后再改编。</span>
    </template>
  </fieldset>
</template>
<style scoped>
.catalog { min-width: 0; padding: 0; margin: 0 0 16px; border: 0; font-size: 13px; }
.row { display: flex; align-items: center; gap: 8px; margin: 8px 0; }
.row > :first-child { margin-right: auto; }
input, select, button {
  min-width: 0; border: 1px solid var(--line); background: var(--el-bg-color); color: inherit;
  font: inherit; border-radius: 8px; padding: 6px 9px;
}
input, select { flex: 1; }
button, summary { cursor: pointer; }
button:hover:not(:disabled), button[aria-pressed=true] { border-color: var(--accent); background: var(--tint); }
button:disabled { cursor: default; opacity: .55; }
.options { display: grid; grid-template-columns: minmax(0, 1fr); gap: 6px; max-height: 242px; overflow-y: auto; padding: 2px; }
.options button { display: grid; grid-template-columns: minmax(0, 1fr); text-align: left; gap: 2px; }
.muted, span { color: var(--el-text-color-regular); font-size: 12px; }
small, summary, .options b { color: var(--accent); font-size: 13px; }
.scene { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.outline { background: var(--el-fill-color-light); padding: 0 10px; border-radius: 8px; max-height: 255px;
  overflow: auto; overflow-wrap: anywhere; }
[role=alert] { color: var(--el-color-danger); }
@media (max-width: 480px) {
  .row { flex-wrap: wrap; }
  input, select { flex-basis: 110px; }
}
</style>
