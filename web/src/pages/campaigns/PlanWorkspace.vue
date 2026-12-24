<template>
  <div class="campaign-reference creative-workspace wizard plan-workspace" :class="{ 'plan-workspace--view': !editing, 'plan-workspace--audit': step === 4 && (auditResult || deliveryResult || pausedResult || terminatedResult || completedResult) }">
    <div v-if="loading" class="workspace-loading" role="status">正在加载计划…</div>
    <div v-else-if="loadError" class="workspace-loading"><RequestFailureNotice :failure="loadFailure" :busy="loading" @retry="load" /><router-link to="/campaigns">返回投放列表</router-link></div>
    <div v-else-if="plan" ref="workspaceContent" class="plan-workspace__content"
      :tabindex="editing ? undefined : 0" :role="editing ? undefined : 'region'"
      :aria-label="editing ? undefined : '投放计划详情'">
      <div v-if="!draftEditor" class="workspace-feedback container-page">
        <PlanReviewNotice v-if="!(step === 4 && auditResult)" :plan="plan" auto-read @updated="plan = $event" />
        <RequestFailureNotice :failure="contextFailure" context="历史计划的抖音号与商品信息暂未补全。" :busy="loading" @retry="load" />
      </div>

      <KeepAlive v-if="contentDraftId" :max="1">
        <Create v-if="contentDraftId && (step === 1 || step === 3)" :key="contentDraftId" :ref="rememberContentEditor" :initial-plan-id="contentDraftId" :published-edit-target="plan.planId" :initial-step="step" :initial-material-product="contentTitleProduct" :initial-addition-id="contentAdditionId" :initial-material-tab="contentTitleEditing ? contentMaterialTab : undefined" :adjust-products-on-open="adjustProductsOnOpen" published-workspace :on-published-saved="finishContentSave" @navigate="navigate" />
      </KeepAlive>
      <Create v-if="draftEditor" :key="plan.planId" :initial-plan-id="plan.planId" :initial-step="draftInitialStep" />
      <template v-else-if="showWorkspaceFrame">
        <CreationFrame :transfer="transferring" :step="step" :reached-step="reachedStep" :max-step="plan.qcPlanId || archivedPlan || plan.status === 'SUBMITTING' || submissionPhase === 'FAILED' ? 4 : creationReachedStep(creation,step)" :account="account" :account-chips="accountChips" :result-state="step === 4 && (submissionPhase === 'FAILED' || plan.status === 'REJECTED') ? 'warning' : undefined" :result-label="plan.status === 'REJECTED' ? '审核未通过' : undefined" navigable :navigation-disabled="saving || resultActionBusy" @navigate="navigate" />
        <CreateProductsStep v-if="step === 1" :products="products" :selected="products" :loaded="true" :load-error="false" :saving="saving || materialBusy" :account="account" :accounts="[]" :account-chips="accountChips" :total="products.length" :basic-analysis="creation?.basicAnalysis" :allow-adjustment="productAdjustmentAvailable" :adjustment-blocked-reason="productAdjustmentBlockedReason" :selection-locked="editing && selectionLocked" @adjust="startContentEdit" :content-editing="!!plan.qcPlanId" read-only embedded />
        <CreateGoalStep
          v-else-if="step === 2"
          :budget="budget" @update:budget="updateBudget" v-model:roi="roi" v-model:duration="duration" v-model:start="start" v-model:end="end"
          :mode="bidType" :saving="saving" :read-only="!editing || !canEdit || transferring && transferPending"
          settings-only embedded :allow-mode-change="transferring && !!transferAllowed"
          :disabled-mode="transferring ? plan.smartBidType : undefined" :allow-schedule-change="editing && canEdit"
          :date-error="dateError || settingsFieldErrors.schedule || ''" :budget-error="visibleBudgetError"
          budget-warn="" :roi-error="roiError || settingsFieldErrors.roi || ''" :order-lo="0" :order-hi="0"
          :budget-options="budgetOptions(activeRecommendations)" :transfer="transferring"
          :estimate-roi-hint="estimates.roi" :estimate-orders-hint="estimates.orders"
          :estimate-status="budgetEstimateState(activeRecommendations, budget, transferring ? transferQuoteLoading : saving)"
          :budget-hint="budgetHint" :roi-hint="workspaceRoiHint" selection-warning="" :demo-mode="false"
          :account="account" :accounts="[]" :account-chips="accountChips"
          @mode="changeTransferMode" @retry-estimate="transferQuoteVersion++"
        />
        <template v-else-if="step === 3">
          <CreateMaterialsStep v-if="materialState" v-model:revision-source-id="revisionSourceId" :revision-submission="revisionSubmission" v-model:addition-progress-id="contentAdditionId" v-model:plan-name="name" :state="materialState" :busy="saving || materialBusy" :account="account" :account-chips="accountChips" read-only :addition-actions="productAdjustmentAvailable && !settingsBlocked && !selectionLocked" @add="addPublishedMaterial" @add-uploads="addPublishedUploads" @upload-batch-finished="finishPublishedUploads" @generate-addition="generatePublishedAddition" :material-actions="editing && !transferring && !archivedPlan && canEdit" :title-actions="productAdjustmentAvailable && (titleRewriteStart != null || !settingsBlocked && !selectionLocked)" @product-titles="saveProductTitles" @add-title="addPublishedTitle" :title-rewrite-start="titleRewriteStart" @regenerate-title="regenerateProductTitle" embedded @action="openMaterialAction" @resolve-version="resolveMaterialVersion" @retry-sync="retryVersionSync" :version-error="mediaFailure?.message" />
          <PublishedPlanMaterials v-else-if="plan.qcPlanId || archivedPlan" :key="plan.planId" :plan="plan" :products="products" :account="account" />
          <main v-else class="ad-main"><div class="container-page"><section class="panel"><div class="panel__pad"><h2 class="panel__title">投放素材</h2><p class="workspace-empty">当前计划暂无已保存的素材。</p></div></section></div></main>
          <main class="ad-main workspace-plan-settings"><div class="container-page"><section class="panel"><div class="panel__pad"><label for="workspace-plan-name">{{ transferring ? '转投计划名称' : '投放计划名称' }}</label><input id="workspace-plan-name" v-model="name" maxlength="30" :disabled="saving || !editing || !canEdit" aria-label="计划名称" /><p v-if="nameError || settingsFieldErrors.name" class="workspace-error" role="alert">{{ nameError || settingsFieldErrors.name }}</p></div></section></div></main>
        </template>
        <main v-else-if="completedResult" class="ad-main workspace-audit"><div class="container-page"><PlanCompletedResult :show-footer="false" :plan="plan" :aweme-name="account?.awemeName" @updated="plan = $event" /></div></main>
        <main v-else-if="terminatedResult" class="ad-main workspace-audit"><div class="container-page"><PlanTerminatedResult :show-footer="false" :plan="plan" :aweme-name="account?.awemeName" @updated="plan = $event" /></div></main>
        <main v-else-if="pausedResult" class="ad-main workspace-audit"><div class="container-page"><PlanPausedResult ref="pausedView" :show-footer="false" :read-only="!canEdit && !canRestoreArchived" inline-footer :restore-disabled="editing && (dirty || settingsBlocked || saving || materialBusy)" :plan="plan" :aweme-name="account?.awemeName" @updated="plan = $event" /></div></main>
        <main v-else-if="deliveryResult" class="ad-main workspace-audit"><div class="container-page"><PlanDeliveryResult ref="deliveryView" :show-footer="false" :read-only="!canEdit" inline-footer :pause-disabled="editing && (dirty || settingsBlocked || saving || materialBusy)" :plan="plan" :aweme-name="account?.awemeName" @updated="plan = $event" /></div></main>
        <main v-else-if="auditResult" class="ad-main workspace-audit"><div class="container-page"><PlanAuditResult :read-only="!editing || !canEdit" :show-footer="false" :plan="plan" :aweme-name="account?.awemeName" @updated="plan = $event" /></div></main>
        <main v-else-if="submissionPhase" class="ad-main workspace-submission" :class="{ 'workspace-submission--editing': editing }"><div class="container-page"><PlanSubmissionCard :phase="submissionPhase" :summary="submissionSummary" :error="creation?.publishError" :recovery="creation?.publishRecovery" @recover="recoverFailedPlan" @back="backToPlans" /></div></main>
        <main v-else class="ad-main"><div class="container-page"><section class="panel"><div class="panel__pad"><h2 class="panel__title">投放结果</h2><p class="panel__sub">{{ plan.rejectReason || '投放状态与效果以千川同步数据为准' }}</p><dl class="workspace-result"><div><dt>投放状态</dt><dd>{{ planStatusLabel(plan.status, plan.qcStatus) }}</dd></div><div><dt>投放时间</dt><dd>{{ plan.startDate || '—' }} 至 {{ publishedSchedule(plan).duration === 'long' ? '不限' : plan.endDate || '不限' }}</dd></div><div><dt>统计日期</dt><dd>{{ plan.statisticsDate || '—' }}{{ plan.historicalMetrics ? '（今日暂无报表，展示历史数据）' : '' }}</dd></div><div><dt>数据同步时间</dt><dd>{{ dateText(plan.snapshotTs) }}</dd></div></dl><PlanKpis :metrics="{ cost: plan.costYuan, gmv: plan.gmvYuan, roi: plan.roi, orders: plan.convert }" /><div class="workspace-analysis"><router-link class="panel__toggle" :to="`/campaigns/${plan.planId}/analysis`">查看投放效果分析<ReferenceIcon name="forward" /></router-link></div></div></section></div></main>
        <main v-if="editing && !transferring && (settingsPending || settingsFailure)" class="ad-main workspace-settings-feedback"><div class="container-page" aria-live="polite">
          <p v-if="settingsPending" role="status">正在确认保存结果。<button type="button" :disabled="saving || settingsChecking" @click="verifySettingsResult()">{{ settingsChecking ? '确认中…' : '查询结果' }}</button><button v-if="canAcceptCurrent" type="button" :disabled="saving || settingsChecking" @click="acceptCurrentSettings">采用当前设置</button></p>
          <p v-else-if="settingsFailure" class="workspace-error" role="alert">{{ settingsFailure.kind === 'CONFLICT' ? '本次未保存，请再次点击保存修改。' : settingsFailure.message }}</p>
        </div></main>
        <main v-if="transferring && (transferNotice || transferPending)" class="ad-main workspace-settings-feedback">
          <div class="container-page" aria-live="polite">
            <p v-if="transferNotice" :class="{ 'workspace-error': !transferPending }">{{ transferNotice }}</p>
            <button v-if="transferPending" class="transfer-feedback-action" type="button" :disabled="saving" @click="reconcileTransfer">{{ saving ? '核查中…' : '查询转投结果' }}</button>
            <button v-else-if="!transferContext" class="transfer-feedback-action" type="button" :disabled="saving" @click="load">重新加载</button>
          </div>
        </main>
      </template>
    </div>
    <CreationFooter v-if="!loading && !loadError && plan && showWorkspaceFrame && (step !== 4 || auditResult || deliveryResult || pausedResult || terminatedResult || completedResult || !submissionPhase || editing)"
      class="workspace-footer" :plan-name="name" :plan-status="plan.status" :qc-status="plan.qcStatus" :busy="saving || materialBusy || resultActionBusy" :show-draft-save="false" :hint="footerHint" @back="backToPlans">
      <template #previous>
        <button v-if="step > 1" class="btn-prev" type="button" :disabled="saving || materialBusy || resultActionBusy" @click="navigate(step - 1)">上一步</button>
      </template>
      <button v-if="!editing && step === 4 && deliveryView?.canPause" class="btn-prev btn-pause" type="button" :disabled="deliveryView.actionDisabled" @click="deliveryView.openPause()"><ReferenceIcon name="pause" />暂停投放</button>
      <button v-if="!editing && step === 4 && pausedView?.canRestore" class="btn-next-primary" type="button" :disabled="pausedView.actionDisabled" @click="pausedView.openRestore()"><ReferenceIcon name="play" />恢复投放</button>
      <button v-if="step < 4" :class="editing && canEdit ? 'btn-prev' : 'btn-next-primary'" type="button" :disabled="saving || materialBusy" @click="navigate(step + 1)">下一步</button>
      <button v-if="transferring && canEdit && !transferPending" class="btn-next-primary" type="button" :disabled="saving || settingsBlocked || !changedMode || !transferAllowed || !!transferResult?.platformTransferRequired || !!nameError || !!budgetError || !!roiError || !!dateError" @click="submitTransfer">{{ saving ? '转投中…' : '确认转投' }}</button>
      <button v-else-if="!transferring && editing && canEdit" class="btn-next-primary" type="button" :disabled="saving || settingsBlocked || (!dirty && !contentDraftId) || !!nameError || !!budgetError || !!roiError || !!dateError" @click="save">{{ saving ? '保存中…' : '保存修改' }}</button>
      <button v-if="editing" class="btn-cancel-edit" type="button" :disabled="saving || materialBusy" @click="backToPlans">{{ transferring ? '取消转投' : '取消修改' }}</button>
    </CreationFooter>
    <CreationActionDialog v-if="!loading && !loadError && plan && materialAction" :action="materialAction.kind" :error="mediaFailure?.message" :material="creation?.materials.find(m => m.id === materialAction?.id)" :busy="materialBusy" :retry-at="creation?.regenerationRetryAt" published @close="materialAction = undefined" @confirm="submitMaterialAction" />
  </div>
