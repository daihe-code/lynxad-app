<template>
  <ReferenceModal class="add-material-dialog" :class="{ 'video-upload-dialog': source === 'UPLOAD' && type === 'VIDEO', 'picker-dialog': source === 'LIBRARY' || needsUploadFile, 'carousel-upload-dialog': localCarousel }" title="新增素材" :width="970" :busy="locked" @close="close">
    <template #header-extra><div class="current-product"><img v-if="product?.imageUrl" :src="product.imageUrl" alt="" /><span>当前商品<strong>{{ product?.name }}</strong></span></div></template>
    <div class="format-tabs" role="tablist" aria-label="新增素材类型"><button v-for="(label, key) in formats" :key="key" type="button" role="tab" :aria-selected="type === key" :disabled="locked" @click="chooseType(key)">{{ label }}</button></div>
    <div v-if="!localCarousel || !carouselForm.started" class="source-row"><span>添加方式</span><div class="source-options" role="group" aria-label="素材来源"><button v-for="(label, key) in availableSources" :key="key" type="button" :aria-pressed="source === key" :disabled="locked || key === 'AI' && generationBusy" @click="chooseSource(key)"><span class="radio-dot" />{{ label }}</button></div></div>
    <div v-if="source === 'AI'" class="ai-source"><ReferenceIcon name="sparkle" /><div><strong>我会结合商品信息，为当前商品新增 {{ generationUnit }}。</strong><p>{{ generationCharge }}</p></div></div>
    <div v-if="source === 'LIBRARY'" class="library-source">
      <form class="library-search" @submit.prevent="search">
        <div class="search-field">
          <button type="submit" :aria-label="searchLabel" :title="searchLabel" :disabled="locked || loading"><Search aria-hidden="true" /></button>
          <input v-model="query" :aria-label="searchLabel" :placeholder="searchLabel" :disabled="locked" />
        </div>
        <div class="scope-field">
          <select :value="scope === 'AUTO' ? 'RELATED' : scope" aria-label="商品关联范围" :disabled="locked || loading" @change="scopeChanged">
            <option value="RELATED">当前商品相关</option><option value="ALL">{{ allLabel }}</option>
          </select>
          <ReferenceIcon name="caret" />
        </div>
        <button type="button" :disabled="locked || loading" @click="refresh"><ReferenceIcon name="refresh" />刷新</button>
      </form>
      <p v-if="!loading && !loadError && items.length && relatedCount === 0 && scope === 'ALL'" class="hint">暂无明确关联当前商品的{{ kindLabel }}，可按名称搜索{{ allLabel }}。</p>
      <p v-else-if="!loading && !loadError && items.length" class="hint">{{ libraryHint }}</p>
      <div v-if="loading" class="library-state" role="status">正在加载{{ kindLabel }}…</div>
      <div v-else-if="loadError" class="library-state" role="alert"><p>{{ loadError }}</p><button type="button" :disabled="locked" @click="loadLibrary()">重试</button></div>
      <div v-else-if="!items.length" class="library-state"><p>暂无{{ kindLabel }}，可切换至“本地上传”。</p><button v-if="scope === 'RELATED'" type="button" :disabled="locked" @click="showAll">查看{{ allLabel }}</button><button type="button" :disabled="locked" @click="chooseSource('UPLOAD')">本地上传</button></div>
      <div v-else class="asset-grid" role="group" :aria-label="`${kindLabel}素材库`">
        <article v-for="item in items" :key="`${item.id}:${previewVersion}`" :class="{ selected: librarySelected?.id === item.id, 'carousel-card': type === 'CAROUSEL' }">
          <button type="button" class="asset-select" :aria-pressed="librarySelected?.id === item.id" :aria-label="`选择 ${item.filename}`" :disabled="locked" @click="librarySelected = item">
            <span class="asset-preview">
              <AssetThumbnail :item="item" :fit="type === 'VIDEO' ? 'contain' : 'cover'" />
              <span v-if="librarySelected?.id === item.id" class="selected-badge">已选中</span>
              <span class="check-mark" />
            </span>
            <strong :title="item.filename">{{ item.filename }}</strong>
            <span class="asset-meta" :title="createdDate(item.createdAt)">
              <span>{{ materialMeta(item) }}</span>
              <span v-if="type !== 'CAROUSEL'" class="source-badge">{{ item.source === 'LYNX' ? 'AI生成' : item.source === 'UPLOAD' ? '本地上传' : '千川素材' }}</span>
            </span>
          </button>
          <button type="button" class="preview-button" :aria-label="`预览 ${item.filename}`" :title="type === 'VIDEO' ? '播放预览' : type === 'CAROUSEL' ? '预览整套' : '查看大图'" :disabled="locked" @click="preview(item)">
            <ReferenceIcon v-if="type === 'VIDEO'" name="play" />
            <Search v-else aria-hidden="true" />
            <span v-if="type === 'CAROUSEL'">预览整套</span>
          </button>
        </article>
      </div>
      <nav v-if="!loadError && !loading && total > 0" class="library-pager" :aria-label="`${kindLabel}分页`">
        <span>共 {{ total }} {{ unit }} · 每页 {{ pageSize }} {{ unit }}</span>
        <div>
          <button type="button" :aria-label="`${kindLabel}上一页`" :disabled="locked || page <= 1" @click="changePage(page - 1)"><ReferenceIcon name="caret" /></button>
          <span aria-live="polite"><b>{{ page }}</b> / {{ totalPages }}</span>
          <button type="button" :aria-label="`${kindLabel}下一页`" :disabled="locked || page >= totalPages" @click="changePage(page + 1)"><ReferenceIcon name="caret" /></button>
        </div>
      </nav>
    </div>
    <LocalMaterialUpload v-if="uploadMounted" ref="uploader" v-show="source === 'UPLOAD'" :active="source === 'UPLOAD'" :type="type" :account-id="state.accountId" :busy="busy || awaiting || batchSaving" :added-asset-ids="addedAssetIds" :batch-saving="batchSaving" :attach-error="uploadAttachError" @upload-batch="uploadBatch = $event" @blocked="uploadBlocked = $event" @files-changed="localFileCount = $event" @carousel-state="carouselForm = $event" @select="localSelected = $event" />
    <div v-if="previewItem" ref="previewPanel" class="preview-panel"><div><strong>{{ previewItem.filename }}</strong><button type="button" aria-label="关闭素材预览" @click="previewItem = undefined">关闭预览</button></div><CarouselLibraryPreview v-if="previewItem.type === 'CAROUSEL'" :key="previewItem.id" :id="previewItem.carouselId" @ready="scrollPreview" /><video controlslist="nodownload" @contextmenu.prevent v-else-if="previewItem.type === 'VIDEO' && previewUrls?.playUrl" :key="previewItem.id" :src="assetUrl(previewUrls.playUrl)" :poster="assetUrl(previewUrls.posterUrl)" controls autoplay preload="metadata" @loadedmetadata="scrollPreview" @error="previewFailed" /><img @contextmenu.prevent v-else-if="imagePreviewUrl" :key="previewItem.id" :src="assetUrl(imagePreviewUrl)" :alt="previewItem.filename" @load="scrollPreview" /><p v-else class="hint">此素材暂不可预览，请刷新后重试。</p><p v-if="previewError" class="error">{{ previewError }}</p></div>
    <p v-if="imageSpecError" class="error" role="alert">{{ imageSpecError }}</p><p v-if="(uploadBatchMode || localCarousel) && uploadAttachError || submitError" class="error" role="alert">{{ (uploadBatchMode || localCarousel) && uploadAttachError || submitError }}</p>
    <template #footer>
      <template v-if="localCarousel">
        <template v-if="carouselForm.started">
          <span class="carousel-summary"><ReferenceIcon name="info" />{{ carouselForm.added ? '新增图文已加入当前商品，确认素材后再发布投放。' : '已有素材会保留，请勿重复创建' }}</span>
          <template v-if="carouselForm.added"><button type="button" class="secondary carousel-more" :disabled="locked" @click="continueCarousel">继续新增</button><button type="button" class="primary" :disabled="locked" @click="close">完成，返回素材列表</button></template>
          <template v-else><button v-if="!locked && !localSelected" type="button" class="secondary" @click="editCarousel">返回修改</button><button type="button" class="primary" :disabled="locked || !(localSelected || carouselForm.canCreate)" @click="localSelected ? retryCarouselAdd() : uploader?.createLocalCarousel()">{{ locked ? '创建中…' : localSelected ? '重试添加图文' : carouselForm.canCreate ? '重试创建图文' : '创建中…' }}</button></template>
        </template>
        <template v-else><span class="carousel-summary"><ReferenceIcon name="info" />{{ carouselForm.summary }}</span><button type="button" class="secondary" :disabled="locked" @click="close">取消</button><button type="button" class="primary" :disabled="locked || !carouselForm.canCreate" @click="uploader?.createLocalCarousel()">{{ carouselForm.processing ? '上传中…' : '创建并添加图文' }}</button></template>
      </template>
      <template v-else-if="uploadBatchMode">
        <span class="selection-count">{{ uploadBatch.addedCount === uploadBatch.count ? `成功添加 ${uploadBatch.addedCount} ${uploadUnit}` : `已就绪 ${uploadBatch.readyCount}/${uploadBatch.count} ${uploadUnit}` }}</span>
        <button v-if="uploadBatch.processing" type="button" class="secondary" :disabled="busy || batchSaving || stoppingUploads" @click="stopUploads">{{ stoppingUploads ? '停止中…' : '停止未完成任务' }}</button>
        <button v-else type="button" class="secondary" :class="{ 'upload-more-link': type === 'VIDEO' }" :disabled="locked || !!uploadAttachError" @click="continueUploads">继续上传</button>
        <button type="button" class="primary" :disabled="locked || stoppingUploads" @click="uploadAttachError ? retryUploadAdd() : close()">{{ batchSaving ? '添加中…' : uploadBatch.processing || stoppingUploads ? '处理中…' : uploadAttachError ? '重试添加' : '完成，返回素材列表' }}</button>
      </template>
      <template v-else>
        <span v-if="needsUploadFile" class="selection-count">请选择要上传的{{ kindLabel }}</span>
        <span v-else-if="source === 'LIBRARY'" class="selection-count library-count" aria-live="polite">已选 <b>{{ selected ? 1 : 0 }}</b> {{ unit }}{{ kindLabel }}</span>
        <button type="button" class="secondary" :disabled="locked" @click="close">取消</button>
        <button v-if="!needsUploadFile" type="button" class="primary" :disabled="locked || !canSubmit" @click="submit">{{ busy || awaiting ? '提交中…' : source === 'AI' ? generationButton : `添加所选${kindLabel}` }}</button>
      </template>
    </template>
  </ReferenceModal>
