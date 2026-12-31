<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { useUserStore } from '@/stores/user';
import { useAdvertisingAccountsStore } from '@/stores/advertisingAccounts';
import { creationProducts, type CreationProduct } from '@/features/delivery/creationApi';
import { studio, type StudioMode, type Script, type Job, type Reference, type Summary, type Estimate } from '@/features/creative/studioApi';

const emit = defineEmits<{ close: []; saved: [] }>();
const user = useUserStore(), accounts = useAdvertisingAccountsStore();
const binding = computed(() => accounts.selectedAccount?.status === 'ACTIVE' && !accounts.error
  ? accounts.selectedAccount.accountId : '');
const aweme = computed(() => accounts.selectedAwemeId || '');
const ready = computed(() => user.paidAccess && !!binding.value && !!aweme.value);
const modes = { original: '商品直创', inspired: '借鉴爆款结构', custom: '自定义创意' };
const phases: Record<string, string> = {
  planning: '等待策划', drafting: '正在分析商品与设计分镜', ready: '待确认分镜',
  queued: '等待生成', submitting: '正在提交', polling: '正在生成视频', checking: '正在验收画面、声音和封面',
  settling: '正在核对积分', succeeded: '创作完成', cancelled: '已取消', review: '成片未通过验收',
  failed: '任务未完成', uncertain: '生成回执待核实', unverified: '积分用量待核实',
};
const history = ref<Summary[]>([]), products = ref<CreationProduct[]>([]), examples = ref<Reference[]>([]);
const selected = ref<CreationProduct>(), mode = ref<StudioMode>('original'), instruction = ref(''), caseId = ref('');
const seconds = ref(15), rights = ref(false), query = ref(''), page = ref(1), pages = ref(1);
const task = ref<Job>(), draft = ref<Script>(), choice = ref(0), estimate = ref<Estimate>();
const busy = ref(false), error = ref(''), showHistory = ref(false);
const cover = ref(0);
const total = computed(() => draft.value?.shots.reduce((n, shot) => n + shot.seconds, 0));
const possible = computed(() => selected.value && rights.value && (mode.value !== 'custom' || instruction.value.trim())
  && (mode.value !== 'inspired' || caseId.value));
const running = computed(() => ['planning','drafting','queued','submitting','polling','checking','settling'].includes(task.value?.phase || ''));
let timer: ReturnType<typeof setTimeout> | undefined, alive = true;
let priorBrief = '', priorRequest = '';
async function run(fn: () => Promise<void>) {
  if (busy.value || !alive) return;
  busy.value = true;
  error.value = '';
  try { await fn(); }
  catch (e) { error.value = e instanceof Error ? e.message : '暂时无法加载，请重试'; }
  finally { busy.value = false; }
}
async function search(p: number) {
  const result = await creationProducts(binding.value, aweme.value, {
    page: p, pageSize: 6, keyword: query.value.trim(), tab: 'ALL', unpromoted: false,
  });
  products.value = result.items;
  page.value = p;
  pages.value = Math.max(1, result.totalPages ?? Math.ceil(result.total / 6));
}
function choose(i: number) {
  const idea = task.value?.ideas?.[i];
  if (!idea) return;
  choice.value = i;
  draft.value = { title: idea.title, shots: idea.shots.map(s => ({ ...s })) };
}
watch(draft, () => { estimate.value = undefined; }, { deep: true, flush: 'sync' });
function stop() { clearTimeout(timer); }
function fresh() {
  stop();
  task.value = undefined;
  draft.value = undefined;
  showHistory.value = false;
  error.value = '';
  rights.value = false;
}
function records() {
  stop();
  void run(async () => {
    history.value = (await studio.history(binding.value)).items;
    showHistory.value = true;
  });
}
async function open(id: string) {
  stop();
  const data = await studio.detail(id);
  if (!alive) return;
  task.value = data;
  cover.value = data.coverIndex ?? 0;
  showHistory.value = false;
  if (data.phase === 'ready') choose(0);
  else draft.value = undefined;
  if (running.value) timer = setTimeout(() => void run(() => open(id)), 5000);
}
async function start() {
  if (!possible.value || !selected.value) return;
  const brief = { binding: binding.value, aweme: aweme.value, productId: selected.value.qcProductId,
    mode: mode.value, instruction: instruction.value.trim(), caseId: mode.value === 'inspired' ? caseId.value : '',
    seconds: seconds.value, rights: rights.value };
  const key = JSON.stringify(brief);
  if (priorBrief !== key) {
    priorRequest = crypto.randomUUID().replace(/-/g, '');
    priorBrief = key;
  }
  const { id } = await studio.start({ ...brief, requestId: priorRequest });
  await open(id);
  priorBrief = '';
}
async function quote() {
  if (!task.value || !draft.value) return;
  estimate.value = await studio.quote(task.value.id, choice.value, draft.value);
}
async function submit() {
  const id = task.value?.id;
  if (!id || !estimate.value) return;
  await studio.confirm(id, estimate.value);
  estimate.value = undefined;
  await open(id);
}
async function cancel() {
  if (!task.value) return;
  await studio.cancel(task.value.id);
  await open(task.value.id);
}
async function save() {
  if (!task.value) return;
  await studio.save(task.value.id, cover.value);
  task.value.saved = true;
  emit('saved');
}
function changeMode(value: StudioMode) {
  mode.value = value;
  if (value === 'inspired') void run(async () => {
    examples.value = (await studio.references(binding.value)).items;
    if (!examples.value.some(r => r.id === caseId.value)) caseId.value = '';
  });
}
watch([ready, binding, aweme], ([active], previous) => {
  if (previous?.[0]) { emit('close'); return; }
  if (active) void run(() => search(1));
}, { immediate: true });
onUnmounted(() => { alive = false; stop(); });
</script>

