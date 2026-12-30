<script setup lang="ts">
import { computed } from 'vue';

const props = defineProps<{ source: string; standalone?: boolean }>();

// Only the formatting used in the published documents. Render text through Vue,
// never as HTML, and keep the original source intact for checkout verification.
function inline(text: string) {
  return text.split(/(\*\*.+?\*\*|<[^<>]+>|[\w.+-]+@[\w.-]+)/).map(part => {
    if (part.startsWith('**')) return { strong: true, text: part.slice(2, -2) };
    const email = part.match(/^<?([\w.+-]+@[\w.-]+)>?$/);
    if (email) return { text: email[1], href: 'mailto:' + email[1] };
    // The supplied link also encloses the explanatory sentence after the comma.
    const url = part.match(/^<(https:\/\/[^\s<>，]+)(，.*)?>$/);
    if (url) return { text: url[1], href: url[1], suffix: url[2] };
    return { text: part };
  });
}

const blocks = computed(() => props.source.trim().split(/(?:\r?\n){2,}/).map(text => {
  const heading = text.match(/^(#{1,3}) (.+)$/);
  if (heading) return { tag: 'h' + heading[1].length, title: heading[2] };
  if (text.startsWith('|')) {
    const [headers, , ...rows] = text.split(/\r?\n/).map(line =>
      line.slice(1, -1).split('|').map(cell => cell.trim()));
    return { headers, rows };
  }
  return { parts: inline(text) };
}));
</script>

<template>
  <article class="legal-document" :class="{ 'legal-page page-card': standalone }">
    <router-link v-if="standalone" to="/">← 返回</router-link>
    <template v-for="(block, index) in blocks" :key="index">
      <component v-if="block.tag" :is="block.tag">{{ block.title }}</component>
      <div v-else-if="block.headers" class="table-scroll" tabindex="0">
        <table>
          <thead><tr><th v-for="header in block.headers" :key="header" scope="col">{{ header }}</th></tr></thead>
          <tbody>
            <tr v-for="(row, r) in block.rows" :key="r">
              <td v-for="(cell, c) in row" :key="c">{{ cell }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else>
        <template v-for="(part, i) in block.parts" :key="i">
          <strong v-if="part.strong">{{ part.text }}</strong>
          <template v-else-if="part.href"><a :href="part.href" target="_blank" rel="noopener noreferrer">{{ part.text }}</a>{{ part.suffix }}</template>
          <template v-else>{{ part.text }}</template>
        </template>
      </p>
    </template>
  </article>
</template>

<style scoped>
.legal-document { color: var(--color-text); line-height: 1.85; overflow-wrap: anywhere; }
.legal-page { max-width: 760px; margin: clamp(12px, 4vw, 40px) auto; padding: clamp(18px, 4vw, 36px); }
h1, h2, h3 { margin: 1.5em 0 .65em; line-height: 1.45; }
h1 { margin-top: 0; font-size: 1.4em; }
.legal-page h1 { margin-top: 1em; font-size: clamp(22px, 4vw, 30px); }
h2 { font-size: 1.18em; }
h3 { font-size: 1.05em; }
p { margin: .85em 0; }
a { color: var(--color-primary-dark); }
a:hover { text-decoration: underline; }
.table-scroll { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; font-variant-numeric: tabular-nums; }
th, td { padding: 7px; white-space: nowrap; text-align: right; border: 1px solid var(--el-border-color); }
th { background: var(--color-primary-soft); }
th:first-child, td:first-child { text-align: left; }
</style>
