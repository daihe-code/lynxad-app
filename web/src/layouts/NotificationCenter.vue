<template>
  <div class="ntc-anchor" :class="{ 'has-quiet-risk': risks[0]?.item.id === collapsed }">
    <el-popover v-model:visible="open" placement="bottom-end" :width="392" :popper-options="popoverOptions"
      trigger="click" popper-class="lynx-notification-popover" @after-enter="focusMessage">
      <template #reference>
        <el-badge :value="unread" :max="99" :hidden="unread === 0"><el-button ref="bell" circle :aria-label="`消息通知，${unread} 条未读`" aria-haspopup="dialog" :aria-expanded="open"><el-icon><Bell /></el-icon></el-button></el-badge>
      </template>
      <section ref="panel" class="ntc" role="dialog" aria-label="通知中心" tabindex="-1" @keydown.esc.stop.prevent="close">
        <div v-if="detail" class="ntc-detail">
          <div class="ntc-detail__bar">
            <button ref="back" class="ntc__op" type="button" @click="backToList"><span aria-hidden="true">‹</span> 返回消息列表</button>
            <button class="ntc__close" type="button" aria-label="关闭消息面板" @click="close">×</button>
          </div>
          <div class="ntc-detail__meta">{{ detail.label }} · {{ detail.unread ? '未读' : '已读' }}</div>
          <h3>{{ detail.title }}</h3>
          <div v-if="detail.plan" class="ntc-detail__meta">{{ detail.plan }}</div>
          <p>{{ detail.body }}</p>
          <div class="ntc-detail__note" :class="{ 'is-pending': detail.pending }">{{ detail.note }}</div>
        </div>
        <template v-else>
        <div class="ntc__hd">
          <strong>消息通知</strong>
          <span :title="watchedPlans === null ? '' : `正在替你盯着 ${watchedPlans} 个投放计划`">小灵 · {{ user.me?.tenantName }}</span>
          <button class="ntc__close" type="button" aria-label="关闭消息面板" @click="close">×</button>
        </div>
        <div class="ntc__bar"><div class="ntc__tabs" role="tablist" aria-label="通知筛选"><button v-for="value in ['all', 'unread'] as const" :key="value" :id="`notification-${value}`" class="ntc__tab" :class="{ 'is-on': tab === value }" type="button" role="tab" :aria-selected="tab === value" aria-controls="notification-list" :tabindex="tab === value ? 0 : -1" @click="tab = value" @keydown="tabKey($event)">{{ value === 'all' ? '全部' : '未读' }}<i class="ntc__tab-n">{{ value === 'all' ? inbox.length : unread }}</i></button></div><button class="ntc__allread" type="button" title="将所有类别的消息全部标为已读" aria-description="覆盖所有类别，不受当前筛选影响" :disabled="!unread || readingAll || pending.size > 0" @click="markAll">{{ readingAll ? '正在标记…' : '全部标为已读' }}</button></div>
        <div class="ntc__filters"><label for="notification-category">消息类别</label><select id="notification-category" v-model="category" aria-label="消息类别"><option value="all">全部类别</option><option value="system">系统通知</option><option value="warning">投放预警</option><option value="material">素材相关</option><option value="approval">审批提醒</option><option value="optimization">优化建议</option><option value="points">积分</option></select></div>
        <div v-if="failed" class="ntc__error" role="status">{{ inbox.length ? '消息更新失败，当前显示已有消息' : '消息暂时加载失败' }}<button type="button" @click="refresh(false)">重试</button></div>
        <div id="notification-list" class="ntc__list" role="tabpanel" :aria-labelledby="`notification-${tab}`" :aria-busy="loading">
          <div v-if="!visible.length" class="ntc__empty"><p>{{ loading ? '正在加载消息…' : failed ? '请稍后重试' : category !== 'all' ? (tab === 'unread' ? '该类别暂无未读消息' : '该类别暂无消息') : tab === 'unread' ? '暂无未读消息' : '暂无站内消息' }}</p></div>
          <article v-for="{ item, view, reminder } in visible" :key="item.id" class="ntc__item" :data-kind="reminder.kind"
            :class="{ 'is-unread': item.unread, 'is-highlighted': highlighted.has(item.id) }" tabindex="-1">
            <NotificationIcon :kind="reminder.kind" :shield="reminder.shield" />
            <div class="ntc__main">
              <div class="ntc__meta">
                <span class="ntc-label">{{ reminder.label || view.category }}{{ item.unread ? ' · 未读' : '' }}</span>
                <time :datetime="item.sentAt" :title="new Date(item.sentAt).toLocaleString()">{{ inboxTime(item.sentAt) }}</time>
              </div>
              <button class="ntc__message" type="button" :disabled="pending.has(item.id) || readingAll"
                :aria-label="`${view.title}，${item.unread ? '标为已读' : '已读'}`" @click="readMessage(item, reminder.kind === 'decision')">
                <span class="ntc__title">{{ view.title }}</span>
                <span v-if="view.planName" class="ntc__plan" :title="view.planName">计划：{{ view.planName }}</span>
                <span class="ntc__txt"><template v-for="(part, index) in inboxBody(view.body)" :key="index"><b v-if="part.emphasis">{{ part.text }}</b><template v-else>{{ part.text }}</template></template></span>
              </button>
              <div v-if="view.action && (item.bizId || view.destination !== 'plan')" class="ntc__ops">
                <button class="ntc__op" type="button" :disabled="pending.has(item.id) || readingAll" @click="visit(item)">
                  {{ reminder.kind === 'decision' && item.bizId ? '查看优化建议' : view.action }} <span aria-hidden="true">›</span>
                </button>
              </div>
            </div>
          </article>
        </div>
        <div class="ntc__ft"><span>{{ loading ? '正在更新消息…' : `共 ${visible.length} 条消息` }}</span><span>未读 {{ unread }} 条</span></div>
        </template>
      </section>
    </el-popover>
    <aside v-if="cards.length" class="ntc-alerts" aria-label="新消息提醒" aria-live="polite">
      <article v-for="{ item, reminder, view, ids } in cards" :key="item.id" class="ntc-alert"
        :class="{ 'is-collapsed': collapsed === item.id }" :data-kind="reminder.kind" @click="openMessage(ids, reminder.kind === 'digest')">
        <button v-if="collapsed === item.id" type="button" class="ntc-alert__expand" aria-label="展开提醒"
          title="展开提醒" aria-expanded="false" @click.stop="collapsed = ''">
          <NotificationIcon :kind="reminder.kind" :shield="reminder.shield" />
        </button>
        <NotificationIcon v-else :kind="reminder.kind" :shield="reminder.shield" />
        <div class="ntc-alert__content">
          <div class="ntc-alert__view">
            <strong :title="view.title">{{ view.title }}</strong>
            <span v-if="collapsed !== item.id && view.body">{{ view.body }}</span>
          </div>
          <div class="ntc-alert__actions">
            <span class="ntc-label">{{ reminder.label || view.category }}</span>
            <template v-if="reminder.kind === 'risk' && collapsed !== item.id">
              <button v-if="risks.length > 1" type="button" @click.stop="nextRisk(item.id)">下一条 ({{ risks.length }})</button>
              <button type="button" aria-expanded="true" @click.stop="collapsed = item.id">收起</button>
            </template>
            <button type="button" class="ntc-alert__link" :aria-label="`查看消息：${view.title}`">
              {{ collapsed === item.id ? '查看 ›' : '查看消息 ›' }}
            </button>
          </div>
        </div>
        <button class="ntc-alert__close" type="button" aria-label="关闭提醒" @click.stop="dismiss(ids)">×</button>
      </article>
    </aside>
  </div>