</template>

<script setup lang="ts">
import { addProductTitle, type TitleAddition, type TitleAdditionReceipt } from '@/features/delivery/titleAddition';
import { computed, onUnmounted, ref, watch } from 'vue';
import { persistUploadBatch, localUploadSelection, type LocalUploadBatch, type UploadBatchReceipt } from '@/features/creative/localUploadBatch';
import { useRoute, useRouter } from 'vue-router';
import { useRevisionDialog } from '@/features/delivery/useRevisionDialog';
import { useCreationActionNotices } from '@/features/delivery/useCreationActionNotices';
import { ElMessage, ElMessageBox } from 'element-plus';
import { canRebasePlan, rebasePlanInputs, type PlanEditInputs } from '@/features/delivery/planEditConflict';
import { readPlanEditStep, rememberPlanEditStep, resolvePlanWorkspaceStep, type PlanWorkspaceStep } from '@/features/delivery/planEditStep';
import { resumePublishedEdit } from '@/features/delivery/resumePublishedEdit';
import { conflictingSettings, savePlanSettingsWithRecovery, type SettingsField } from '@/features/delivery/planSettingsSave';
import { requestFailure, type ApiRequestError } from '@/api/apiErrors';
import RequestFailureNotice from '@/components/RequestFailureNotice.vue';
import { getPlan, updatePlanSettings, refreshPlanSettings, verifyPlanSettings, updateDraft, getPlanTransfer, getPlanTransferRecommendations, transferPlan, reconcilePlanTransfer, type PlanVo, type PlanTransferContext, type PlanTransferRequest, type PlanTransferResult } from '@/features/delivery/deliveryApi';
import { beginContentEdit, creationAdd, creationAddition, type CreationAdditionBody, creationGet, creationProductTitles, creationRegenerateTitle, creationFeedback, creationResolveVersion, creationRetrySync, type CreationProduct, type CreationState } from '@/features/delivery/creationApi';
import type { MaterialFeedback } from '@/features/creative/creativeApi';
import CreationActionDialog from './create/CreationActionDialog.vue';
import { budgetEstimateHints, budgetEstimateState, budgetOptions, recommendedBudget, recommendedRoi } from '@/features/delivery/creationRecommendations';
import { awemeLabels } from '@/features/identity/awemeLabels';
import { creationReachedStep } from '@/features/delivery/creationProgress';
import { productSelectionLocked } from '@/features/delivery/generationSelection';
import { publishedSchedule, publishedScheduleError } from '@/features/delivery/publishedSchedule';
import { listAccounts, type AccountVo } from '@/features/identity/oauthApi';
import { useUserStore } from '@/stores/user';
import { planStatusLabel } from '@/utils/labels';
import { dateText } from './reference/planPresentation';
import CreationFrame from './reference/CreationFrame.vue';
import CreationFooter from './create/CreationFooter.vue';
import ReferenceIcon from './reference/ReferenceIcon.vue';
import PlanKpis from './reference/PlanKpis.vue';
import PlanSubmissionCard from './components/PlanSubmissionCard.vue';
import { planSubmissionPhase, planSubmissionSummary } from '@/features/delivery/planSubmissionPresentation';
import { publishFailureLocation, type PublishFailureTarget } from '@/features/delivery/planPublishFailure';
import PlanReviewNotice from './components/PlanReviewNotice.vue';
import PlanAuditResult from './components/PlanAuditResult.vue';
import PlanDeliveryResult from './components/PlanDeliveryResult.vue';
import { hasPlanDeliveryResult } from '@/features/delivery/planDeliveryResult';
import PlanPausedResult from './components/PlanPausedResult.vue';
import { hasPlanPausedResult } from '@/features/delivery/planPausedResult';
import PlanTerminatedResult from './components/PlanTerminatedResult.vue';
import { hasPlanTerminatedResult } from '@/features/delivery/planTerminatedResult';
import PlanCompletedResult from './components/PlanCompletedResult.vue';
import PublishedPlanMaterials from './components/PublishedPlanMaterials.vue';
import { hasPlanCompletedResult } from '@/features/delivery/planCompletedResult';
import { hasPlanAuditResult } from '@/features/delivery/planReview';
import CreateProductsStep from './create/CreateProductsStep.vue';
import CreateGoalStep from './create/CreateGoalStep.vue';
import { budgetInputError, roiInputError, planNameError, budgetMinimum as minimumBudget, deliveryInputRules } from '@/features/delivery/inputValidation';
import CreateMaterialsStep from './create/CreateMaterialsStep.vue';
import Create from './Create.vue';
import './reference/reference.css';
import './reference/creative-workspace.css';
import './create/create-theme.css';