<template>
  <el-dialog :model-value="true" append-to-body width="min(960px, 96vw)" title="AI 创意工作台"
    :close-on-click-modal="false" align-center @close="emit('close')">
    <div class="studio">
      <div v-if="!user.paidAccess" class="demo">
        <b>创意示例 · 通勤鞋的第一天</b>
        <h2>从选品到成片，先看分镜再决定</h2>
        <div class="grid">
          <article><b>01　穿搭开场</b><p>全身入镜，展示鞋面与裤脚的搭配。</p></article>
          <article><b>02　动态细节</b><p>跟拍脚步，鞋跟落地与脚步声同步。</p></article>
          <article><b>03　款式收尾</b><p>镜头回到侧身全景，呈现鞋型和整体比例。</p></article>
        </div>
        <p>开通服务并授权账户后，可为自己的商品策划创意。生成视频前会先列出预计用量。</p>
        <router-link class="primary" to="/subscription" @click="emit('close')">查看服务套餐</router-link>
      </div>
      <div v-else-if="!ready" class="demo">
        <h2>{{ accounts.error || (accounts.loading ? '正在加载广告账户…' : '请选择已授权且有可用抖音号的千川账户') }}</h2>
        <p>商品和创作记录会按账户分别展示。</p>
        <button v-if="accounts.accounts.length && !binding" class="primary" @click="emit('close')">返回顶部选择账户</button>
        <router-link to="/accounts?tab=oauth" @click="emit('close')">管理广告账户与授权 →</router-link>
      </div>
      <template v-else>
        <nav>
          <button :class="{ current: !showHistory && !task }" :disabled="busy" @click="fresh">＋ 新建创意</button>
          <button :class="{ current: showHistory }" :disabled="busy" @click="records">创作记录</button>
          <span class="grow" />
          <small v-if="busy" role="status">处理中…</small>
          <small v-else>竖屏 9:16　·　720p　·　单条成片</small>
        </nav>
        <p v-if="error" role="alert">{{ error }}
          <button v-if="task" :disabled="busy" @click="run(() => open(task!.id))">刷新任务</button>
        </p>
        <template v-if="showHistory">
          <p v-if="!history.length" class="demo">这个账户还没有创作记录。</p>
          <button v-for="item in history" :key="item.id" class="item" :disabled="busy" @click="run(() => open(item.id))">
            <div class="grow"><b>{{ item.name }}</b><p>{{ modes[item.mode] }} · {{ item.seconds }} 秒 · {{ new Date(item.created * 1000).toLocaleString() }}</p></div>
            <strong>{{ phases[item.phase] }}　→</strong>
          </button>
        </template>
        <div v-else-if="!task" class="columns">
          <article>
            <h3>01　选择商品</h3>
            <form @submit.prevent="run(() => search(1))">
              <input v-model="query" class="grow" type="search" aria-label="商品名称或 ID" placeholder="商品名称或 ID" maxlength="100" />
              <button :disabled="busy">搜索</button>
            </form>
            <p v-if="!products.length && !busy">暂无匹配的可选商品，试试其他关键词。</p>
            <button v-for="p in products" :key="p.qcProductId" class="item" :disabled="busy || !(p.imageUrl || p.imageUrls?.length)"
              :aria-pressed="selected?.qcProductId === p.qcProductId" @click="selected = p; rights = false">
              <img v-if="p.imageUrl || p.imageUrls?.length" :src="p.imageUrl || p.imageUrls?.[0]" alt="" />
              <div class="grow"><b>{{ p.name }}</b><small>ID {{ p.qcProductId }}</small></div>
            </button>
            <footer>
              <button :disabled="busy || page <= 1" @click="run(() => search(page - 1))">上一页</button>
              {{ page }} / {{ pages }}
              <button :disabled="busy || page >= pages" @click="run(() => search(page + 1))">下一页</button>
            </footer>
          </article>
          <article>
            <h3>02　确定创作方向</h3>
            <p class="hint">{{ selected ? '已选：' + selected.name : '先从商品列表选择一款商品' }}</p>
            <nav>
              <button v-for="(name, key) in modes" :key="key" :disabled="busy" :aria-pressed="mode === key" @click="changeMode(key)">{{ name }}</button>
            </nav>
            <template v-if="mode === 'inspired'">
              <p>只借鉴叙事结构，不复制画面或原台词。</p>
              <select v-if="examples.length" v-model="caseId" aria-label="参考案例">
                <option value="">选择参考案例</option>
                <option v-for="e in examples" :key="e.id" :value="e.id">{{ e.category }} · {{ e.beats.hook }}</option>
              </select>
              <p v-else-if="!busy">暂无可借鉴的案例，可选商品直创或自定义创意。</p>
              <template v-for="e in examples" :key="e.id"><p v-if="e.id === caseId">{{ e.beats.product_role }} → {{ e.beats.ending }}</p></template>
            </template>
            <label>创意说明{{ mode === 'custom' ? '（必填）' : '（选填）' }}
              <textarea v-model="instruction" maxlength="400" rows="4" :disabled="busy" placeholder="例如：面向上班族，开场展示完整通勤穿搭，再跟拍鞋跟落地的细节。" />
            </label>
            <nav>视频时长
              <button v-for="n in [15,22,30]" :key="n" :disabled="busy" :aria-pressed="seconds === n" @click="seconds = n">{{ n }} 秒</button>
            </nav>
            <label><input v-model="rights" type="checkbox" :disabled="busy" /> 我有权使用所选商品、图片及创意资料</label>
            <footer><small>先看方案，确认后才生成视频</small>
              <button class="primary" :disabled="busy || !possible" @click="run(start)">策划创意 →</button>
            </footer>
          </article>
        </div>
        <article v-else>
          <h3>{{ task.name }}</h3>
          <p>{{ modes[task.mode] }} · {{ task.seconds }} 秒　<strong role="status">{{ phases[task.phase] }}</strong></p>
          <template v-if="draft">
            <p v-if="task.facts?.length" class="hint">商品特征：{{ task.facts.join(' · ') }}</p>
            <div class="grid">
              <button v-for="(idea, i) in task.ideas" :key="i" :aria-pressed="choice === i" :disabled="busy" @click="i !== choice && choose(i)">
                <b>0{{ i+1 }}　{{ idea.angle }}</b><p>{{ idea.reason }}</p>
              </button>
            </div>
            <label>投放标题 · 10–50 字
              <input v-model="draft.title" maxlength="50" :disabled="busy" />
            </label>
            <div v-for="(shot, i) in draft.shots" :key="i" class="shot">
              <label>镜 {{ i+1 }} · 秒<input v-model.number="shot.seconds" type="number" min="1" max="30" :disabled="busy" /></label>
              <label>画面与动作<textarea v-model="shot.visual" maxlength="280" rows="3" :disabled="busy" /></label>
              <label>口播 · {{ shot.voice.length }} / {{ Math.min(100, shot.seconds * 5) }}
                <textarea v-model="shot.voice" maxlength="100" rows="3" placeholder="留空即无口播" :disabled="busy" />
              </label>
            </div>
            <p v-if="estimate" class="hint">预计最多 {{ estimate.points }} 积分，按实际成片计量。请核对分镜与商品信息，报价至 {{ new Date(estimate.expires * 1000).toLocaleTimeString() }} 有效。</p>
            <footer>
              <small>分镜共 {{ total }} / {{ task.seconds }} 秒 · 切换方案将重置编辑</small>
              <button :disabled="busy || total !== task.seconds" @click="run(quote)">核对积分</button>
              <button v-if="estimate" class="primary" :disabled="busy" @click="run(submit)">确认生成 1 条视频</button>
            </footer>
          </template>
          <div v-else-if="task.delivery" class="result">
            <video :src="task.delivery.video_url" :poster="task.delivery.covers[cover]" controls controlslist="nodownload" @contextmenu.prevent />
            <div>
              <h2>{{ task.script?.title }}</h2>
              <p v-if="task.settled != null">实际消耗 {{ task.settled }} 积分</p>
              <h3>{{ task.saved || task.coverIndex != null ? '已选封面' : '选择视频封面' }}</h3>
              <nav>
                <button v-for="(url, i) in task.delivery.covers" :key="url" class="cover" :aria-pressed="cover === i"
                  :disabled="busy || task.coverIndex != null || task.saved" @click="cover = i">
                  <img :src="url" :alt="'封面 ' + (i + 1)" @contextmenu.prevent />
                </button>
              </nav>
              <p>保存后，在对应商品的投放草稿中从视频库选择，带入本次标题和封面。不会自动发布。</p>
              <button class="primary" :disabled="busy || task.saved" @click="run(save)">{{ task.saved ? '已保存到视频库' : '保存到视频库' }}</button>
            </div>
          </div>
          <div v-else class="demo">
            <p v-if="running">任务正在后台处理。可以关闭窗口，稍后从创作记录继续查看。</p>
            <p v-else-if="['uncertain','unverified'].includes(task.phase)">请保留任务编号并联系支持核实，不要重复提交。</p>
            <p v-else-if="task.phase === 'review'">未通过验收，不能保存到视频库。</p>
            <p v-else-if="task.phase === 'failed'">请检查商品图片与创作资料。如需帮助，请提供任务编号。</p>
            <small>任务编号 {{ task.id }}</small>
            <footer><button v-if="['planning','queued'].includes(task.phase)" :disabled="busy" @click="run(cancel)">取消排队</button></footer>
          </div>
        </article>
      </template>
    </div>
  </el-dialog>