</template>
<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Bell } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { listInbox, readAllInbox, readInbox, type InboxMessage } from '@/features/tenant/inboxApi';
import { billingReminderRoute, filterInbox, inboxBody, inboxDecisionDetail, inboxPresentation, inboxReminder, inboxTime, optimizationInboxRoute, type InboxFilterCategory } from '@/features/tenant/inboxPresentation';
import { useInboxReminders } from '@/features/tenant/useInboxReminders';
import NotificationIcon from './NotificationIcon.vue';
import { GENERATION_FINISHED, INBOX_CHANGED } from '@/features/tenant/inboxRefresh';
import { getPlan, listPlans } from '@/features/delivery/deliveryApi';
import { generationNotice, generationNoticeRoute } from '@/features/tenant/inboxGeneration';
import { pointRechargePath } from '@/features/tenant/accountNavigation';
import { useUserStore } from '@/stores/user';
const route = useRoute(), router = useRouter();
const props = defineProps<{ scope: string }>();
const user = useUserStore();
const open = ref(false), tab = ref<'all' | 'unread'>('all'), inbox = ref<InboxMessage[]>([]);
const loading = ref(false), failed = ref(false), readingAll = ref(false), pending = ref(new Set<string>());
const watchedPlans = ref<number | null>(null), panel = ref<HTMLElement>(), bell = ref<{ $el: HTMLElement }>();
const category = ref<InboxFilterCategory | 'all'>('all');
const unread = computed(() => inbox.value.filter(item => item.unread).length);
const pointsAccess = computed(() => {
  const me = user.me;
  if (me?.memberRole === 'OWNER') return 'owner';
  return me?.memberRole === 'FINANCE' || me?.memberRoles?.includes('FINANCE') ? 'finance' : null;
});
const popoverOptions = { modifiers: [{ name: 'offset', options: { offset: [42, 22] } }] };
const highlighted = ref(new Set<string>());
const detailId = ref(''), back = ref<HTMLButtonElement>();
const detail = computed(() => {
  const item = detailId.value && inbox.value.find(row => row.id === detailId.value);
  return item ? { ...inboxDecisionDetail(item), unread: item.unread } : null;
});
let savedScroll = 0;
const { cards: activeCards, risks, collapsed, hidden, dismiss, nextRisk } = useInboxReminders(
  inbox, open, props.scope, user.takeInboxLogin,
);
function describe(item: InboxMessage) {
  return { title: item.title || '系统消息', body: item.body || '', planName: '',
    ...inboxPresentation(item, pointsAccess.value), ...generationNotice(item) };
}
const cards = computed(() => activeCards.value.map(({ item, reminder, ids }) => {
  const view = describe(item);
  return { item, reminder, ids, view: { ...view, title: reminder.title || view.title, body: reminder.body || view.body } };
}));
const visible = computed(() => filterInbox(inbox.value, tab.value, category.value).map(item => {
  const view = describe(item);
  return { item, view, reminder: inboxReminder(item, view.outcome) };
}));