const props = defineProps<{ mode: 'view' | 'edit' | 'transfer' }>();
const route = useRoute(), router = useRouter(), user = useUserStore();
const contentTitleEditing=ref(false), contentTitleProduct=ref('');
const contentAdditionId = ref('');
const contentMaterialTab=ref<'VIDEO'|'IMAGE'|'CAROUSEL'|'TITLE'>('TITLE');
const contentDraftId=ref(''), adjustProductsOnOpen=ref(false);
watch(contentDraftId, id => { if (!id) contentAdditionId.value = ''; });
const titleRewriteStart=ref<import('@/features/delivery/creationApi').TitleRewriteTarget>();
const resumedContentStep=ref<1 | 3>();
let contentEditor: {savePublished:()=>Promise<boolean>} | undefined;
function rememberContentEditor(value:unknown){if(value)contentEditor=value as NonNullable<typeof contentEditor>;}
async function startContentEdit(){if(!plan.value||!productAdjustmentAvailable.value||settingsBlocked.value||selectionLocked.value||saving.value||materialBusy.value)return;saving.value=true;try{const result=await beginContentEdit(plan.value.planId);adjustProductsOnOpen.value=true;contentDraftId.value=result.planId;}catch(error){mediaFailure.value=requestFailure(error,{method:'POST'});}finally{saving.value=false;}}
async function editProductCopy(product:string,change:(state:CreationState)=>Promise<CreationState>,tab:'VIDEO'|'IMAGE'|'CAROUSEL'|'TITLE'='TITLE') {
  if(!plan.value||!productAdjustmentAvailable.value||settingsBlocked.value||selectionLocked.value||saving.value||materialBusy.value)return;
  materialBusy.value=true;mediaFailure.value=undefined;
  try{const draft=await beginContentEdit(plan.value.planId);await change(draft);contentTitleEditing.value=true;contentTitleProduct.value=product;contentMaterialTab.value=tab;adjustProductsOnOpen.value=false;contentDraftId.value=draft.planId;}
  catch(error){mediaFailure.value=requestFailure(error,{method:'POST'});}
  finally{materialBusy.value=false;}
}
function addPublishedMaterial(body:Parameters<typeof creationAdd>[1]) {return editProductCopy(body.productId,async s=>{const next=await creationAdd(s,body);notices.added(s,next);return next;},body.type as 'VIDEO'|'IMAGE'|'CAROUSEL');}
let pendingUploadDraft: CreationState | undefined;
async function addPublishedUploads(body: LocalUploadBatch, receipt: UploadBatchReceipt) {
  if (!plan.value || !productAdjustmentAvailable.value || settingsBlocked.value || selectionLocked.value || saving.value || materialBusy.value) { receipt.done('暂时无法添加素材，请稍后重试。'); return; }
  materialBusy.value = true; mediaFailure.value = undefined;
  try {
    pendingUploadDraft = pendingUploadDraft ? await creationGet(pendingUploadDraft.planId) : await beginContentEdit(plan.value.planId);
    contentTitleProduct.value = body.productId; contentMaterialTab.value = body.type;
    await persistUploadBatch(pendingUploadDraft, body.assetIds,
      (current, id) => creationAdd(current, { productId: body.productId, type: body.type, addedVia: 'UPLOAD', ...localUploadSelection(body.type, id) }),
      (id, next) => { notices.added(pendingUploadDraft!,next);pendingUploadDraft=next;receipt.added(id); });
    receipt.done();
  } catch (error) { mediaFailure.value = requestFailure(error, { method: 'POST' }); receipt.done(mediaFailure.value.message); }
  finally { materialBusy.value = false; }
}
function finishPublishedUploads() {
  if (!pendingUploadDraft) return;
  contentTitleEditing.value = true; adjustProductsOnOpen.value = false;
  contentDraftId.value = pendingUploadDraft.planId; pendingUploadDraft = undefined;
}
function generatePublishedAddition(body: CreationAdditionBody) {
  return editProductCopy(body.productId, async s => {
    const next = await creationAddition(s, body);
    notices.addition(next, body.requestId, contentAdditionId.value);
    return next;
  }, body.type);
}
async function addPublishedTitle(body:TitleAddition,receipt:TitleAdditionReceipt) {
  if(!plan.value||!productAdjustmentAvailable.value||settingsBlocked.value||selectionLocked.value||saving.value||materialBusy.value){receipt.done('暂时无法新增标题，请稍后重试。');return;}
  materialBusy.value=true;mediaFailure.value=undefined;
  try {
    const draft=await beginContentEdit(plan.value.planId),next=await addProductTitle(draft,{...body,requestId:receipt.requestId});
    notices.titleAdded(draft,next,body.productId,body.kind,body.source==='AI');
    receipt.done(undefined,body.source==='AI'?next.titleGeneration:undefined);
    if(body.source==='AI'&&next.titleGeneration?.status==='FAILED')return;
    contentTitleEditing.value=true;contentTitleProduct.value=body.productId;contentMaterialTab.value='TITLE';adjustProductsOnOpen.value=false;contentDraftId.value=next.planId;
  }catch(error){receipt.done(requestFailure(error,{method:'POST'}).message);}
  finally{materialBusy.value=false;}
}
function saveProductTitles(product:string,kind:'CUSTOM'|'CARD',titles:string[]){
  if(titleRewriteStart.value){ElMessage.info('正在打开编辑草稿，请稍后保存这条编辑。');return;}
  return editProductCopy(product,async s=>{const next=await creationProductTitles(s,product,kind,titles);notices.titlesEdited(s,next,product,kind);return next;});
}
async function regenerateProductTitle(product:string,kind:'CUSTOM'|'CARD',index:number,original:string){
  if(titleRewriteStart.value)return;
  titleRewriteStart.value={productId:product,kind,original};
  try {await editProductCopy(product,async s=>{const next=await creationRegenerateTitle(s,product,kind,index,original);notices.titleGenerated(next);return next;});}
  finally {titleRewriteStart.value=undefined;}
}
const plan = ref<PlanVo>(), creation = ref<CreationState>(), accounts = ref<AccountVo[]>([]);
const { revisionSourceId, revisionSubmission, submitRevision } = useRevisionDialog();
const notices=useCreationActionNotices(creation,undefined,revisionSourceId);
const auditResult = computed(() => hasPlanAuditResult(plan.value));
const deliveryResult = computed(() => hasPlanDeliveryResult(plan.value));
const pausedResult = computed(() => hasPlanPausedResult(plan.value));
const terminatedResult = computed(() => hasPlanTerminatedResult(plan.value));
const completedResult = computed(() => hasPlanCompletedResult(plan.value));
const pausedView = ref<InstanceType<typeof PlanPausedResult>>(), deliveryView = ref<InstanceType<typeof PlanDeliveryResult>>();
const resultActionBusy = computed(() => !!(pausedView.value?.busy || deliveryView.value?.busy));
const submissionPhase = computed(() => planSubmissionPhase({ ...plan.value, publishStatus: !plan.value?.qcPlanId && creation.value?.publishStatus === 'FAILED' ? 'FAILED' : undefined }));
const submissionSummary = computed(() => planSubmissionSummary(plan.value || {}, account.value?.awemeName));
function recoverFailedPlan(choice: PublishFailureTarget) {
  if (!plan.value) return;
  const location = publishFailureLocation(plan.value.planId, creation.value?.publishRecovery, creation.value?.publishError, choice);
  if (location) void router.push(location);
}
const loading = ref(true), saving = ref(false), loadError = ref('');
const materialBusy=ref(false), materialAction=ref<{kind:'regenerate'|'delete';id:string}>();
const materialPending=computed(()=>!!creation.value?.materialEdit&&!['SUCCEEDED','FAILED'].includes(creation.value.materialEdit.status));
const selectionLocked=computed(()=>productSelectionLocked(creation.value));
let materialTimer:ReturnType<typeof setTimeout>|undefined;
function openMaterialAction(kind:'regenerate'|'delete',id:string) {
  if(editing.value&&canEdit.value&&!saving.value&&!materialBusy.value&&!materialPending.value)materialAction.value={kind,id};
}
async function retryVersionSync(id:string) { const s=creation.value,p=plan.value;if(!s||!p||!editing.value||!canEdit.value||materialBusy.value||saving.value)return;const version=loadNumber;materialBusy.value=true;mediaFailure.value=undefined;try{const updated=await creationRetrySync({...s,planId:p.planId},id);if(version===loadNumber)creation.value=updated;}catch(error){if(version===loadNumber)mediaFailure.value=requestFailure(error,{method:'POST'});}finally{if(version===loadNumber){materialBusy.value=false;scheduleMaterialPoll();}} }
async function resolveMaterialVersion(id:string,decision:'REPLACE'|'KEEP_BOTH'|'DISCARD',sourceId:string) {
  const s=creation.value,p=plan.value;if(!s||!p||!editing.value||!canEdit.value||materialBusy.value||saving.value||materialPending.value)return;
  const version=loadNumber;materialBusy.value=true;mediaFailure.value=undefined;
  try {const updated=await creationResolveVersion({...s,planId:p.planId},id,decision,sourceId);if(version===loadNumber){creation.value=updated;if(decision==='DISCARD')notices.deleted(updated,id);}}
  catch(error){if(version===loadNumber)mediaFailure.value=requestFailure(error,{method:'POST'});}
  finally{if(version===loadNumber){materialBusy.value=false;scheduleMaterialPoll();}}
}
async function submitMaterialAction(feedback:MaterialFeedback) {
  const action=materialAction.value,s=creation.value,p=plan.value;
  if(!action||!s||!p||!editing.value||!canEdit.value||materialBusy.value||saving.value||materialPending.value)return;
  const version=loadNumber;materialBusy.value=true;mediaFailure.value=undefined;
  try {
    const state = {...s, planId:p.planId};
    if (action.kind === 'regenerate') {
      materialAction.value = undefined;
      await submitRevision(state, action.id, feedback, updated => {
        if (version !== loadNumber) return;
        creation.value = updated;
        notices.regenerated(updated, revisionSourceId.value);
      });
    } else {
      const updated = await creationFeedback(state, action.id, 'delete', feedback);
      if (version !== loadNumber) return;
      creation.value = updated;
      notices.deleted(updated, action.id);
      materialAction.value = undefined;
    }
  }
  catch(error){if(version===loadNumber)mediaFailure.value=requestFailure(error,{method:action.kind==='delete'?'DELETE':'POST'});}
  finally{if(version===loadNumber){materialBusy.value=false;scheduleMaterialPoll();}}
}
function scheduleMaterialPoll() {
  clearTimeout(materialTimer);if(!materialPending.value&&!selectionLocked.value)return;
  const version=loadNumber,id=plan.value?.planId;if(!id)return;
  materialTimer=setTimeout(async()=>{try{const current=await creationGet(id);if(version===loadNumber){creation.value=current;mediaFailure.value=undefined;}}catch(error){if(version===loadNumber)mediaFailure.value=requestFailure(error,{method:'GET'});}finally{if(version===loadNumber)scheduleMaterialPoll();}},3000);
}
const loadFailure = ref<ApiRequestError>(), mediaFailure = ref<ApiRequestError>();
const contextFailure = ref<ApiRequestError>();
const settingsFailure = ref<ApiRequestError>(), latestSettings = ref<PlanVo>();
const settingsChecking = ref(false), settingsUnknown = ref(false), canAcceptCurrent = ref(false);
const settingsFieldErrors = ref<Partial<Record<SettingsField,string>>>({});
const settingsPending = computed(() => transferring.value && transferPending.value || settingsUnknown.value || !!(latestSettings.value || plan.value)?.settingsEdit && (latestSettings.value || plan.value)!.settingsEdit!.status !== 'IDLE');
const settingsBlocked = computed(() => materialBusy.value || materialPending.value || (!!plan.value?.qcPlanId || plan.value?.qcStatus === 'TRANSFER_ARCHIVED') && (settingsChecking.value || settingsPending.value));
const settingsInputs = () => ({name:name.value,budget:budget.value,roi:roi.value,duration:duration.value,end:end.value});
function clearSettingsRecovery() {settingsChecking.value=false;settingsFailure.value=undefined;latestSettings.value=undefined;settingsUnknown.value=false;canAcceptCurrent.value=false;settingsFieldErrors.value={};}
const name = ref(''), budget = ref(''), roi = ref(''), duration = ref<'long' | 'custom'>('long'), start = ref(''), end = ref('');
let loadNumber = 0;
const transferring = computed(() => props.mode === 'transfer');
const editing = computed(() => props.mode !== 'view');
const transferContext = ref<PlanTransferContext>(), transferMode = ref('');
const transferResult = ref<PlanTransferResult>();
const transferQuotes = ref<CreationState['recommendations']>();
const transferQuoteLoading = ref(false), transferQuoteVersion = ref(0);
const transferBudgetEdited = ref(false);
const pendingSubmission = ref(false);
let submission: PlanTransferRequest | undefined;
const transferAllowed = computed(() => canEdit.value && !!plan.value?.qcPlanId && transferContext.value?.available && !pendingSubmission.value);
const transferPending = computed(() => pendingSubmission.value || !!transferContext.value?.pendingKey);
const transferNotice = computed(() => {
  if (transferResult.value?.platformTransferRequired) return '该商品已有投放计划，暂不支持切换投放方式。';
  const message = transferResult.value?.message || settingsFailure.value?.message
    || transferContext.value?.pendingError || transferContext.value?.reason || '';
  if (/(千川|巨量引擎|错误码|请求号)/.test(message)) {
    return transferPending.value ? '转投结果待核查，请稍后查询。' : '暂时无法转投，请刷新后重试。';
  }
  return message || (transferPending.value ? '转投结果待核查，请稍后查询。' : '');
});
const initialViewStep = ref<PlanWorkspaceStep>(1);
const archivedPlan = computed(() => plan.value?.status === 'PAUSED' && plan.value.qcStatus === 'TRANSFER_ARCHIVED');
const editStepScope = computed(() => {
  const current = plan.value, owner = user.me;
  if (props.mode !== 'edit' || archivedPlan.value || !current?.qcPlanId || current.planId !== route.params.id
      || !owner?.tenantId || !owner.userId) return;
  return { tenantId: owner.tenantId, userId: owner.userId, planId: current.planId };
});
const step = computed(() => resolvePlanWorkspaceStep({ requested: route.query.step, mode: props.mode,
  published: !!plan.value?.qcPlanId, archived: archivedPlan.value,
  lastEdited: editStepScope.value && readPlanEditStep(editStepScope.value), unfinishedEdit: resumedContentStep.value, viewDefault: initialViewStep.value }));