</template>
<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue';
import { Search } from '@element-plus/icons-vue';
import ReferenceModal from '../reference/ReferenceModal.vue';
import ReferenceIcon from '../reference/ReferenceIcon.vue';
import LocalMaterialUpload from './LocalMaterialUpload.vue';
import CarouselLibraryPreview from './CarouselLibraryPreview.vue';
import type { CarouselFormState } from './CarouselLocalUpload.vue';
import AssetThumbnail from '@/pages/creatives/AssetThumbnail.vue';
import { assetUrl } from '@/pages/creatives/assetFormat';
import { assetPreview, clearAssetPreviews, resolveAssetPreview } from '@/features/creative/assetPreviews';
import { materialMeta } from '@/features/creative/materialSources';
import { assetDate } from '@/features/creative/assetDates';
import { listLibraryFull, type LibraryItemVo } from '@/features/creative/creativeApi';
import type { CreationAdditionBody, CreationState, creationAdd } from '@/features/delivery/creationApi';
import { materialSelectionAccepted } from '@/features/delivery/materialSelection';
import { additionCharge, additionKinds } from '@/features/delivery/materialAdditionProgress';
import type { LocalUploadBatch, UploadBatchReceipt, UploadBatchState } from '@/features/creative/localUploadBatch';
type Format = CreationAdditionBody['type'];
type Source = 'AI' | 'LIBRARY' | 'UPLOAD';
const props = defineProps<{ state: CreationState; productId: string; initialType: Format; busy: boolean; generationBusy?: boolean; generationAllowed?: boolean; submissionError?: string }>();
const emit = defineEmits<{ close: []; generate: [body: CreationAdditionBody]; accepted: [requestId: string]; add: [body: Parameters<typeof creationAdd>[1]]; addUploads: [body: LocalUploadBatch, receipt: UploadBatchReceipt]; uploadBatchFinished: [] }>();
const formats: Record<Format, string> = { VIDEO: '视频', IMAGE: '商品卡图片', CAROUSEL: '图文' };
const sources: Record<Source, string> = { AI: '智能生成', LIBRARY: '从素材库选择', UPLOAD: '本地上传' };
const availableSources = computed<Partial<Record<Source, string>>>(() => props.generationAllowed === false
  ? { LIBRARY: sources.LIBRARY, UPLOAD: sources.UPLOAD } : sources);