function openMessage(ids: string[], digest: boolean) {
  // A login digest can point to pending recommendations that have already been read.
  const included = new Set(ids);
  tab.value = digest && !inbox.value.some(item => included.has(item.id) && !item.unread) ? 'unread' : 'all';
  category.value = 'all';
  highlighted.value = included;
  dismiss(ids);
  open.value = true;
}

function focusMessage() {
  if (!open.value) return;
  const list = panel.value?.querySelector<HTMLElement>('.ntc__list');
  const target = list?.querySelector<HTMLElement>('.is-highlighted');
  if (!list || !target) return;
  list.scrollTop += target.getBoundingClientRect().top - list.getBoundingClientRect().top;
  target.focus({ preventScroll: true });
}
watch([tab, category], () => { highlighted.value.clear(); }, { flush: 'sync' });
let disposed = false, epoch = 0, pollTimer: number | undefined, refreshQueued = false;
function flushRefresh() {
  if (!refreshQueued || loading.value || readingAll.value || pending.value.size || disposed) return;
  refreshQueued = false;
  void refresh(false);
}
function onInboxChanged() { refreshQueued = true; flushRefresh(); }
async function refresh(background = true) {
  if (loading.value || disposed || readingAll.value || pending.value.size) return;
  loading.value = true;
  const version = epoch;
  try {
    const next = await listInbox(background);
    if (disposed || epoch !== version) return;
    const previous = new Set(inbox.value.map(item => item.id));
    const completed = new Set<string>();
    for (const item of next) {
      if (previous.has(item.id) || !generationNotice(item)) continue;
      const planId = item.result?.creationPlanId || item.bizId;
      if (planId) completed.add(planId);
    }
    inbox.value = next.sort((a, b) => new Date(b.sentAt).getTime() - new Date(a.sentAt).getTime());
    if (completed.size) window.dispatchEvent(new CustomEvent(GENERATION_FINISHED, { detail: completed }));
    failed.value = false;
  } catch { if (!disposed && epoch === version) failed.value = true; }
  finally { loading.value = false; flushRefresh(); }
}
async function refreshPlans() {
  try { const result = await listPlans(1, 1, { status: 'DELIVERING' }); if (!disposed) watchedPlans.value = result.total; }
  catch { /* Keep the last known count without inventing a plan total. */ }
}
async function readMessage(item: InboxMessage, decision: boolean) {
  if (decision || (item.decision && item.title !== '自动调控建议已进入执行检查')) {
    savedScroll = panel.value?.querySelector('.ntc__list')?.scrollTop ?? 0;
    detailId.value = item.id;
    void nextTick(() => back.value?.focus({ preventScroll: true }));
  }
  await mark(item);
}
async function backToList() {
  const id = detailId.value;
  detailId.value = '';
  await nextTick();
  if (!open.value) return;
  const list = panel.value?.querySelector<HTMLElement>('.ntc__list');
  if (!list) return;
  list.scrollTop = savedScroll;
  const index = visible.value.findIndex(row => row.item.id === id);
  const button = list.querySelectorAll<HTMLButtonElement>('.ntc__message')[index];
  (button ?? panel.value)?.focus({ preventScroll: true });
}
async function mark(item: InboxMessage) {
  if (!item.unread) return true;
  if (pending.value.has(item.id) || readingAll.value) return false;
  epoch++;
  pending.value.add(item.id);
  try {
    await readInbox(item.id);
    if (!disposed) { item.unread = false; const current = inbox.value.find(message => message.id === item.id); if (current) current.unread = false; }
    return true;
  } catch { return false; }
  finally { pending.value.delete(item.id); flushRefresh(); }
}
async function markAll() {
  if (!unread.value || readingAll.value || pending.value.size || !inbox.value[0]) return;
  const before = inbox.value[0].sentAt;
  const ids = new Set(inbox.value.map(item => item.id));
  epoch++; readingAll.value = true;
  try {
    await readAllInbox(before);
    if (!disposed) { inbox.value.forEach(item => { if (ids.has(item.id)) item.unread = false; }); ElMessage.success('已全部标为已读'); }
  } catch { /* Preserve unread status on failure. */ }
  finally { readingAll.value = false; }
  await refresh();
}
async function visit(item: InboxMessage) {
  if (!await mark(item) || disposed) return;
  const generation = generationNoticeRoute(item);
  if (generation) { open.value = false; await router.push(generation); return; }
  const billing = billingReminderRoute(item, pointsAccess.value);
  if (billing) { open.value = false; await router.push(billing); return; }
  const target = inboxPresentation(item, pointsAccess.value).destination;
  if (target === 'remake' && item.bizId) {
    open.value = false;
    await router.push({ path: '/creatives', query: { remakeTask: item.bizId } });
    return;
  }
  if (target === 'closureAccounts') {
    open.value = false;
    await router.push({path:'/accounts',query:{tab:'oauth',scope:'team',closure:item.bizId || undefined}});
    return;
  }
  if (target === 'pointRecharge' || target === 'pointWorkspace') {
    open.value = false;
    await router.push(target === 'pointRecharge' ? pointRechargePath : '/accounts?tab=workspace');
    return;
  }
  if(target === 'contentEdit' && item.bizId){open.value=false;await router.push({path:`/campaigns/${encodeURIComponent(item.bizId)}/edit`});return;}
  if(target === 'draft' && item.bizId){open.value=false;await router.push({path:'/campaigns/create',query:{draftId:item.bizId}});return;}
  if (target === 'optimization') { open.value = false; await router.push(optimizationInboxRoute(item)!); return; }
  if (target === 'plan' && item.bizId) {
    try { await getPlan(item.bizId); if (!disposed) { open.value = false; await router.push(`/campaigns/${encodeURIComponent(item.bizId)}`); } }
    catch { if (!disposed) { ElMessage.warning('关联计划已不存在或无权查看'); open.value = false; await router.push('/campaigns'); } }
  } else if (target) {
    open.value = false;
    await router.push(target === 'creative' ? '/creatives' : target === 'authorization' ? '/accounts?tab=oauth' : item.bizType === 'PLAN_DAILY_REPORT' && item.bizId ? `/analytics?plan=${encodeURIComponent(item.bizId)}` : '/analytics');
  }
}
function close() { open.value = false; bell.value?.$el.focus(); }
async function tabKey(event: KeyboardEvent) {
  if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
  event.preventDefault(); tab.value = event.key === 'Home' ? 'all' : event.key === 'End' ? 'unread' : tab.value === 'all' ? 'unread' : 'all';
  await nextTick(); document.getElementById(`notification-${tab.value}`)?.focus();
}
function onVisibility() { hidden.value = document.hidden; if (!hidden.value) { void refresh(); if (open.value) void refreshPlans(); } }
watch(open, async value => {
  if (!value) { detailId.value = ''; highlighted.value.clear(); return; }
  void refresh();
  void refreshPlans();
  await nextTick();
  panel.value?.focus({ preventScroll: true });
  focusMessage();
});
watch(() => route.fullPath, () => { open.value = false; void refresh(); });
onMounted(() => { window.addEventListener(INBOX_CHANGED, onInboxChanged); void refresh(); pollTimer = window.setInterval(() => { if (!document.hidden) void refresh(); }, 30000); document.addEventListener('visibilitychange', onVisibility); });
onUnmounted(() => { disposed = true; window.clearInterval(pollTimer); window.removeEventListener(INBOX_CHANGED, onInboxChanged); document.removeEventListener('visibilitychange', onVisibility); });
</script>
<style>
.el-popover.el-popper.lynx-notification-popover { box-sizing: border-box; width: min(392px, calc(100vw - 32px)) !important; padding: 0; border: 1px solid #e6e8f2; border-radius: 13px; box-shadow: 0 20px 48px -14px #1a1b2e3d, 0 3px 10px #1a1b2e0f; font-family: system-ui, -apple-system, 'Segoe UI', Roboto, 'PingFang SC', 'Microsoft YaHei', sans-serif; }
@media (max-width: 639px) {
  .el-popover.el-popper.lynx-notification-popover { position: fixed !important; top: 72px !important; left: 16px !important; right: 16px !important; transform: none !important; }
}
</style>
<style scoped>
.ntc-anchor { position: relative; display: inline-flex; flex: none; }
.ntc-anchor :deep(.el-button[aria-expanded="true"].is-circle) { background: #efefff; color: #575cf6; border-radius: 9px; }
[data-kind] { --notice-color: #5256ec; --notice-bg: #efefff; }
[data-kind="risk"] { --notice-color: #eb2943; --notice-bg: #ffe9ed; }
[data-kind="success"] { --notice-color: #00845f; --notice-bg: #e3f8ef; }
[data-kind="attention"], [data-kind="decision"] { --notice-color: #b85c00; --notice-bg: #fff1da; }
.ntc-alerts {
  /* Keep the tip over the button's center, including when the header changes width. */
  --bell-tip: clamp(24px, 100vw - 290px, 48px);
  position: absolute; top: calc(100% + 16px); right: calc(50% - var(--bell-tip)); z-index: 2;
  width: min(264px, 100vw - 60px);
  display: grid; grid-template-columns: minmax(0, 1fr); gap: 8px; --icon-size: 32px; pointer-events: none;
}
.ntc-alert {
  position: relative; display: flex; gap: 9px; padding: 12px; cursor: pointer; pointer-events: auto;
  background: #fff; color: #20233d; text-align: left; font-size: 12px; line-height: 1.5;
  border-radius: 13px; border: 1px solid #dfe3f8; box-shadow: 0 10px 32px #292e571e, 0 2px 6px #292e5708;
}
.ntc-alert:first-child::before {
  content: ""; position: absolute; top: -6px; right: calc(var(--bell-tip) - 6px); width: 10px; height: 10px;
  background: #fff; border: solid #dfe3f8; border-width: 1px 0 0 1px; transform: rotate(45deg);
}
.ntc-alert__content { flex: 1; min-width: 0; }
.ntc-alert button { border: 0; padding: 0; font: inherit; color: inherit; cursor: pointer; background: transparent; text-align: left; }
.ntc-alert button:focus-visible { outline: 2px solid #575cf6; outline-offset: 2px; }
.ntc-alert .ntc-alert__view { display: block; width: 100%; }
.ntc-alert__view strong, .ntc-alert__view span { display: -webkit-box; -webkit-box-orient: vertical; overflow: hidden; overflow-wrap: anywhere; }
.ntc-alert__view strong { margin-right: 18px; font-size: 13px; font-weight: 650; -webkit-line-clamp: 1; }
.ntc-alert__view span { margin-top: 4px; color: #525a78; -webkit-line-clamp: 2; }
.ntc-alert__actions { display: flex; align-items: center; margin-top: 8px; gap: 10px; color: #606888; font-size: 11px; }
.ntc-alert__actions button { position: relative; min-height: 19px; }
.ntc-alert .ntc-alert__link, .ntc-alert__actions button:hover { color: #575cf6; font-weight: 600; }
.ntc-alert__link:hover { text-decoration: underline; }
.ntc-alert .ntc-alert__close { position: absolute; right: 8px; top: 10px; width: 26px; line-height: 26px; text-align: center; font-size: 21px; color: #8389a7; }
.ntc-alert .ntc-alert__close:hover { color: #252a47; }
.ntc-label { margin-right: auto; color: var(--notice-color); font-size: 11px; font-weight: 550; }
.ntc-alert .ntc-label::before, .is-unread .ntc-label::before { content: ""; display: inline-block; width: 5px; height: 5px; vertical-align: 2px; margin-right: 6px; background: currentColor; border-radius: 50%; }
.has-quiet-risk .ntc-alerts {
  right: 50%; width: min(264px, 100vw - 104px);
}
.ntc-alert.is-collapsed {
  box-sizing: border-box; justify-self: end; width: max-content; max-width: min(100%, 258px);
  align-items: center; gap: 6px; padding: 5px 8px; --icon-size: 22px; --notice-bg: transparent;
}
.ntc-alert.is-collapsed::before { display: none; }
.ntc-alert__expand :deep(svg) { width: 18px; }
.ntc-alert.is-collapsed .ntc-alert__close { position: static; flex: none; width: 20px; line-height: 24px; }
.is-collapsed .ntc-alert__content { display: flex; align-items: center; gap: 8px; }
.is-collapsed .ntc-alert__view { min-width: 0; flex: 1; }
.is-collapsed .ntc-alert__view strong {
  margin: 0; display: block; color: var(--notice-color); font-size: 12px; white-space: nowrap; text-overflow: ellipsis;
}
.is-collapsed .ntc-alert__actions { margin: 0; flex-shrink: 0; }
.is-collapsed .ntc-label { display: none; }
.ntc { border-radius: inherit; overflow: hidden; text-align: left; color: #1a1b2e; background: #fff; outline: none; }
.ntc *, .ntc *::before, .ntc *::after { box-sizing: border-box; }
.ntc-detail {
  padding: 12px 19px 26px; font-size: 12px; line-height: 1.6; overflow-wrap: anywhere;
  max-height: calc(100dvh - 96px); overflow-y: auto; overscroll-behavior: contain;
}
.ntc-detail__bar { display: flex; align-items: center; margin-right: -12px; }
.ntc-detail__bar .ntc__op { font-weight: 600; }
.ntc-detail__meta { margin-top: 8px; color: #555e7a; }
.ntc-detail h3 { margin: 11px 0 12px; font-size: 14px; line-height: 1.55; font-weight: 650; }
.ntc-detail p { margin: 12px 0; background: #f5f6ff; padding: 12px; border-radius: 9px; white-space: pre-wrap; }
.ntc-detail__note { font-size: 11px; color: #606888; }
.ntc-detail__note.is-pending { color: #b85c00; font-weight: 500; }
.ntc-detail__note.is-pending::before {
  content: ""; display: inline-block; background: currentColor; border-radius: 50%;
  width: 5px; height: 5px; vertical-align: 2px; margin-right: 6px;
}
.ntc__hd { display: flex; align-items: center; gap: 9px; padding: 14px 16px 11px; }
.ntc__hd strong { font-size: 16px; flex: none; }
.ntc__hd span { font-size: 11px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #737b9b; }
.ntc__bar { display: flex; align-items: center; gap: 8px; padding: 0 16px; }
.ntc__tabs { display: flex; gap: 18px; }
.ntc__tab { border: 0; background: transparent; padding: 4px 0; font: inherit; font-size: 13px; font-weight: 600; color: #20233d; cursor: pointer; }
.ntc__tab.is-on { color: #575cf6; }
.ntc__tab-n { font-style: normal; margin-left: 4px; }
.ntc__allread { margin-left: auto; min-height: 28px; padding: 4px 0; border: 0; border-radius: 8px; background: transparent; color: #575cf6; font:inherit; font-size:12px; cursor: pointer; }
.ntc__allread:disabled { color: #c4c5cd; cursor: default; }
.ntc__filters { display: flex; align-items: center; gap: 8px; padding: 10px 16px; border-bottom: 1px solid #e6e8f2; font-size: 12px; color: #4e5069; }
.ntc__filters label { position: absolute; clip-path: inset(50%); }
.ntc__filters select { width: 128px; border: 1px solid #e6e8f2; border-radius: 7px; padding: 5px 8px; background: white; color: #4e5069; font: inherit; }
.ntc__filters select:focus-visible { outline: 2px solid #575cf6; outline-offset: 2px; }
.ntc__list { max-height: min(580px, calc(100dvh - 260px)); overflow-y: auto; overscroll-behavior: contain; scrollbar-width: thin; }
.ntc__item { display: flex; gap: 9px; padding: 13px 16px; }
.ntc__item:hover { background: #f7f8fe; }
.ntc__item + .ntc__item { border-top: 1px solid #e6e8f2; }
.ntc__item.is-highlighted { background: #f4f4ff; box-shadow: inset 3px 0 #575cf6; outline: none; }
.ntc__item:not(.is-unread) .ntc-label { color: #7c7f99; }
.ntc__main { min-width: 0; flex: 1; }
.ntc__meta { display: flex; align-items: baseline; gap: 6px; flex-wrap: wrap; }
.ntc__meta time { margin-left: auto; font-size: 11.5px; color: #7c7f99; flex: none; }
.ntc__message { display: block; width: 100%; padding: 0; border: 0; background: transparent; text-align: left; font: inherit; cursor: pointer; }
.ntc__txt { display: block; margin: 3px 0 0; font-size: 12.5px; line-height: 1.72; color: #4e5069; overflow-wrap: anywhere; }
.ntc__txt b { color: #1a1b2e; font-weight: 600; }
.ntc__ops { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 1px; }
.ntc__op { display: inline-flex; align-items: center; gap:5px; min-height: 26px; padding: 0; border: 0; background: transparent; font: inherit; font-size: 12px; font-weight: 500; color: #575cf6; cursor: pointer; }
.ntc__op:hover { border-color: #575cf6; color: #4348db; background: #f7f8fe; }
.ntc__empty { padding: 30px 16px; text-align: center; }
.ntc__empty p { margin: 0; font-size: 12px; color: #737b9b; line-height: 1.7; }
.ntc__ft { display: flex; justify-content: space-between; border-top: 1px solid #e6e8f2; padding: 9px 16px; text-align: center; color: #7c7f99; font-size: 11.5px; }
.ntc__error { padding: 9px 16px; font-size: 12px; color: #c2701a; background: #fff2e6; }
.ntc__error button { border: 0; background: transparent; color: #4348db; font: inherit; margin-left: 8px; cursor: pointer; }
.ntc button:focus-visible { outline: 2px solid #575cf6; outline-offset: 2px; }
.ntc button:disabled { opacity: .6; cursor: not-allowed; }
.ntc__close{margin-left:auto;align-self:flex-start;border:0;background:transparent;color:#7c7f99;font:inherit;font-size:22px;line-height:24px;width:28px;height:28px;cursor:pointer}
.ntc__title{display:block;overflow-wrap:anywhere;margin:3px 0 0;font-size:13px;font-weight:650;line-height:1.6;color:#1a1b2e}
.ntc__plan{margin:3px 0 0;color:#7c7f99;font-size:12px;line-height:1.6;overflow:hidden;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow-wrap:anywhere}
</style>