watch([() => !loading.value && !loadError.value ? editStepScope.value : undefined, step], ([scope, currentStep]) => {
  if (scope) rememberPlanEditStep(scope, currentStep);
}, { immediate: true, flush: 'post' });
const workspaceContent = ref<HTMLElement>();
watch(step, () => { if (!editing.value && workspaceContent.value) workspaceContent.value.scrollTop = 0; }, { flush: 'post' });
const draftInitialStep = computed(() => route.query.step == null ? undefined : step.value);
const boundAccount = computed(() => accounts.value.find(a => a.accountId === plan.value?.accountId));
const account = computed(() => {
  const p = plan.value; if (!p?.awemeId) return undefined;
  const aweme = boundAccount.value?.awemes.find(w => w.awemeId === p.awemeId);
  const known = /^[1-9][0-9]{0,18}$/.test(p.awemeId);
  return { key: `${p.accountId}:${p.awemeId}`, awemeName: aweme?.name || (known ? p.awemeId : '暂未获取抖音号'), awemeId: known ? p.awemeId : '—', avatar: aweme?.avatar };
});
const accountChips = computed(() => awemeLabels(boundAccount.value?.awemes.find(w => w.awemeId === plan.value?.awemeId)));
const canEdit = computed(() => {
  const current=plan.value;
  if(!current || user.me?.memberRole==='VIEWER' || !user.paidAccess || boundAccount.value?.status!=='ACTIVE')return false;
  if(archivedPlan.value || current.qcPlanId)
    return current.settingsEdit?.editable ?? (archivedPlan.value || ['DELIVERING','PAUSED'].includes(current.status));
  return current.source!=='EXTERNAL' && ['DRAFT','REJECTED'].includes(current.status);
});
const canRestoreArchived = computed(() => plan.value?.qcStatus === 'TRANSFER_ARCHIVED' && user.me?.memberRole !== 'VIEWER' && boundAccount.value?.status === 'ACTIVE');
const productAdjustmentAvailable = computed(() => editing.value && !transferring.value && canEdit.value && !!plan.value?.qcPlanId && !!creation.value);
const productAdjustmentBlockedReason = computed(() => settingsBlocked.value ? '请先完成当前计划修改的核查，再调整商品。' : '');
const draftEditor = computed(() => !transferring.value && !archivedPlan.value && editing.value && canEdit.value && !!creation.value && !plan.value?.qcPlanId);
const showWorkspaceFrame = computed(() => !draftEditor.value && (!contentDraftId.value || step.value === 2 || step.value === 4));
const footerHint = computed(() => {
  return editing.value && canEdit.value && !archivedPlan.value && !plan.value?.qcPlanId ? '保存修改后更新草稿' : '';
});
const bidType = computed(() => transferring.value ? transferMode.value : plan.value?.smartBidType || (creation.value?.smartBidType ? `SMART_BID_${creation.value.smartBidType}` : ''));
const isCost = computed(() => bidType.value === 'SMART_BID_CUSTOM');
const products = computed<CreationProduct[]>(() => (plan.value?.products || []).map(p => {
  const original = creation.value?.products.find(x => x.qcProductId === p.id);
  return { ...original, productId: p.id, qcProductId: p.id, name: p.name, imageUrl: p.imageUrl || original?.imageUrl, price: p.priceInfo?.minPrice ?? original?.price ?? null, priceInfo: p.priceInfo || original?.priceInfo, stock: p.stock ?? original?.stock, sales: p.sales ?? original?.sales, userPrice: original?.userPrice ?? null, tags: original?.tags || [], unavailableReasons: original?.unavailableReasons || [] };
}));
const materialState = computed<CreationState | undefined>(() => creation.value && creation.value.publishedMaterialsCurrent !== false && plan.value ? { ...creation.value, name: name.value, products: products.value, budget: plan.value.budget, roi2Goal: plan.value.roi2Goal ?? undefined } : undefined);
const changedMode = computed(() => transferring.value && !!plan.value && bidType.value !== plan.value.smartBidType);
const activeRecommendations = computed(() => transferring.value ? transferQuotes.value : creation.value?.recommendations);
const estimates = computed(() => budgetEstimateHints(activeRecommendations.value, budget.value));
const workspaceRoiHint = computed(() => {
  if (!changedMode.value) return editing.value ? '输入修改后的净成交ROI目标' : '当前计划的净成交ROI目标';
  if (transferQuoteLoading.value) return '正在获取推荐净成交ROI…';
  const suggestedRoi = recommendedRoi(transferQuotes.value);
  return suggestedRoi != null ? `推荐净成交ROI ${suggestedRoi}，可按经营目标调整` : '暂无推荐ROI，可根据经营目标填写';
});
const changedBudget = computed(() => plan.value != null && Number(budget.value) !== plan.value.budget);
const changedRoi = computed(() => isCost.value && plan.value != null && Number(roi.value) !== plan.value.roi2Goal);
const changedSchedule = computed(() => !!plan.value && (duration.value !== publishedSchedule(plan.value).duration || duration.value === 'custom' && end.value !== (plan.value.endDate || '')));
const dateError = computed(() => editing.value && changedSchedule.value ? publishedScheduleError(duration.value,start.value,end.value) : '');
const reachedStep = computed(() => plan.value?.qcPlanId || archivedPlan.value || plan.value?.status === 'SUBMITTING' ? 4 : creationReachedStep(creation.value,step.value));
const dirty = computed(() => !!plan.value && (name.value.trim() !== plan.value.name || changedBudget.value || changedRoi.value || changedSchedule.value || changedMode.value));
const initialName = computed(() => (changedMode.value ? transferContext.value?.targetName : undefined) ?? plan.value?.name);
const nameError = computed(() => editing.value && name.value.trim() !== initialName.value ? planNameError(name.value) : '');
const inputProfile = computed(() => changedMode.value || draftEditor.value || archivedPlan.value ? 'creation' : 'update');
const budgetMinimum = computed(() => minimumBudget(bidType.value));
const budgetHint = computed(() => {
  if (!editing.value) return '当前计划的日预算';
  if (changedMode.value && bidType.value === 'SMART_BID_CONSERVATIVE' && !transferContext.value?.reuse) {
    if (transferQuoteLoading.value) return '正在获取放量推荐预算…';
    return recommendedBudget(transferQuotes.value) != null ? '已获取推荐预算，可调整' : '暂无推荐预算，可手动填写';
  }
  const profile = deliveryInputRules[inputProfile.value];
  const max = isCost.value ? profile.budgetMaximum : profile.volumeBudgetMaximum;
  return `预算范围 ${budgetMinimum.value}–${max.toLocaleString()} 元，最多两位小数`;
});
const budgetError = computed(() => changedMode.value || draftEditor.value || editing.value && changedBudget.value ? budgetInputError(budget.value,bidType.value,inputProfile.value) : '');
const visibleBudgetError = computed(() => changedMode.value && transferQuoteLoading.value && !transferBudgetEdited.value
  ? '' : budgetError.value || settingsFieldErrors.value.budget || '');
