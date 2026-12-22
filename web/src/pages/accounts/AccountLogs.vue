<template>
  <div class="av4-stack">
    <section class="av4-card log-card" :aria-busy="loading">
      <div class="av4-card-head">
        <h2>当前服务记录</h2>
        <div class="av4-inline">
          <button class="av4-link" :aria-expanded="filtersOpen" aria-controls="audit-filters" @click="filtersOpen=!filtersOpen">{{ filtersOpen?'收起筛选':'筛选记录' }}</button>
          <button class="av4-link" :disabled="exporting || loading || !!error || !total" @click="exportLogs">{{ exporting?'导出中…':'导出日志' }}</button>
        </div>
      </div>
      <div v-show="filtersOpen" id="audit-filters" class="lgbar">
        <select class="account-log-control" aria-label="按操作类型筛选" :value="kind" @change="change({ kind: value($event), page: undefined })"><option value="">全部类型</option><option v-for="item in kinds" :key="item.key" :value="item.key">{{ item.label }}</option></select>
        <input type="date" class="account-log-control" :value="from" :max="to || undefined" aria-label="起始日期" @change="change({ from: value($event), page: undefined })" /><span class="lgbar__sep">至</span><input type="date" class="account-log-control" :value="to" :min="from || undefined" aria-label="结束日期" @change="change({ to: value($event), page: undefined })" />
        <div class="lsearch account-log-search"><AccountIcon class="lsearch__ic" name="search" /><input v-model="keyword" class="lsearch__input" type="search" placeholder="搜索操作内容..." aria-label="搜索操作内容" maxlength="200" @input="search" @keydown.enter.prevent="flushSearch" /></div>
        <button class="av4-link" @click="reset">重置筛选</button>
      </div>
      <div class="av4-table-scroll">
        <table class="av4-table log-table">
          <thead><tr><th>时间</th><th>事件</th><th>操作者 / 执行主体</th><th>权限或确认依据</th><th>结果</th></tr></thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id">
              <td data-label="时间" :title="time(row.createdAt)">{{ shortDay(row.createdAt) }}<br><span class="av4-muted">{{ time(row.createdAt).slice(11,16) }}</span></td>
              <td data-label="事件"><details>
                <summary>{{ row.objectLabel || itemFor(row.actionType).label }}</summary>
                <span class="av4-muted">{{ itemFor(row.actionType).label }} · IP 地址 {{ row.ipMasked || '—' }}</span>
              </details></td>
              <td data-label="操作者 / 执行主体">{{ actor(row) }}</td>
              <td data-label="权限或确认依据">{{ row.authority || '—' }}</td>
              <td data-label="结果"><span class="av4-badge" :class="outcome(row).tone">{{ outcome(row).label }}</span></td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-if="loading" class="nodata" role="status">正在加载操作日志…</div>
      <div v-else-if="error" class="nodata"><p class="account-error" role="alert">{{ error }}</p><button class="obtn mt-[18px]" @click="load">重新加载</button></div>
      <div v-else-if="!rows.length" class="nodata"><p class="nodata__t">没有符合条件的操作记录</p><p class="nodata__d">调整类型、日期范围或搜索关键词后重试</p><button class="obtn mt-[18px]" @click="reset">重置筛选</button></div>
      <div class="acct-pager"><p class="acct-pager__info">共 <b>{{ total }}</b> 条记录，每页 {{ pageSize }} 条</p><nav class="acct-pager__l" aria-label="日志分页"><button class="acct-pager__b" aria-label="上一页" :disabled="page === 1 || loading" @click="go(page - 1)"><AccountIcon name="chevron-right" class="account-chevron-left" /></button><template v-for="(p, index) in pages" :key="`${p}-${index}`"><span v-if="p === '…'">…</span><button v-else class="acct-pager__b" :aria-current="page === p ? 'page' : undefined" :disabled="loading" @click="go(Number(p))">{{ p }}</button></template><button class="acct-pager__b" aria-label="下一页" :disabled="page >= pageCount || loading" @click="go(page + 1)"><AccountIcon name="chevron-right" /></button></nav></div>
    </section>
    <p class="av4-callout"><AccountIcon name="sparkle" />角色提升、降级和团队所有权转让不会自动改变广告账户绑定人；记录与积分归属不随身份变化而改写。</p>
  </div>