</template>

<style scoped>
.studio {
  --accent: var(--el-color-primary, #5856ff);
  --tint: var(--el-color-primary-light-9, #efefff);
  --line: var(--el-border-color-lighter);
  background: var(--el-fill-color-lighter);
  color: var(--el-text-color-primary);
  border-radius: 14px; padding: 16px; max-height: 76dvh; overflow: auto; line-height: 1.6;
}
nav, form, footer, .item { display: flex; align-items: center; gap: 8px; }
nav, footer { flex-wrap: wrap; margin: 0 0 14px; }
footer { justify-content: flex-end; margin: 16px 0 0; }
.grow { flex: 1; min-width: 0; }
.columns, .grid, .shot, .result { display: grid; gap: 14px; }
.columns { grid-template-columns: minmax(0, .9fr) minmax(0, 1.1fr); }
.grid { grid-template-columns: repeat(auto-fit, minmax(200px, 1fr)); }
.shot { grid-template-columns: 74px 1.3fr 1fr; border-top: 1px solid var(--line); }
.result { grid-template-columns: minmax(180px, 32%) 1fr; align-items: center; gap: 24px; }
video { width: 100%; border-radius: 12px; aspect-ratio: 9/16; background: #131423; }
article, .demo { background: var(--el-bg-color); padding: 20px; border: 1px solid var(--line); border-radius: 14px; }
.demo { text-align: center; padding: 32px 16px; }
.demo h2 { margin: 8px 0 18px; font-size: 20px; }
h3 { font-size: 16px; margin: 0 0 14px; }
p, small { color: var(--el-text-color-regular); font-size: 13px; margin: 8px 0 14px; }
small { display: block; margin: 0; font-size: 12px; }
label { display: block; margin: 12px 0; font-size: 13px; }
input:not([type=checkbox]), textarea, select, button, a {
  border: 1px solid var(--line); border-radius: 8px; background: var(--el-bg-color);
  color: inherit; font: inherit; padding: 8px 10px; box-sizing: border-box;
}
input:not([type=checkbox]), textarea, select { display: block; width: 100%; margin-top: 5px; resize: vertical; }
form input:not([type=checkbox]) { margin: 0; }
button, a { cursor: pointer; font-size: 13px; font-weight: 600; display: inline-flex; align-items: center; justify-content: center; }
button:disabled { cursor: not-allowed; opacity: .55; }
button:hover:not(:disabled), button[aria-pressed=true], .current { border-color: var(--accent); color: var(--accent); background: var(--tint); }
.primary, .primary:hover:not(:disabled) { color: #fff; background: var(--accent); border-color: var(--accent); padding-inline: 16px; }
.item { text-align: left; width: 100%; margin-top: 8px; background: var(--el-bg-color); }
.cover { padding: 3px; }
.cover img { width: clamp(54px, 8vw, 90px); aspect-ratio: 9 / 16; border-radius: 5px; }
.cover[aria-pressed=true] { box-shadow: 0 0 0 2px var(--accent); opacity: 1; }
.item img { width: 46px; height: 46px; border-radius: 6px; object-fit: cover; }
.item b { display: block; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.grid button { text-align: left; display: block; padding: 14px; }
.grid p, .item p { font-weight: 400; margin: 4px 0 0; }
.hint, [role=alert] { padding: 10px 14px; border-radius: 8px; background: var(--tint); overflow-wrap: anywhere; }
strong, .demo > b { color: var(--accent); }
[role=alert] { color: var(--el-color-danger); }
@media (max-width: 760px) {
  .columns, .shot, .result { grid-template-columns: 1fr; gap: 6px; }
  .studio, article { padding: 10px; }
  .shot label { margin: 4px 0; }
  video { max-width: 220px; margin: auto; }
}
</style>