const roiError = computed(() => changedMode.value || draftEditor.value || editing.value && changedRoi.value ? roiInputError(roi.value,bidType.value,inputProfile.value) : '');
function resetForm() {
  const p = plan.value; if (!p) return;
  name.value = p.name; budget.value = p.budget == null ? '' : String(p.budget); roi.value = p.roi2Goal == null ? '' : String(p.roi2Goal);
  const schedule=publishedSchedule(p);duration.value=schedule.duration;
  start.value = p.startDate || creation.value?.startDate || ''; end.value = schedule.end;
  if (transferring.value) {
    transferMode.value = p.smartBidType || '';
    transferBudgetEdited.value = false;
    if (transferContext.value) changeTransferMode(transferContext.value.targetMode);
  }
}
async function load() {
  revisionSourceId.value='';revisionSubmission.value=undefined;
  clearTimeout(materialTimer);contentEditor=undefined;pendingUploadDraft=undefined;materialAction.value=undefined;materialBusy.value=false;contentTitleEditing.value=false;contentDraftId.value='';adjustProductsOnOpen.value=false;
  resumedContentStep.value=undefined;
  transferResult.value = undefined;
  const request = ++loadNumber, id = String(route.params.id || ''); clearSettingsRecovery(); loading.value = true; loadError.value = ''; loadFailure.value = undefined; mediaFailure.value = undefined; contextFailure.value = undefined;
  const results = await Promise.allSettled([getPlan(id), listAccounts(), creationGet(id), transferring.value ? getPlanTransfer(id) : Promise.resolve(undefined)]);
  if (request !== loadNumber) return;
  const [p, a, c, t] = results;
  if (p.status === 'rejected') { plan.value = undefined; loadFailure.value = requestFailure(p.reason,{method:'GET'}); loadError.value = loadFailure.value.message; }
  else {
    let current=p.value;
    // Historical list imports omit the aweme ID; full detail restores it without guessing an account.
    // Editing also reads current platform settings before accepting changes.
    const missingAweme = !/^[1-9][0-9]{0,18}$/.test(current.awemeId || '');
    if (current.qcPlanId && (editing.value || missingAweme) && (!current.settingsEdit || current.settingsEdit.status === 'IDLE')) {
      try { current=await refreshPlanSettings(id); }
      catch(error) { if(request === loadNumber) { if(missingAweme)contextFailure.value=requestFailure(error,{method:'GET'}); /* A background detail read must not lock editing or show a version banner. Saving reconciles a stale version. */ } }
      if(request !== loadNumber)return;
    }
    plan.value = current; accounts.value = a.status === 'fulfilled' ? a.value : [];
    creation.value = c.status === 'fulfilled' ? c.value : undefined;
    initialViewStep.value = submissionPhase.value || auditResult.value || deliveryResult.value || pausedResult.value || terminatedResult.value || completedResult.value ? 4 : 1;
    transferContext.value = t.status === 'fulfilled' ? t.value : undefined;
    if (transferring.value && t.status === 'rejected') settingsFailure.value = requestFailure(t.reason,{method:'GET'});
    if (c.status === 'rejected' && ![1403, 1405].includes(Number(c.reason?.code))) mediaFailure.value = requestFailure(c.reason,{method:'GET'});
    resetForm();
    const original = creation.value;
    if (editing.value && canEdit.value && !archivedPlan.value && current.qcPlanId && original?.contentEditDraftId) {
      try {
        const draft = await creationGet(original.contentEditDraftId);
        if (request !== loadNumber) return;
        const scope = editStepScope.value;
        const resume = resumePublishedEdit(id, original, draft, scope && readPlanEditStep(scope));
        if (resume) { resumedContentStep.value=resume.step;contentDraftId.value=resume.draftId; }
        else if (draft.contentEdit?.targetPlanId === id && draft.contentEdit.status === 'SUCCEEDED') {
          // The receipt completed between reading the published plan and reading its working copy.
          const refreshed=await creationGet(id);
          if(request!==loadNumber)return;
          creation.value=refreshed;
        }
      } catch(error) {
        if(request!==loadNumber)return;
        if(![1403,1405].includes(Number((error as ApiRequestError)?.code)))mediaFailure.value=requestFailure(error,{method:'GET'});
      }
    }
  }
  loading.value = false;
  scheduleMaterialPoll();
  if (settingsPending.value && !transferring.value) void verifySettingsResult();
}
function navigate(value: number) { if (!saving.value && !resultActionBusy.value && value >= 1 && value <= 4) { void router.replace({ path: route.path, query: { ...route.query, step: String(value) } }); window.scrollTo(0, 0); } }
function backToPlans() { if (!saving.value && !materialBusy.value && !resultActionBusy.value) void router.push('/campaigns'); }
function changeTransferMode(value: string) {
  const target = transferContext.value;
  if (!transferring.value || !transferAllowed.value || saving.value || !target || value !== target.targetMode || value === transferMode.value) return;
  transferMode.value = value;
  transferBudgetEdited.value = false;
  budget.value = target.reuse && target.budget != null ? String(target.budget) : '';
  roi.value = target.reuse && target.roi2Goal != null ? String(target.roi2Goal) : '';
  name.value = target.targetName ?? name.value;
}
function updateBudget(value: string) {
  budget.value = value;
  if (changedMode.value) transferBudgetEdited.value = true;
}
async function finishTransfer(result: PlanTransferResult) {
  transferResult.value = result;
  if (result.status === 'SUCCEEDED') {
    submission = undefined; pendingSubmission.value = false; ElMessage.success(result.message);
    await router.replace({ path: `/campaigns/${result.planId}/edit`, query: { step: String(step.value) } });
  } else {
    pendingSubmission.value = ['RUNNING', 'UNCERTAIN'].includes(result.status);
    if (!pendingSubmission.value) submission = undefined;
    const id = String(route.params.id);
    try {
      transferContext.value = await getPlanTransfer(id);
      if (result.status === 'FAILED' && result.qcPlanId && result.qcPlanId !== plan.value?.qcPlanId) plan.value = await getPlan(id);
    } catch { /* Keep the confirmed submission result visible. */ }
  }
}
async function submitTransfer() {
  const p = plan.value;
  if (!p?.qcPlanId || !transferAllowed.value || saving.value || settingsBlocked.value || transferResult.value?.platformTransferRequired || nameError.value || budgetError.value || roiError.value || dateError.value || !changedMode.value) return;
  transferResult.value = undefined;
  settingsFailure.value = undefined;
  submission ||= { requestKey: crypto.randomUUID(), expectedQcPlanId: p.qcPlanId, smartBidType: bidType.value, budget: Number(budget.value), ...(isCost.value ? { roi2Goal: Number(roi.value) } : {}), ...(name.value.trim() !== initialName.value ? {name:name.value.trim()} : {}), ...(changedSchedule.value ? {scheduleType:duration.value==='long'?'FROM_NOW' as const:'DATE_RANGE' as const,...(duration.value==='custom'?{endDate:end.value}:{})} : {}) };
  saving.value = true;
  try { await finishTransfer(await transferPlan(p.planId, submission)); }
  catch (error) {
    // A browser timeout is not evidence that CREATE failed. Do not allow a fresh request.
    const code = Number((error as { code?: number })?.code);
    pendingSubmission.value = ![1201, 1401, 1402, 1403, 1404, 1405].includes(code);
    settingsFailure.value = requestFailure(error,{method:'POST'});
    if (!pendingSubmission.value) submission = undefined;
    try { transferContext.value = await getPlanTransfer(p.planId); } catch { /* Keep the pending state. */ }
  } finally { saving.value = false; }
}
async function reconcileTransfer() {
  if (saving.value || !plan.value || !user.paidAccess) return;
  transferResult.value = undefined;
  settingsFailure.value = undefined;
  saving.value = true;
  try {
    // Replaying the exact request only when no server attempt exists also covers pre-validation failures.
    const context = await getPlanTransfer(plan.value.planId);
    if (!context.pendingKey && submission) await finishTransfer(await transferPlan(plan.value.planId, submission));
    else { await finishTransfer(await reconcilePlanTransfer(plan.value.planId)); if (!context.pendingKey) { pendingSubmission.value = false; submission = undefined; } }
  } catch(error) { settingsFailure.value = requestFailure(error,{method:'GET'}); }
  finally { saving.value = false; }
}
async function save() {
  const p = plan.value;
  if (!editing.value || transferring.value || !canEdit.value || !p || saving.value) return;
  if ((!dirty.value && !contentDraftId.value) || settingsBlocked.value || nameError.value || budgetError.value || roiError.value || dateError.value) return;
  if (contentDraftId.value) {
    if (!contentEditor) { navigate(3); return; }
    let ready=false;saving.value=true;try{ready=await contentEditor.savePublished();}finally{saving.value=false;}
    if(!ready)navigate(3);return;
  }
  await saveSettings();
}
async function finishPlanSave(planId: string) {
  if (props.mode !== 'edit' || route.params.id !== planId) return;
  ElMessage.success('计划修改已保存');
  await router.replace('/campaigns');
}
async function saveSettings() {
  const p=plan.value;if(!p)return;
  settingsFailure.value=undefined;canAcceptCurrent.value=false;settingsFieldErrors.value={};
  saving.value = true;
  try {
    if (p.qcPlanId || archivedPlan.value) {
      const result=await savePlanSettingsWithRecovery(p,settingsInputs(),{
        read:()=>readCurrentSettings(p.planId),write:body=>updatePlanSettings(p.planId,body),rebased:adoptSettings,
      });
      if (result.status==='PENDING') {latestSettings.value=result.plan;settingsUnknown.value=true;return;}
      if (result.status==='RELOAD') {plan.value=result.plan;resetForm();settingsFailure.value=requestFailure({code:1403,message:'计划状态或投放方式已变化，请核对后重新编辑。'},{method:'GET'});return;}
      if (result.status==='REVIEW') {showSettingsConflicts(result.plan,result.conflicts);return;}
      plan.value=result.plan;
    } else plan.value=await updateDraft(p.planId, { accountId: p.accountId!, awemeId: p.awemeId!, name: name.value.trim(), smartBidType: bidType.value, dailyBudget: Number(budget.value), ...(isCost.value ? { roi2Goal: Number(roi.value) } : {}), productIds: products.value.map(x => x.qcProductId) });
    clearSettingsRecovery();
    resetForm();
    await finishPlanSave(p.planId);
  } catch(error) {
    settingsFailure.value=requestFailure(error,{method:'PUT'});
    if(p.qcPlanId || archivedPlan.value) {
      settingsUnknown.value=settingsFailure.value.kind === 'UNCERTAIN';
    }
  }
  finally { saving.value = false;if(settingsUnknown.value)void verifySettingsResult(); }
}
async function readCurrentSettings(id:string) {
  const current=await getPlan(id,{quiet:true});
  return !current.qcPlanId || current.settingsEdit && current.settingsEdit.status!=='IDLE' ? current : refreshPlanSettings(id);
}
function adoptSettings(latest:PlanVo,values:PlanEditInputs) {
  plan.value=latest;resetForm();
  name.value=values.name;budget.value=values.budget;roi.value=values.roi;
  if(values.duration)duration.value=values.duration;if(values.end!=null)end.value=values.end;
}
function showSettingsConflicts(latest:PlanVo,fields:SettingsField[]) {
  const values={name:latest.name,budget:String(latest.budget ?? '—'),roi:String(latest.roi2Goal ?? '—'),schedule:publishedSchedule(latest).duration==='long'?'长期投放':latest.endDate || '—'};
  settingsFieldErrors.value=Object.fromEntries(fields.map(field=>[field,`当前值已更新为 ${values[field]}，请核对输入后再次保存。`]));
  void router.replace({path:route.path,query:{...route.query,step:fields.some(field=>field!=='name')?'2':'3'}});
}
async function finishContentSave() {
  const before=plan.value;if(!before)return;
  const hadSettings=dirty.value;saving.value=true;
  try {
    const latest=await refreshPlanSettings(before.planId);
    creation.value=await creationGet(before.planId);
    contentDraftId.value='';contentEditor=undefined;contentTitleEditing.value=false;adjustProductsOnOpen.value=false;resumedContentStep.value=undefined;
    if(hadSettings) {
      if(!canRebasePlan(before,latest))throw new Error('计划状态已变化，请重新进入修改。');
      const inputs=settingsInputs(),conflicts=conflictingSettings(before,latest,inputs);
      adoptSettings(latest,rebasePlanInputs(before,latest,inputs));
      if(conflicts.length){showSettingsConflicts(latest,conflicts);return;}
    }
    plan.value=latest;
    if(hadSettings)await saveSettings();
    else {resetForm();await finishPlanSave(before.planId);}
  } catch(error) {
    settingsFailure.value=requestFailure(error,{method:'GET'});
    contentDraftId.value='';contentEditor=undefined;resumedContentStep.value=undefined;
  } finally{saving.value=false;}
}
async function verifySettingsResult(acceptCurrent=false) {
  if (transferring.value && transferPending.value) { await reconcileTransfer(); return; }
  const p=plan.value, version=loadNumber;if(!p || (!p.qcPlanId && !archivedPlan.value) || settingsChecking.value || saving.value)return;
  // A background check on opening a plan must not navigate away from it.
  const verifyingSave = settingsUnknown.value && dirty.value;
  settingsChecking.value=true;
  try {
    const current=acceptCurrent ? latestSettings.value : await getPlan(p.planId);
    if(version!==loadNumber || !current)return;
    if(!current.settingsEdit?.version)throw new Error('当前页面缺少有效版本，请重新读取计划');
    if(current.settingsEdit.status === 'IDLE') {
      const values=canRebasePlan(p,current)?rebasePlanInputs(p,current,settingsInputs()):undefined;
      clearSettingsRecovery();if(values)adoptSettings(current,values);else{plan.value=current;resetForm();}return;
    }
    const result=await verifyPlanSettings(p.planId,current.settingsEdit.version,acceptCurrent);
    if(version!==loadNumber)return;
    if(result.status!=='UNCERTAIN') {
      const values=canRebasePlan(p,result.plan)?rebasePlanInputs(p,result.plan,settingsInputs()):undefined;
      clearSettingsRecovery();if(values)adoptSettings(result.plan,values);else{plan.value=result.plan;resetForm();}
      if(result.status==='CONFIRMED' && verifyingSave && !dirty.value && !contentDraftId.value)
        await finishPlanSave(p.planId);
      return;
    }
    latestSettings.value=result.plan;settingsUnknown.value=true;
    canAcceptCurrent.value=result.canAcceptCurrent;settingsFailure.value=undefined;
  }catch(error){if(version===loadNumber)settingsFailure.value=requestFailure(error,{method:'GET'});}
  finally{if(version===loadNumber)settingsChecking.value=false;}
}
async function acceptCurrentSettings() {
  try {await ElMessageBox.confirm('这会结束上次修改的待确认状态，并采用刚核查的千川当前设置。尚未生效的修改不会自动重发；当前输入继续保留，核对后可重新编辑。','核对千川当前设置',{confirmButtonText:'接受当前设置',cancelButtonText:'继续核查'});}
  catch{return;}
  await verifySettingsResult(true);
}