</template>
<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { listAuditRecords, type AuditRecord, type AuditQuery } from '@/features/audit/auditApi';
import { auditDateDefaults } from '@/features/audit/auditDateRange';
import AccountIcon from './AccountIcon.vue';
import { csvDownload, time } from './accountFormat';
const route = useRoute(), router = useRouter();
const filtersOpen = ref(['from','to','kw','kind'].some(k => route.query[k] !== undefined));
const pageSize = 10;
const shortDay = (raw:string) => time(raw).replace(/^\d{4}-(\d{2})-(\d{2}) .*/, '$1月$2日');
const actor = (row:AuditRecord) => [row.actorName, row.executor].filter(Boolean).join(' / ') || '—';
const results:Record<string,string> = {
  SUCCESS:'成功', SETTLED:'已结算', PARTIAL:'部分交付', RELEASED:'已释放', REFUNDED:'已退还',
  REVIEW:'核对中', RUNNING:'执行中', BLOCKED:'已拦截', DENIED:'已拦截', FAILED:'失败',
};
function outcome(row:AuditRecord) {
  const key = row.result || '';
  const tone = ['SUCCESS','SETTLED'].includes(key) ? 'av4-badge--ok' :
    ['RUNNING','REVIEW','PARTIAL'].includes(key) ? 'log-pending' : 'av4-badge--neutral';
  return { label: results[key] ?? '—', tone };
}
const kinds = [{ key: 'plan', type: 'PLAN', label: '投放计划', icon: 'tune' }, { key: 'login', type: 'LOGIN', label: '登录', icon: 'arrow-right' }, { key: 'asset', type: 'CREATIVE', label: '素材管理', icon: 'image' }, { key: 'auth', type: 'OAUTH', label: '授权管理', icon: 'shield' }, { key: 'acct', type: 'ACCOUNT', label: '账户设置', icon: 'user' }, { key: 'sys', type: 'SYSTEM_NOTICE', label: '系统通知', icon: 'info-line' }];
const kind = computed(() => kinds.some(k => k.key === route.query.kind) ? String(route.query.kind) : '');
function validDate(value: unknown) { return typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value) && Number.isFinite(new Date(value + 'T00:00:00').getTime()) ? value : ''; }
const defaults = auditDateDefaults();
const useDefaults = computed(() => route.query.from === undefined && route.query.to === undefined);
const from = computed(() => useDefaults.value ? defaults.from : validDate(route.query.from)), to = computed(() => useDefaults.value ? defaults.to : validDate(route.query.to));
const page = computed(() => Math.min(100000, Math.max(1, Number.parseInt(String(route.query.page || 1), 10) || 1)));
const rows = ref<AuditRecord[]>([]), total = ref(0), loading = ref(false), error = ref(''), exporting = ref(false), keyword = ref(String(route.query.kw || ''));
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)));
const pages = computed<(number | string)[]>(() => { const entries = Array.from(new Set([1, pageCount.value, page.value - 1, page.value, page.value + 1])).filter(n => n >= 1 && n <= pageCount.value).sort((a, b) => a - b); const result: (number | string)[] = []; entries.forEach((n, i) => { if (i && n - entries[i - 1]! > 1)
    result.push('…'); result.push(n); }); return result; });
let sequence = 0, searchTimer: ReturnType<typeof setTimeout> | undefined;
function value(event: Event) { return (event.target as HTMLInputElement).value; }
function itemFor(type: string) { return kinds.find(k => k.type === type) || { key: 'sys', label: type, icon: 'info-line' }; }
function query(): AuditQuery { return { actionType: kinds.find(k => k.key === kind.value)?.type, from: from.value ? new Date(from.value + 'T00:00:00+08:00').toISOString() : undefined, to: to.value ? new Date(to.value + 'T23:59:59.999+08:00').toISOString() : undefined, q: typeof route.query.kw === 'string' ? route.query.kw.trim() : undefined }; }
function change(patch: Record<string, string | undefined>, replace = false) { void router[replace ? 'replace' : 'push']({ query: { ...route.query, ...patch, tab: 'logs' } }); }
function go(p: number) { change({ page: p === 1 ? undefined : String(p) }); }
function reset() { void router.push({ path: '/accounts', query: { tab: 'logs' } }); }
function search() { if (searchTimer)
    clearTimeout(searchTimer); searchTimer = setTimeout(flushSearch, 300); }