const type = ref<Format>(props.initialType), source = ref<Source>(props.generationAllowed === false ? 'LIBRARY' : props.generationBusy ? 'UPLOAD' : 'AI');
const generationUnit = computed(() => additionKinds[type.value].quantity);
const generationCharge = computed(() => additionCharge(type.value));
const generationButton = computed(() => ({ VIDEO: '生成 1 条视频', IMAGE: '生成 1 张图片', CAROUSEL: '生成 1 套图文' })[type.value]);
const awaiting = ref(false), submitError = ref(''), requestId = ref(''), uploadBlocked = ref(false), uploadMounted = ref(!!props.generationBusy);
const uploader = ref<InstanceType<typeof LocalMaterialUpload>>();
const uploadUnit = computed(() => type.value === 'VIDEO' ? '个视频' : '张图片');
const addedAssetIds = ref<string[]>([]), batchSaving = ref(false), uploadAttachError = ref(''), stoppingUploads = ref(false);
const uploadBatch = ref<UploadBatchState>({ count: 0, readyCount: 0, addedCount: 0, stoppedCount: 0, processing: false, readyIds: [] });
const uploadBatchMode = computed(() => source.value === 'UPLOAD' && type.value !== 'CAROUSEL' && uploadBatch.value.count > 0);
const locked = computed(() => props.busy || awaiting.value || uploadBlocked.value || batchSaving.value || stoppingUploads.value || uploadBatchMode.value && uploadBatch.value.processing);
let alive = true;
function addReadyUploads() {
  if (type.value === 'CAROUSEL' || !uploadBatchMode.value || uploadBatch.value.processing || stoppingUploads.value || uploadBlocked.value || props.busy || batchSaving.value || uploadAttachError.value) return;
  const ids = uploadBatch.value.readyIds.filter(id => !addedAssetIds.value.includes(id));
  if (!ids.length) return;
  attachUploads(type.value, ids);
}
function attachUploads(format: LocalUploadBatch['type'], ids: string[]) {
  batchSaving.value = true;
  emit('addUploads', { productId: props.productId, type: format, assetIds: ids }, {
    added(id) { if (alive && !addedAssetIds.value.includes(id)) addedAssetIds.value.push(id); },
    done(error) { if (alive) { uploadAttachError.value = error || ''; batchSaving.value = false; } }
  });
}
watch([uploadBatch, source, type, () => props.busy, uploadBlocked, stoppingUploads], addReadyUploads, { flush: 'post' });
function retryUploadAdd() { uploadAttachError.value = ''; addReadyUploads(); }
async function stopUploads() { stoppingUploads.value = true; try { await uploader.value?.stopUploads(); } finally { stoppingUploads.value = false; } }
function continueUploads() { if (!locked.value) uploader.value?.continueUploads(); }
const product = computed(() => props.state.products.find(p => p.qcProductId === props.productId));
const kindLabel = computed(() => ({ VIDEO: '视频', IMAGE: '图片', CAROUSEL: '图文' })[type.value]);
const searchLabel = computed(() => `搜索${kindLabel.value}名称`);
const unit = computed(() => ({ VIDEO: '条', IMAGE: '张', CAROUSEL: '套' })[type.value]);
const libraryHint = computed(() => ({
  VIDEO: '点击播放按钮可预览，选择视频后添加至当前商品。',
  IMAGE: '点击放大镜可看大图，选择图片后添加至当前商品。',
  CAROUSEL: '先预览整套图文，再选择添加至当前商品。',
})[type.value]);
const allLabel = computed(() => `全部${kindLabel.value}`);
const query = ref(''), scope = ref<'AUTO' | 'RELATED' | 'ALL'>('AUTO'), relatedCount = ref<number>(), page = ref(1), total = ref(0), items = ref<LibraryItemVo[]>([]);
const loading = ref(false), loadError = ref(''), librarySelected = ref<LibraryItemVo>(), localSelected = ref<LibraryItemVo>();
const pageSize = 6, totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)));
const selected = computed(() => source.value === 'LIBRARY' ? librarySelected.value : source.value === 'UPLOAD' ? localSelected.value : undefined);
const localFileCount = ref(0);
const localCarousel = computed(() => source.value === 'UPLOAD' && type.value === 'CAROUSEL');
const carouselForm = ref<CarouselFormState>({ canCreate: false, processing: false, created: false, started: false, added: false, summary: '请填写图文名称，并添加图片和音频；本地文件选中后自动上传。' });
const needsUploadFile = computed(() => source.value === 'UPLOAD' && type.value !== 'CAROUSEL' && localFileCount.value === 0);
const imageSpecError = computed(() => type.value === 'IMAGE' && selected.value?.width && selected.value?.height && selected.value.width !== selected.value.height ? '商品卡图片须为 1:1 方图，请裁切后上传或选择其他图片。' : '');
const canSubmit = computed(() => !!product.value && (source.value === 'AI' ? props.generationAllowed !== false && !props.generationBusy : !!selected.value && !imageSpecError.value && (source.value !== 'LIBRARY' || !loading.value && !loadError.value)));
const previewItem = ref<LibraryItemVo>(), previewError = ref(''), previewVersion = ref(0);
const previewPanel = ref<HTMLElement>();
const previewUrls = computed(() => previewItem.value ? assetPreview(previewItem.value) : undefined);
const imagePreviewUrl = computed(() => previewUrls.value?.posterUrl || (previewItem.value?.type === 'IMAGE' ? previewUrls.value?.playUrl : ''));
async function scrollPreview() {
  await nextTick();
  // Wait for the loaded media and the dialog to finish their layout.
  await new Promise<void>(resolve => requestAnimationFrame(() => resolve()));
  const panel = previewPanel.value, body = panel?.closest<HTMLElement>('.reference-modal__body');
  if (!panel || !body) return;
  const bounds = body.getBoundingClientRect(), scale = bounds.height / body.offsetHeight || 1;
  body.scrollTo({ top: body.scrollTop + (panel.getBoundingClientRect().top - bounds.top) / scale, behavior: 'instant' });
}
async function preview(item: LibraryItemVo) {
  previewError.value = ''; previewItem.value = item;
  await scrollPreview();
  if (item.type !== 'CAROUSEL' && !assetPreview(item).posterUrl && !assetPreview(item).playUrl) {
    await resolveAssetPreview(item);
    if (previewItem.value?.id === item.id) await scrollPreview();
  }
}
async function previewFailed() { const item = previewItem.value; if (item && assetPreview(item).source === 'ORIGINAL' && await resolveAssetPreview(item) && assetPreview(item).playUrl) return; previewError.value = '素材暂不可预览，请刷新后重试。'; }
function createdDate(value: string | null) { return assetDate(value); }
let loadNumber = 0, submissionSource: Source = 'AI', submissionKey = '';
let submissionStarted = false;
async function loadLibrary(keepSelection = false) {
  const number = ++loadNumber; loading.value = true; loadError.value = '';
  if (!keepSelection) librarySelected.value = undefined;
  try {
    const result = await listLibraryFull({ type: type.value, q: query.value.trim(), page: page.value, pageSize, selectable: true, accountId: props.state.accountId, productId: props.productId, productScope: scope.value }, { headers: { 'X-Quiet-Request': 'true' } });
    if (number !== loadNumber) return;
    total.value = result.pageInfo?.total ?? result.items.length; relatedCount.value = result.relatedCount;
    if (scope.value === 'AUTO') scope.value = result.productScope || 'ALL';
    if (page.value > totalPages.value) { page.value = totalPages.value; await loadLibrary(keepSelection); return; }
    items.value = result.items;
    const updated = items.value.find(item => item.id === librarySelected.value?.id); if (updated) librarySelected.value = updated;
  } catch { if (number === loadNumber) { loadError.value = `暂时无法加载${kindLabel.value}，请重试。`; items.value = []; total.value = 0; librarySelected.value = undefined; } }
  finally { if (number === loadNumber) loading.value = false; }
}
async function refresh() { clearAssetPreviews(items.value); previewVersion.value++; previewItem.value = undefined; await nextTick(); await loadLibrary(); }
function search() { if (locked.value) return; page.value = 1; previewItem.value = undefined; void loadLibrary(); }
function scopeChanged(event: Event) { scope.value = (event.target as HTMLSelectElement).value as 'RELATED' | 'ALL'; search(); }
function showAll() { scope.value = 'ALL'; query.value = ''; search(); }
function changePage(value: number) { if (locked.value || loading.value || value < 1 || value > totalPages.value) return; page.value = value; void loadLibrary(true); }
function chooseSource(value: Source) { if (locked.value || source.value === value || value === 'AI' && (props.generationBusy || props.generationAllowed === false)) return; source.value = value; previewItem.value = undefined; submitError.value = ''; if (value === 'UPLOAD') uploadMounted.value = true; }
function chooseType(value: Format) { if (locked.value || type.value === value) return; type.value = value; librarySelected.value = undefined; localSelected.value = undefined; previewItem.value = undefined; scope.value = 'AUTO'; relatedCount.value = undefined; query.value = ''; page.value = 1; submitError.value = ''; }
watch([source, type], () => { ++loadNumber; if (source.value === 'LIBRARY') void loadLibrary(); }, { immediate: true });
watch([() => props.generationAllowed, locked], ([allowed, busy]) => {
  if (allowed === false && source.value === 'AI' && !busy) chooseSource('LIBRARY');
});
watch([() => props.state, () => props.busy, () => props.submissionError], () => {
  if (awaiting.value && props.busy) submissionStarted = true;
  const accepted = submissionSource === 'AI' ? props.state.generationAdditions?.some(r => r.id === requestId.value)
    : materialSelectionAccepted(submissionStarted, props.busy, props.submissionError);
  if (!awaiting.value && !(requestId.value && submissionSource === 'AI' && accepted)) return;
  if (accepted) {
    if (submissionKey) sessionStorage.removeItem(submissionKey);
    if (submissionSource === 'AI') emit('accepted', requestId.value);
    emit('close');
  }
  else if (!props.busy) { awaiting.value = false; submitError.value = props.submissionError || '提交状态暂未确认，请稍后重试。已选内容会保留。'; }
});
function addReadyCarousel() {
  const id = localSelected.value?.carouselId;
  if (localCarousel.value && id && !locked.value && !uploadAttachError.value && !addedAssetIds.value.includes(id)) attachUploads('CAROUSEL', [id]);
}
watch([localSelected, () => carouselForm.value.processing, () => props.busy, uploadBlocked], addReadyCarousel, { flush: 'post' });
function retryCarouselAdd() { uploadAttachError.value = ''; addReadyCarousel(); }
function continueCarousel() { if (!locked.value && carouselForm.value.added) { localSelected.value = undefined; uploadAttachError.value = ''; uploader.value?.resetLocalCarousel(); } }
function editCarousel() { if (!locked.value) { localSelected.value = undefined; uploadAttachError.value = ''; uploader.value?.editLocalCarousel(); } }
watch(() => carouselForm.value.started, async () => { await nextTick(); uploader.value?.$el.closest('.reference-modal__body')?.scrollTo({ top: 0, behavior: 'instant' }); });
function close() { if (!locked.value) { if (addedAssetIds.value.length) emit('uploadBatchFinished'); emit('close'); } }
function submit() {
  if (locked.value || !canSubmit.value) return;
  awaiting.value = true; submitError.value = ''; submissionStarted = false; submissionSource = source.value;
  if (source.value === 'AI') {
    const body = { productId: props.productId, type: type.value, description: '' };
    submissionKey = `creation-addition:${props.state.planId}:${JSON.stringify(body)}`;
    const pending = sessionStorage.getItem(submissionKey);
    requestId.value = pending && !props.state.generationAdditions?.some(r => r.id === pending) ? pending : crypto.randomUUID();
    sessionStorage.setItem(submissionKey, requestId.value); emit('generate', { ...body, requestId: requestId.value });
  } else {
    const item = selected.value!;
    emit('add', { productId: props.productId, type: type.value, addedVia: source.value, ...(type.value === 'VIDEO' ? { videoAssetId: item.assetId } : type.value === 'IMAGE' ? { imageAssetIds: [item.assetId!] } : { carouselId: item.carouselId }) });
  }
}
onUnmounted(() => { alive = false; ++loadNumber; });
</script>
<style scoped>
.add-material-dialog { grid-template-columns: minmax(0, 1fr); }
.add-material-dialog :deep(.reference-modal__box) {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  padding: 22px 39px 14px;
  border-radius: 20px;
  font-size: 14px;
  line-height: 1.5;
}
.add-material-dialog :deep(.reference-modal__body) {
  overflow-y: auto;
  min-height: 0;
  overscroll-behavior: contain;
  margin: 19px 0 8px;
}
.add-material-dialog :deep(header), .add-material-dialog :deep(footer) { flex-shrink: 0; align-items: center; }
.picker-dialog :deep(.reference-modal__box) { height: min(852px, 100dvh - 48px); }
.picker-dialog :deep(.reference-modal__body) { flex: 1; }
.add-material-dialog :deep(header) { gap: 28px; }
.add-material-dialog :deep(header h2) { font-size: 24px; font-weight: 700; white-space: nowrap; padding: 16px 32px 16px 0; border-right: 1px solid #d9d5ff; }
.add-material-dialog :deep(header button) { align-self: flex-start; margin: 6px 0 0 auto; color: #625e93; }
.add-material-dialog :deep(header button svg) { width: 22px; height: 22px; }
.current-product { display: flex; align-items: center; gap: 14px; flex: 1; min-width: 0; color: #696d88; }
.current-product img { width: 80px; height: 72px; object-fit: contain; border: 1px solid #dedaff; border-radius: 9px; flex-shrink: 0; background: #fff; }
.current-product span { min-width: 0; }
.current-product strong { font-size: 15px; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; color: #565180; font-weight: 500; margin-top: 4px; max-width: 320px; text-wrap: balance; }

.format-tabs { display: flex; background: #f1f1fc; border-radius: 10px; }
.format-tabs button { flex: 1; min-height: 48px; padding: 6px 4px; border: 1px solid transparent; border-radius: 7px; color: #565180; background: transparent; font-size: 15px; }
.format-tabs button[aria-selected=true] { border-color: #5b48ff; color: #171830; font-weight: 600; }
.source-row { display: flex; align-items: center; gap: 32px; margin: 25px 0; color: #252743; font-size: 15px; }
.source-row > span { font-size: 16px; flex-shrink: 0; width: 100px; font-weight: 600; }
.source-options { display: flex; flex-wrap: wrap; gap: 4px clamp(20px, 6vw, 76px); }
.source-options button { display: inline-flex; align-items: center; gap: 14px; min-height: 36px; color: #565180; white-space: nowrap; background: none; }
.source-options button[aria-pressed=true] { color: #5344ff; font-weight: 600; }
.radio-dot { width: 23px; height: 23px; border: 1.5px solid #a7a0ca; border-radius: 50%; flex-shrink: 0; }
.source-options button[aria-pressed=true] .radio-dot { border: 6px solid #5846ff; background: white; }
.ai-source { display: flex; align-items: center; gap: 16px; padding: 20px 24px; border-radius: 12px; background: linear-gradient(110deg,#f2f0ff,#eeecff); color: #38316a; }
.ai-source > svg { width: 32px; height: 32px; flex-shrink: 0; color: #5b48ff; }
.ai-source strong { font-size: 15px; font-weight: 600; line-height: 1.7; }
.ai-source p { margin: 5px 0 0; color: #696485; line-height: 1.6; }

.hint { margin: 11px 0; color: #656b92; line-height: 21px; }
.library-search { display: flex; align-items: center; gap: 12px; color: #505683; font-size: 15px; }
.library-search button { display: inline-flex; align-items: center; justify-content: center; gap: 9px; min-height: 44px; padding: 0 14px; color: #5044f4; white-space: nowrap; }
.library-search svg { width: 20px; height: 20px; }
.search-field { display: flex; min-width: 0; flex: 1; position: relative; }
.search-field button { position: absolute; left: 0; width: 50px; padding: 0; color: #62688f; }
.search-field button:hover { color: #5147e6; }
.search-field svg { width: 22px; height: 22px; }
.search-field input, .scope-field select { width: 100%; height: 44px; padding: 0 14px; border: 1px solid #d6d9f2; border-radius: 8px; font: inherit; background: white; }
.search-field input { min-width: 0; padding-left: 50px; }
.search-field input::placeholder { color: #858aa6; }
.scope-field { width: 154px; position: relative; }
.scope-field select { padding-right: 34px; appearance: none; cursor: pointer; }
.scope-field svg { pointer-events: none; position: absolute; right: 12px; top: 50%; transform: translateY(-50%); }

/* 两行预览平分标题、筛选栏、卡片说明与分页之外的空间。 */
.asset-grid { --asset-preview-height: clamp(96px, calc(50dvh - 317px), 134px); display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px 12px; }
.asset-grid article { position: relative; min-width: 0; border: 1px solid #dee1f4; border-radius: 10px; background: white; }
.asset-grid article.selected { border-color: #5647ff; box-shadow: inset 0 0 0 .5px #5647ff; }
.asset-select { display: block; width: 100%; height: 100%; padding: 7px 9px; text-align: left; border-radius: inherit; color: #202342; }
.asset-preview { position: relative; display: block; height: var(--asset-preview-height); border-radius: 6px; overflow: hidden; background: #f5f5fa; }
.asset-select strong { display: block; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin: 6px 4px 2px; font-weight: 600; line-height: 21px; }
.asset-meta { display: flex; align-items: center; justify-content: space-between; gap: 4px; padding-left: 4px; font-size: 13px; color: #626a92; line-height: 19px; }
.source-badge { padding: 0 10px; color: #596088; background: #f1f2fb; font-size: 12px; white-space: nowrap; border-radius: 5px; }
.check-mark { position: absolute; top: 5px; right: 5px; border: 1.5px solid #8b90b6; border-radius: 50%; width: 22px; height: 22px; background: white; }
.selected .check-mark { border: 7px solid #5244ff; }
.selected-badge { position: absolute; left: 5px; top: 7px; color: white; background: #5345ff; border-radius: 5px; padding: 2px 9px; font-size: 12px; line-height: 19px; }
.preview-button { position: absolute; right: 14px; top: calc(var(--asset-preview-height) - 24px); width: 26px; height: 26px; display: flex; align-items: center; justify-content: center; background: #171728b3; color: white; border-radius: 50%; }
.preview-button svg { width: 16px; height: 16px; }
.carousel-card .preview-button { top: auto; bottom: 15px; width: auto; padding: 0 8px; gap: 5px; background: #f1f2ff; color: #484e89; border-radius: 7px; font-size: 12px; }
.carousel-card .asset-select strong, .carousel-card .asset-meta { margin-right: 94px; }
.library-state { min-height: 210px; display: flex; align-items: center; justify-content: center; gap: 12px; flex-wrap: wrap; align-content: center; color: #696d88; }
.library-state p { width: 100%; text-align: center; }
.library-state button { color: #5147e6; padding: 8px; border: 1px solid #dcd9ff; border-radius: 6px; }
.library-pager { display: grid; grid-template-columns: 1fr auto 1fr; align-items: center; gap: 8px; margin-top: 8px; color: #626a92; }
.library-pager > div { display: flex; align-items: center; gap: 20px; }
.library-pager b { color: #343957; font-weight: 600; }
.library-pager button { display: grid; place-items: center; width: 34px; height: 32px; border: 1px solid #d6d9f2; border-radius: 6px; color: #545786; }
.library-pager svg { width: 18px; height: 18px; transform: rotate(-90deg); }
.library-pager button:first-child svg { transform: rotate(90deg); }
.preview-panel { padding: 14px; border: 1px solid #e5e5f3; border-radius: 10px; margin-top: 16px; }
.preview-panel > div { display: flex; justify-content: space-between; align-items: center; gap: 12px; }
.preview-panel strong { overflow-wrap: anywhere; }
.preview-panel button { flex-shrink: 0; color: #5147e6; }
.preview-panel video, .preview-panel img { display: block; width: 100%; max-height: 280px; object-fit: contain; background: #f5f5fa; margin-top: 10px; }
.preview-panel video:fullscreen { width: 100%; height: 100%; max-height: none; margin: 0; }

.add-material-dialog :deep(footer) { border-top: 1px solid #dedff2; padding-top: 7px; }
.library-count { font-size: 16px; font-weight: 600; color: #202342; }
.library-count b { color: #5144ff; font-size: 21px; }
.selection-count, .carousel-summary { min-width: 0; margin-right: auto; color: #555978; }
.carousel-summary { display: flex; align-items: center; gap: 8px; }
.carousel-summary svg { width: 18px; height: 18px; flex-shrink: 0; }
.primary, .secondary { min-height: 42px; padding: 8px 20px; border-radius: 8px; border: 1px solid #dcd8fb; font-size: 15px; flex-shrink: 0; }
.primary { min-width: 144px; color: white; background: #5342ff; border-color: #5342ff; }
.secondary { min-width: 96px; color: #555978; background: white; }
.carousel-upload-dialog .carousel-more, .video-upload-dialog .upload-more-link { border-color: transparent; color: #5342ff; min-width: 0; }
button:disabled { opacity: .45; cursor: not-allowed; }
.error { color: #dc5966; line-height: 1.7; }
input:focus-visible, select:focus-visible, textarea:focus-visible, button:focus-visible { outline: 2px solid #8584ff; outline-offset: 2px; }

@media (max-width: 760px), (max-height: 830px) {
  .add-material-dialog :deep(.reference-modal__box) { padding: 20px 24px; }
  .add-material-dialog :deep(.reference-modal__body) { margin: 12px 0 8px; }
  .add-material-dialog :deep(header) { gap: 16px; }
  .add-material-dialog :deep(header h2) { font-size: 20px; padding: 12px 16px 12px 0; }
  .current-product img { width: 60px; height: 60px; }
  .source-row { gap: 18px; margin: 10px 0; }
  .source-row > span { width: auto; }
  .hint { margin: 7px 0; }
  .format-tabs button { min-height: 40px; }
  .library-search button { min-height: 38px; }
  .search-field input, .scope-field select { height: 38px; }
  .asset-grid { --asset-preview-height: clamp(96px, calc(50dvh - 285px), 134px); }
}
@media (max-width: 760px) {
  .asset-grid { --asset-preview-height: 128px; grid-template-columns: repeat(2, minmax(0,1fr)); }
  .source-options { column-gap: 20px; }
  .source-options button { gap: 8px; }
  .radio-dot { width: 18px; height: 18px; }
  .source-options button[aria-pressed=true] .radio-dot { border-width: 5px; }
  .add-material-dialog :deep(footer) { flex-wrap: wrap; }
}
@media (max-width: 639px) {
  .add-material-dialog { padding: 12px; }
  .add-material-dialog :deep(.reference-modal__box) { padding: 18px 16px; max-height: calc(100dvh - 24px); }
  .add-material-dialog :deep(header) { gap: 10px; flex-wrap: wrap; }
  .add-material-dialog :deep(header h2) { border: 0; padding: 0; }
  .add-material-dialog :deep(header button) { margin: 0 0 0 auto; }
  .current-product { order: 3; flex-basis: 100%; gap: 10px; }
  .current-product img { width: 48px; height: 48px; }
  .format-tabs button, .source-row { font-size: 14px; }
  .source-row { flex-direction: column; align-items: stretch; gap: 2px; }
  .source-options { gap: 4px 12px; }
  .source-options button { gap: 5px; }
  .ai-source { padding: 14px; gap: 10px; }
  .ai-source > svg { width: 26px; height: 26px; }
  .library-search { flex-wrap: wrap; gap: 8px; }
  .search-field { flex-basis: 100%; }
  .scope-field { flex: 1; }
  .asset-grid { gap: 8px; }
  .asset-select { padding: 6px; }
  .asset-meta { flex-wrap: wrap; }
  .carousel-card .asset-select { padding-bottom: 40px; }
  .carousel-card .asset-select strong, .carousel-card .asset-meta { margin-right: 0; }
  .carousel-card .preview-button { bottom: 7px; left: 8px; right: 8px; }
  .library-pager { display: flex; justify-content: space-between; flex-wrap: wrap; }
  .library-pager > div { gap: 8px; }
  .library-count { font-size: 14px; }
  .add-material-dialog :deep(footer) { gap: 8px; }
  .carousel-summary { flex-basis: 100%; }
  .primary, .secondary { min-width: 0; padding: 8px 12px; font-size: 14px; }
}
@media (max-width: 359px) {
  .asset-grid { grid-template-columns: minmax(0,1fr); }
  .selection-count { flex-basis: 100%; }
}
</style>