watch(() => route.params.id, load, { immediate: true });
watch(() => props.mode, () => { submission = undefined; pendingSubmission.value = false; void load(); });
watch([() => !loading.value && transferAllowed.value && changedMode.value ? plan.value?.planId : undefined, transferQuoteVersion],
  async ([id], _previous, onCleanup) => {
    transferQuotes.value = undefined;
    transferQuoteLoading.value = !!id;
    if (!id) return;
    const controller = new AbortController();
    onCleanup(() => controller.abort());
    try {
      const quotes = await getPlanTransferRecommendations(id, controller.signal);
      if (!controller.signal.aborted) {
        transferQuotes.value = quotes;
        if (bidType.value === 'SMART_BID_CONSERVATIVE' && !transferContext.value?.reuse && !transferBudgetEdited.value) {
          const amount = recommendedBudget(quotes);
          budget.value = amount != null && !budgetInputError(String(amount), bidType.value) ? String(amount) : '';
        }
      }
    } catch { /* The budget field offers a retry and still accepts a manual amount. */ }
    finally { if (!controller.signal.aborted) transferQuoteLoading.value = false; }
  });
watch(materialPending, scheduleMaterialPoll);
watch([name,budget,roi,duration,end],()=>{settingsFieldErrors.value={};},{flush:'sync'});
watch(mediaFailure, failure => {
  if (!failure || failure.notified || failure.kind === 'CANCELLED' || failure.method === 'GET' || materialAction.value) return;
  failure.notified = true;
  ElMessage.error({ message: failure.message, duration: 3000 });
});
watch(() => !editing.value && step.value === 4 && (submissionPhase.value === 'SUBMITTING' || deliveryResult.value || pausedResult.value) ? plan.value?.planId : undefined, (id, _previous, onCleanup) => {
  if (!id) return;
  let stopped = false;
  let timer: ReturnType<typeof setTimeout>;
  const controller = new AbortController();
  const version = loadNumber;
  const schedule = () => { if (!stopped) timer = setTimeout(readStatus, submissionPhase.value === 'SUBMITTING' ? 2500 : 60000); };
  async function readStatus() {
    try {
      if (document.visibilityState !== 'visible') return;
      const current = await getPlan(id!, { quiet: true, signal: controller.signal });
      const publication = current.status === 'DRAFT' ? await creationGet(id!, controller.signal) : undefined;
      if (!stopped && version === loadNumber && plan.value?.planId === id) {
        plan.value = current;
        if (publication) creation.value = publication;
      }
    } catch { /* Keep the last confirmed status and retry on the next read. */ }
    finally { schedule(); }
  }
  schedule();
  onCleanup(() => { stopped = true; clearTimeout(timer); controller.abort(); });
});
onUnmounted(() => { loadNumber++;clearTimeout(materialTimer); });
</script>