function flushSearch() { if (searchTimer)
    clearTimeout(searchTimer); change({ kw: keyword.value.trim() || undefined, page: undefined }, true); }
async function load() {
    const id = ++sequence;
    loading.value = true;
    error.value = '';
    rows.value = [];
    if (from.value && to.value && from.value > to.value) {
        error.value = '结束日期不能早于起始日期';
        total.value = 0;
        loading.value = false;
        return;
    }
    try {
        const data = await listAuditRecords({ ...query(), pageNum: page.value, pageSize });
        if (id !== sequence)
            return;
        rows.value = data.list;
        total.value = data.total;
        if (page.value > pageCount.value)
            go(pageCount.value);
    }
    catch {
        if (id === sequence) {
            error.value = '操作日志加载失败，请重试';
            total.value = 0;
        }
    }
    finally {
        if (id === sequence)
            loading.value = false;
    }
}
async function exportLogs() {
    if (exporting.value || !total.value)
        return;
    exporting.value = true;
    const filter = query();
    try {
        const first = await listAuditRecords({ ...filter, pageNum: 1, pageSize: 100 });
        const records = [...first.list];
        for (let p = 2; p <= Math.ceil(first.total / 100); p++) {
            const data = await listAuditRecords({ ...filter, pageNum: p, pageSize: 100 });
            records.push(...data.list);
        }
        const unique = Array.from(new Map(records.map(row => [row.id, row])).values());
        if (!unique.length) {
            ElMessage.info('暂无可导出记录');
            return;
        }
        csvDownload('操作日志.csv', [['操作时间', '操作类型', '操作内容', '操作者 / 执行主体', '权限或确认依据', '结果', 'IP地址'], ...unique.map(r => [time(r.createdAt), itemFor(r.actionType).label, r.objectLabel, actor(r), r.authority || '—', outcome(r).label, r.ipMasked])]);
        ElMessage.success(`已导出 ${unique.length} 条记录`);
    }
    catch {
        ElMessage.error('日志导出失败，请重试');
    }
    finally {
        exporting.value = false;
    }
}
watch(() => [route.query.kind, route.query.from, route.query.to, route.query.kw, route.query.page], () => { keyword.value = String(route.query.kw || ''); void load(); }, { immediate: true });
onUnmounted(() => { ++sequence; if (searchTimer)
    clearTimeout(searchTimer); });
</script>
<style scoped>
.log-card .lgbar { margin-bottom: 18px; gap: 12px; flex-wrap: wrap; }
.log-card .log-table { min-width: 740px; table-layout: fixed; }
.log-table th:nth-child(1) { width: 13%; }
.log-table th:nth-child(3) { width: 19%; }
.log-table th:nth-child(4) { width: 28%; }
.log-table th:last-child { width: 12%; }
.log-table td { white-space: normal; overflow-wrap: anywhere; }
.log-table summary { cursor: pointer; list-style: none; }
.log-table summary:hover { color: var(--av4-brand); }
.log-pending { background: var(--av4-warn-bg); color: var(--av4-warn); }
@media (max-width: 820px) {
  .log-card .log-table { min-width:0; }
  .log-table, .log-table tbody, .log-table tr { display:block; }
  .log-table thead { position:absolute; width:1px; height:1px; overflow:hidden; clip-path: inset(50%); }
  .log-table tr { padding-block:12px; border-top:1px solid var(--av4-line); }
  .log-card .log-table td { display:grid; grid-template-columns:108px minmax(0,1fr); align-items:start; padding:4px 0; gap:8px; border:0; }
  .log-table td::before { content:attr(data-label); color:var(--av4-muted); font-size:12px; }
  .log-card .log-table td:first-child { display:flex; align-items:baseline; }
  .log-table td:first-child::before { width:108px; }
  .log-table td br { display:none; }
  .log-card .acct-pager, .log-card .acct-pager__l { flex-wrap:wrap; gap:6px; }
  .log-card .lgbar > * { min-width:0; max-width:100%; }
}
</style>