<style scoped>
.plan-workspace { padding-bottom: 132px; }
.plan-workspace__content { display: contents; }
.plan-workspace .workspace-submission { padding: 24px 0 32px; }
.workspace-loading { padding: 80px 24px; text-align: center; color: #7c7f99; }.workspace-loading button,.workspace-loading a { margin: 16px 10px; }
.workspace-error { color: #e65361; margin-top: 12px; }
.workspace-plan-settings{padding-top:0}.workspace-plan-settings .panel__pad{padding-top:20px;padding-bottom:24px}.workspace-plan-settings label{display:block;margin-bottom:12px;font-weight:600}.workspace-plan-settings input{width:100%;box-sizing:border-box;padding:10px 14px;border:1px solid #dedff0;border-radius:10px;background:#fff;color:#1a1b2e;font:inherit}.workspace-plan-settings input:focus{outline:2px solid #575cf640;border-color:#575cf6}
.workspace-empty { padding: 60px 0; color: #8588a5; text-align: center; }.workspace-result { display: flex; gap: 32px; flex-wrap: wrap; margin: 28px 0; }.workspace-result dt { font-size: 13px; color: #8588a5; }.workspace-result dd { margin-top: 8px; color: #1a1b2e; }.workspace-analysis { margin-top: 28px; }
@media(max-width:767px){.plan-workspace{padding-bottom:220px}}
.plan-workspace.plan-workspace--view {
  display: grid;
  flex: 1;
  min-height: 0;
  grid-template-rows: minmax(0, 1fr) auto;
  padding-bottom: 0;
}
.plan-workspace--view .plan-workspace__content {
  display: block;
  min-width: 0;
  overflow-y: auto;
  overscroll-behavior-y: contain;
}
.plan-workspace--view .workspace-footer { position: static; }
</style>

<style scoped>
.workspace-settings-feedback{padding-top:0}.workspace-settings-feedback p{font-size:13px;line-height:1.7}.workspace-settings-feedback button{margin-left:12px;font:inherit;color:#575cf6}.workspace-settings-feedback button:disabled{opacity:.45}
.workspace-settings-feedback .transfer-feedback-action{display:inline-block;margin:8px 0 0;color:#575cf6;font-size:13px;text-decoration:underline}
</style>
