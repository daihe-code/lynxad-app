<template>
  <div class="campaign-page">
    <div class="title-row">
      <div class="title-group"><h1>广告投放管理</h1><span class="platform-chip">抖音 · 巨量千川</span></div>
      <div class="title-actions">
        <div class="statistics-picker">
          <el-date-picker v-model="rangeDraft" type="daterange" value-format="YYYY-MM-DD" format="YYYY-MM-DD" range-separator="至" start-placeholder="统计开始日期" end-placeholder="统计结束日期" :clearable="false" :shortcuts="rangeShortcuts" :disabled-date="disabledStatisticsDate" popper-class="campaign-date-picker" @calendar-change="onRangeCalendar" @visible-change="onRangeVisible" @change="applyStatisticsRange" />
        </div>
        <el-button class="square-button" :loading="syncing || (readOnlyRole && loading)" aria-label="刷新数据" @click="readOnlyRole ? load() : syncRemote()"><el-icon v-if="!syncing && !(readOnlyRole && loading)"><Refresh /></el-icon></el-button>
      </div>
    </div>
    <CampaignSetupBanner v-if="bannerMode" :key="bannerMode" :mode="bannerMode" @create="startCreate" />
    <el-alert v-else-if="!user.authorizationAccess" class="trial-alert" type="warning" show-icon :closable="false" :title="user.authorizationHint" />
    <el-alert v-if="loadIssue === 'data' && records.length" type="warning" :closable="false" title="列表加载失败，当前保留上次加载的数据，请重试" />
    <el-alert v-if="syncWarning && !needsReauth && (records.length || !syncIssue)" type="warning" show-icon :closable="false" :title="syncWarning" />
    <section class="panel overview" aria-labelledby="overview-title" v-loading="summaryLoading && !setupEmpty">
      <div class="section-heading">
        <div class="overview-heading">
          <h2 id="overview-title">广告投放数据概览</h2>
          <span v-if="overviewHint" role="status">
            <el-icon><InfoFilled /></el-icon>
            <router-link v-if="needsReauth && records.length" to="/authorization">{{ overviewHint }}</router-link>
            <template v-else>{{ overviewHint }}</template>
          </span>
        </div>
        <el-dropdown trigger="click" placement="bottom-end" popper-class="campaign-template-menu" @command="selectMetricTemplate">
          <el-button class="template-trigger" :loading="metricTemplate !== displayedMetricTemplate && loading" aria-label="切换指标模板"><el-icon><Operation /></el-icon>{{ metricTemplates[displayedMetricTemplate].label }}<el-icon><ArrowDown /></el-icon></el-button>
          <template #dropdown><el-dropdown-menu><el-dropdown-item v-for="(template, key) in metricTemplates" :key="key" :command="key" :class="{ 'is-active': metricTemplate === key }" :aria-current="metricTemplate === key ? 'true' : undefined"><el-icon class="template-check"><Check v-if="metricTemplate === key" /></el-icon><span>{{ template.label }}</span><small class="template-badge">系统模板</small></el-dropdown-item></el-dropdown-menu></template>
        </el-dropdown>
      </div>
      <div class="metrics">
        <CampaignMetricCard v-for="(column, index) in metricColumns" :key="`${trendVersion}:${column.field}`" :column="column" :value="summary?.[column.key]" :comparison="summary?.comparison" :tone="['metric-cost', 'metric-orders', 'metric-gmv', 'metric-roi'][index]!" :range="{ startDate: displayedRange[0], endDate: displayedRange[1] }" :trend="campaignTrend" :loading="trendLoading" :error="trendError" :disabled="loading || metricTemplate !== displayedMetricTemplate" @request-trend="loadCampaignTrend" />
      </div>
    </section>
    <section class="panel plans-panel" aria-labelledby="plans-title">
      <div class="section-heading"><h2 id="plans-title">投放计划列表</h2></div>
      <div class="toolbar" :class="{ expanded: filtersExpanded }">
        <div class="toolbar-left">
          <el-button v-if="!readOnlyRole" type="primary" @click="startCreate"><el-icon><Plus /></el-icon>创建投放计划</el-button>
          <el-input v-model="keyword" class="search-input" clearable placeholder="搜索计划名称 / 商品名称 / 计划ID" aria-label="搜索计划名称或 ID"><template #prefix><el-icon><Search /></el-icon></template></el-input>
          <el-cascader ref="statusPicker" v-model="status" class="status-select" :options="planStatusOptions" :props="{ emitPath: false, checkStrictly: true, expandTrigger: 'click' }" :show-all-levels="false" clearable placeholder="全部状态" aria-label="计划状态" popper-class="campaign-status-menu" @change="closeStatusFilter">
            <template #default="{ data }"><span class="status-option-label" @click="selectStatusLabel(data, $event)">{{ data.label }}</span></template>
          </el-cascader>
          <el-select v-model="bidType" class="status-select" placeholder="全部投放方式" aria-label="投放方式" popper-class="campaign-dropdown"><el-option label="全部投放方式" value="" /><el-option v-for="option in bidOptions" :key="option.value" :label="option.label" :value="option.value" /></el-select>
        </div>
        <div class="toolbar-right">
          <el-button :aria-expanded="filtersExpanded" aria-controls="campaign-extra-filters" @click="filtersExpanded = !filtersExpanded"><el-icon><Filter /></el-icon>更多筛选</el-button>
          <el-popover placement="bottom-end" :width="290" trigger="click" popper-class="campaign-popover">
            <template #reference><el-button class="square-button" aria-label="列表设置"><el-icon><Operation /></el-icon></el-button></template>
            <div class="popup-heading"><strong>列表设置</strong><span>即时生效</span></div>
            <div class="column-setting"><span>调控工具列<small>显示计划的快捷操作</small></span><el-switch v-model="showTools" aria-label="显示调控工具" /></div>
            <div class="column-setting"><span>每页条数</span><el-select v-model="pageSize" style="width: 124px" aria-label="每页条数" popper-class="campaign-dropdown"><el-option v-for="size in [10, 20, 50]" :key="size" :label="`${size} 条 / 页`" :value="size" /></el-select></div>
            <div class="column-setting"><span>行间距</span><div class="density-options"><button :class="{ active: !compact }" :aria-pressed="!compact" @click="compact = false">舒适</button><button :class="{ active: compact }" :aria-pressed="compact" @click="compact = true">紧凑</button></div></div>
            <p class="settings-hint">显示偏好会保存在当前浏览器中。</p>
          </el-popover>
          <el-tooltip :content="compact ? '切换为舒适行距' : '切换为紧凑行距'" popper-class="campaign-tooltip"><el-button class="square-button" :class="{ 'filter-active': compact }" aria-label="切换行距" @click="compact = !compact"><el-icon><Sort /></el-icon></el-button></el-tooltip>
          <el-tooltip content="导出筛选结果" popper-class="campaign-tooltip"><el-button class="square-button" :disabled="!filtered.length || loading || metricTemplate !== displayedMetricTemplate" aria-label="导出计划" @click="exportRows"><el-icon><Download /></el-icon></el-button></el-tooltip>
        </div>
      </div>
      <div v-if="filtersExpanded" id="campaign-extra-filters" class="extra-filters">
        <div class="inline-filter-group" role="group" aria-label="投放平台"><span>投放平台</span><button v-for="option in platformOptions" :key="option.value" type="button" :class="{ active: deliveryPlatform === option.value }" :aria-pressed="deliveryPlatform === option.value" @click="deliveryPlatform = deliveryPlatform === option.value ? '' : option.value">{{ option.label }}</button></div>
        <div class="inline-filter-group" role="group" aria-label="创建时间"><span>创建时间</span><button v-for="days in [7, 30]" :key="days" type="button" :class="{ active: createdWithin === days }" :aria-pressed="createdWithin === days" @click="createdWithin = createdWithin === days ? null : days">近 {{ days }} 天</button></div>
      </div>
      <div class="table-scroll" v-loading="loading && !setupEmpty">
        <table ref="tableRef" class="plan-table" :class="{ compact, 'without-tools': !toolsColumnVisible, 'is-resizing': !!resizingColumn, 'setup-table': setupEmpty && !tableStyle }" :style="tableStyle">
          <colgroup><col v-for="column in tableColumns" :key="column.key" :style="setupEmpty && !tableStyle ? undefined : {width: `${columnWidth(column)}px`}" /></colgroup>
          <thead><tr>
            <th v-for="column in tableColumns" :key="column.key" :data-column-key="column.key">
              <button v-if="column.key === 'name'" class="sort-heading" @click="toggleSort('name')">计划名称<el-icon :class="{ 'sort-active': sortField === 'name' }"><Sort /></el-icon></button>
              <el-tooltip v-else-if="column.metric" :content="column.metric.description" :trigger="['hover', 'focus']" :show-after="200" :enterable="false" effect="light" placement="top-start" popper-class="campaign-metric-tooltip"><button class="sort-heading" @click="toggleSort(column.metric!.field)"><span class="metric-label">{{ column.label }}</span><el-icon :class="{ 'sort-active': sortField === column.key }"><Sort /></el-icon></button></el-tooltip>
              <span v-else>{{ column.label }}</span>
              <span class="column-resizer" :class="{'column-resizer--active': resizingColumn === column.key}" role="separator" tabindex="0" aria-orientation="vertical" :aria-label="`调整${column.label}列宽`" :aria-valuemin="column.minWidth" :aria-valuemax="maximumColumnWidth" :aria-valuenow="columnWidth(column)"
                @pointerdown.stop.prevent="startResize($event,column)" @pointermove.stop="moveResize" @pointerup.stop="endResize" @pointercancel="cancelResize" @lostpointercapture="cancelResize" @click.stop.prevent @keydown="resizeKey($event,column)" />
            </th>
          </tr></thead>
          <tbody>
            <tr v-for="row in pagedRows" :key="row.planId" >
              <td class="plan-info-cell">
                  <span v-if="isDeleted(row)" class="plan-name" :title="row.name">{{ row.name }}</span>
                  <router-link v-else class="plan-name" :to="insightsLink(row.planId)" :title="row.name">{{ row.name }}</router-link>
                <div class="plan-id" :title="row.qcPlanId || row.planId">ID：{{ row.qcPlanId || row.planId }}</div>
                <PlanContentSummary :plan="row" :account="accounts.find(account => account.accountId === row.accountId)" :disabled="isDeleted(row)" :products-link="isDraft(row) && !readOnlyRole && user.paidAccess ? `/campaigns/${row.planId}/edit?step=1` : `/campaigns/${row.planId}?step=1`" :materials-link="`/campaigns/${row.planId}?step=3`" />
                <router-link v-if="!isDeleted(row) && alertsOf(row.planId).length" :to="`/campaigns/${row.planId}`" class="alert-link">{{ alertsOf(row.planId).map(ruleLabel).join(' · ') }}</router-link>
              </td>
              <td><span class="status-pill" :class="planStatusDisplay(row.status,row.qcStatus).group.toLowerCase()" :title="planStatusLabel(row.status, row.qcStatus)"><i></i><span class="status-pill__label">{{ planStatusLabel(row.status, row.qcStatus) }}</span></span><router-link v-if="row.status === 'PENDING_AUDIT' && row.review && row.review.state !== 'WAITING'" class="review-delay-link" :title="row.review.message" :to="`/campaigns/${row.planId}/result`">{{ row.review.state === 'DELAYED' ? '审核等待较久' : '最新结果待查询' }}</router-link></td>
              <td class="settings-cell">
                <div><span>每日预算</span><b>{{ budgetText(row.budget) }}<span v-if="row.budget != null"> 元</span></b><button v-if="canQuickEditSettings(row)" class="inline-edit" :aria-label="`调整 ${row.name} 的预算`" @click="openOperation('调整预算', row)"><el-icon><EditPen /></el-icon></button></div>
                <div v-if="row.smartBidType === 'SMART_BID_CUSTOM'" class="roi-setting"><span>ROI目标</span><b>{{ goalText(row.roi2Goal) }}</b><span>(净成交)</span><button v-if="canQuickEditSettings(row)" class="inline-edit" :aria-label="`调整 ${row.name} 的 ROI`" @click="openOperation('调整 ROI 目标', row)"><el-icon><EditPen /></el-icon></button></div>
                <div class="bid-mode">
                  <span>{{ BID_TYPE[row.smartBidType || ''] || '投放方式未知' }}</span>
                  <button v-if="canShowTransfer(row)" type="button" class="inline-edit transfer-link" :class="{ 'transfer-pending': transferringId === row.planId }" :disabled="!!transferringId || !!actingId || !!deletingId" :aria-busy="transferringId === row.planId" :aria-label="`转投 ${row.name}`" :title="row.qcStatus === 'TRANSFER_ARCHIVED' ? '恢复本计划并暂停关联计划' : PUBLISHED_BID_MODE_HINT" @click="onTransfer(row)">
                    <template v-if="transferringId === row.planId">切换中…</template>
                    <template v-else><el-icon :size="16" aria-hidden="true"><Switch /></el-icon>转投</template>
                  </button>
                  <router-link v-else-if="canSwitchDraft(row)" class="inline-edit" :to="`/campaigns/${row.planId}/edit?step=2`" :aria-label="`切换 ${row.name} 的投放方式`"><el-icon><EditPen /></el-icon></router-link>
                </div>
              </td>
              <td class="schedule-cell"><template v-if="row.startDate"><span class="schedule-range" :title="`${row.startDate} ~ ${row.endDate || '不限'}`">{{ fullDate(row.startDate) }} ~ {{ row.endDate ? fullDate(row.endDate) : '不限' }}</span><small>{{ row.status === 'FINISHED' ? '已结束' : row.endDate ? remainingDays(row.endDate) : '持续投放' }}</small></template><span v-else class="muted">—</span></td>
              <td v-if="!readOnlyRole" class="optimization-cell">
                <button v-if="!user.paidAccess" class="plan-locked" type="button" @click="promptPurchase(router, '盯盘优化')">盯盘优化</button>
                <template v-else>
                <span class="optimization-status" :class="optimizationPresentation(row).tone">{{ optimizationPresentation(row).label }}</span>
                <button v-if="optimizationPresentation(row).action" type="button" class="optimization-link" @click="openOptimization(row)">{{ optimizationPresentation(row).action }}</button>
                </template>
              </td>
              <td v-if="toolsColumnVisible" class="tools-cell">
                <button v-if="!user.paidAccess" class="plan-locked" type="button" @click="promptPurchase(router, '调控工具')">调控工具</button>
                <template v-else-if="hasControlTools(row)">
                  <div v-for="tool in tools" :key="tool" class="tool-shortcuts">
                    <button class="tool-name" :disabled="!canManage(row) || !row.canControl" @click="openOperation(tool, row)">{{ tool }}</button>
                    <button class="tool-add" :disabled="!canManage(row) || !row.canControl" :aria-label="`创建${tool}任务 ${row.qcPlanId || row.planId}`" @click="openOperation(tool, row)">+</button>
                    <el-tooltip v-if="canViewToolReport(row, tool)" :content="`查看${tool}报表`"><button type="button" class="tool-report" :aria-label="`查看${tool}报表 ${row.qcPlanId}`" @click="openToolReport(row, tool)"><el-icon><DataAnalysis /></el-icon></button></el-tooltip>
                  </div>
                </template>
              </td>
              <td class="actions-cell">
                <button v-if="!user.paidAccess" class="plan-locked" type="button" @click="promptPurchase(router, '计划操作')">计划操作</button>
                <template v-else>
                <router-link v-if="isDraft(row) && !readOnlyRole" :to="`/campaigns/${row.planId}/edit`">继续编辑</router-link>
                <span v-else-if="isDeleted(row)" class="muted">已删除</span>
                <template v-else>
                  <router-link :to="`/campaigns/${row.planId}`">查看详情</router-link>
                  <router-link v-if="!readOnlyRole && (canManage(row) || (row.source !== 'EXTERNAL' && row.status === 'REJECTED'))" :to="`/campaigns/${row.planId}/edit${row.qcStatus === 'TRANSFER_ARCHIVED' ? '?step=2' : ''}`">修改</router-link>
                  <button v-if="!readOnlyRole && (row.status === 'DELIVERING' || row.status === 'PAUSED')" :class="row.status === 'DELIVERING' ? 'pause-action' : 'enable-action'" :disabled="!canAct(row) || actingId === row.planId" @click="onAct(row)">{{ actingId === row.planId ? '处理中' : row.status === 'DELIVERING' ? '暂停' : '恢复' }}</button>
                </template>
                <button type="button" v-if="!readOnlyRole && !isDeleted(row)" class="delete-action" :disabled="!canDelete(row) || !!deletingId || !!actingId || !!transferringId" :aria-label="`删除 ${row.name}`" @click="onDelete(row)">{{ deletingId === row.planId ? '删除中…' : '删除' }}</button>
                </template>
              </td>
              <td v-for="column in metricColumns" :key="column.field" class="number-cell"><strong :class="{ 'roi-good': column.kind === 'roi' && (row[column.field] ?? 0) > 0 }">{{ column.field === 'costYuan' && row.qcPlanId && row.costYuan == null ? '未同步' : metricText(row[column.field], column.kind, true) }}</strong><small v-if="column.field === 'costYuan' && row.historicalMetrics && row.statisticsDate" class="statistics-date">{{ row.statisticsDate }} 数据</small><small v-else-if="column.field === 'costYuan' && row.costYuan != null && usageStatus(row) === '仅已同步部分'" class="statistics-date">仅已同步部分</small><div v-if="(row[column.field] != null || row.comparison) && !row.historicalMetrics" class="metric-change-line"><MetricDelta v-bind="metricDelta(row, column)" :label="column.label" /></div></td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-if="setupEmpty" class="setup-empty" role="status">
        <span><img src="/shigexiang-logo.svg" alt="" width="28" height="28"></span>
        <template v-if="needsReauth">
          <strong>广告账户授权已失效</strong>
          <p>重新授权后即可继续查看和管理投放计划</p>
          <router-link to="/authorization">重新授权 →</router-link>
        </template>
        <template v-else-if="dataFailed">
          <strong>暂时无法获取投放计划</strong>
          <p>请稍后重试</p>
          <button type="button" @click="retryPlans">重新加载</button>
        </template>
        <template v-else-if="needsAuthorization">
          <strong>尚未授权广告账户</strong>
          <p>授权后即可同步已有的千川投放计划</p>
          <router-link to="/authorization">去授权账户 →</router-link>
        </template>
        <template v-else-if="showSync">
          <strong>正在同步你的投放计划</strong>
          <p>同步完成后将自动展示，请稍候。</p>
        </template>
        <template v-else-if="keyword || status || deliveryPlatform || bidType || createdWithin">
          <strong>没有符合条件的投放计划</strong>
          <p>请尝试调整搜索内容或筛选条件</p>
          <button type="button" @click="resetFilters">重置筛选 →</button>
        </template>
        <strong v-else>暂无投放计划</strong>
      </div>
      <div class="pager"><span>共 {{ total }} 条记录</span><el-pagination background layout="prev, pager, next, jumper" :total="total" :page-size="pageSize" v-model:current-page="pageNum" /></div>
    </section>
    <CampaignCreateDialog v-if="createMode" v-model="createOpen" :mode="createMode" />
    <CampaignOperationDialog v-model="operationOpen" :kind="operationKind" :plan="operationPlan" @saved="load" />
    <CampaignPlanActionDialog v-model="confirmOpen" :plan="confirmPlan" :action="confirmPlan?.status === 'DELIVERING' ? 'pause' : 'restore'" :as-transfer="confirmMode === 'switch'" :resume-for-transfer="confirmMode === 'resume-for-transfer'" :busy="!!actingId" :blocked-reason="confirmPlan?.status === 'PAUSED' ? restoreBlockedReason : ''" :verification="restorePending" :error="restoreError" @confirm="confirmAction" @verify="verifyRestore" />
    <CampaignPlanActionDialog v-model="deleteOpen" :plan="deleteTarget" action="delete" :busy="!!deletingId" @confirm="confirmDelete" />
    <ControlTaskReport v-model="quickReportOpen" :plan-id="quickReportPlan?.planId || ''" :plan-name="quickReportPlan?.name" :task="quickReportTask" :tasks="quickReportTasks" :tasks-loading="quickReportLoading" :tasks-error="quickReportError" :kind="quickReportKind" :initial-range="quickReportRange" @select-task="selectQuickReportTask" @reload-tasks="loadQuickReportTasks" />
    <!-- Only user dismissals clear the route. A drawer also emits update:modelValue after leaving for its sibling. -->
    <el-drawer :model-value="!!insightsPlanId" :with-header="false" size="min(1180px, 80vw)" class="plan-insights-drawer" destroy-on-close :before-close="closeInsights">
      <button type="button" class="insights-close" aria-label="关闭计划运营面板" @click="closeInsights">×</button>
      <PlanInsights v-if="insightsPlanId" :key="insightsPlanId" :plan-id="insightsPlanId" :tab="insightsTab" :initial-range="insightsRange" @tab="setInsightsTab" @range="setInsightsRange" @changed="load()" />
    </el-drawer>
    <el-drawer :model-value="!!optimizationPlanId" :with-header="false" size="min(760px, 100vw)" class="optimization-drawer" destroy-on-close :before-close="guardOptimizationClose">
      <PlanOptimization ref="optimizationPanel" v-if="optimizationPlanId" :key="`${optimizationPlanId}:${route.query.tab}:${historyDays}`" :plan-id="optimizationPlanId" :plan="optimizationPlan" :account="accounts.find(account => account.accountId === optimizationPlan?.accountId)" :start-in-setup="!readOnlyRole && startInOptimizationSetup" :start-in-history="startInOptimizationHistory" :start-in-current="startInOptimizationCurrent" :history-days="historyDays" :start-in-rule-review="!readOnlyRole && startInOptimizationReview" @saved="loadOptimizationStatuses(records)" @close="closeInsights" @data="setInsightsTab($event)" />
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { attributionTime, bindingPeriodFingerprint, bindingUsageLabel } from '@/features/delivery/bindingUsage';
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { campaignTableColumns, columnWidthsPreferenceKey, maximumColumnWidth } from '@/features/delivery/campaignTableColumns';
import { useCampaignColumnResize } from '@/features/delivery/useCampaignColumnResize';
import { getOptimizationStatuses, type PlanOptimizationStatus } from '@/features/delivery/optimizationApi';
import { hasPlanOptimization, planOptimizationEntryTab, planOptimizationPresentation } from '@/features/delivery/planOptimizationStatus';
import PlanOptimization from './components/PlanOptimization.vue';
import { useRoute, useRouter } from 'vue-router';
import { promptPurchase } from '@/features/billing/purchasePrompt';
import { ElMessage, type CascaderInstance } from 'element-plus';
import { ArrowDown, Calendar, Check, DataAnalysis, Download, EditPen, Filter, InfoFilled, Operation, Plus, Refresh, Search, Sort, Switch } from '@element-plus/icons-vue';
import CampaignSetupBanner from './components/CampaignSetupBanner.vue';
import CampaignCreateDialog from './components/CampaignCreateDialog.vue';
import { hasQianchuanAuthorization } from '@/features/identity/oauthApi';
import PlanContentSummary from './components/PlanContentSummary.vue';
import CampaignOperationDialog from './components/CampaignOperationDialog.vue';
import CampaignPlanActionDialog from './components/CampaignPlanActionDialog.vue';
import MetricDelta from './components/MetricDelta.vue';
import CampaignMetricCard from './components/CampaignMetricCard.vue';
import PlanInsights from './PlanInsights.vue';
import ControlTaskReport from './components/ControlTaskReport.vue';
import { actPlan, checkTransferredRestore, deletePlan, getCampaignTrend, getPlan, getPlanTransfer, listControlTasks, listPlans, syncPlanDetail, syncPlans, type ControlTask, type PlanListVo, type PageResult, type PlanMetricTemplate, type PlanFilters, type CampaignStatisticsTrend, type PlanTransferContext } from '@/features/delivery/deliveryApi';
import { restoreUnavailableReason, restoreResultFeedback, transferredRestoreFeedback } from '@/features/delivery/planConfirmation';
import { requestFailure } from '@/api/apiErrors';
import { isPlanPauseReason, type PlanPauseReason } from '@/features/delivery/planPause';
import { campaignTrendScope } from '@/features/delivery/campaignMetricTrend';
import { storeToRefs } from 'pinia';
import { useAdvertisingAccountsStore } from '@/stores/advertisingAccounts';
import { metricTemplates, metricText, metricRowValues, metricDelta, templatePreferenceKey, type MetricField } from '@/features/delivery/campaignMetricTemplates';
import { listActions, ruleLabel } from '@/features/agentops/agentopsApi';
import { useUserStore } from '@/stores/user';
import { useWizardStore } from '@/stores/wizard';
import { BID_TYPE, PUBLISHED_BID_MODE_HINT, planStatusLabel } from '@/utils/labels';
import { planStatusOptions, planStatusDisplay, type PlanStatusOption } from '@/features/delivery/planStatus';
import { recentRange, rangeError, shanghaiToday, shiftDay, type StatisticsRange } from '@/features/delivery/statisticsRange';

const user = useUserStore();
const router = useRouter(), route = useRoute(), wizard = useWizardStore();
const optimizationPanel = ref<InstanceType<typeof PlanOptimization>>();
async function guardOptimizationClose() {
  if (await optimizationPanel.value?.canDiscard() !== false) closeInsights();
}
const startInOptimizationHistory = computed(() => route.query.tab === 'optimization-events' ? 'KEY' : route.query.tab === 'optimization-history');
const startInOptimizationCurrent = computed(() => route.query.tab === 'optimization-current');
const historyDays = computed(() => startInOptimizationHistory.value &&
  (route.query.historyDays === '30' || route.query.historyDays === '180') ? Number(route.query.historyDays) : 7);
const startInOptimizationReview = computed(() => route.query.tab === 'optimization-review');
const startInOptimizationSetup = computed(() => route.query.tab === 'optimization-setup');
const showOptimization = computed(() => route.query.tab === 'optimization' || !!startInOptimizationHistory.value || startInOptimizationCurrent.value || startInOptimizationReview.value || startInOptimizationSetup.value);
const insightsPlanId = computed(() => !showOptimization.value && typeof route.query.plan === 'string' ? route.query.plan : '');
const optimizationPlanId = computed(() => user.paidAccess && showOptimization.value && typeof route.query.plan === 'string' ? route.query.plan : '');
const optimizationPlan = computed(() => records.value.find(row => row.planId === optimizationPlanId.value));
const insightsTab = computed(() => typeof route.query.tab === 'string' ? route.query.tab : 'data');
const insightsRange = computed<StatisticsRange>(() => typeof route.query.planStart === 'string' && typeof route.query.planEnd === 'string' ? [route.query.planStart, route.query.planEnd] : [...displayedRange.value]);
function insightsLink(id: string, tab = 'data') { return { path: '/campaigns', query: { ...route.query, plan: id, tab, planStart: displayedRange.value[0], planEnd: displayedRange.value[1] } }; }
function closeInsights() { const { plan, tab, planStart, planEnd, historyDays: _historyDays, ...query } = route.query; void router.replace({ path: '/campaigns', query }); }
function setInsightsTab(tab: string) {
  if (!user.paidAccess && tab === 'controls') return promptPurchase(router, '调控工具');
  void router.replace({ query: { ...route.query, tab } });
}
function setInsightsRange(range: StatisticsRange) { void router.replace({ query: { ...route.query, planStart: range[0], planEnd: range[1] } }); }
function startCreate() {
  if (createMode.value) { createOpen.value = true; return; }
  if (!user.paidAccess) return promptPurchase(router, '创建投放计划');
  wizard.reset();
  void router.push('/campaigns/create');
}
type PlanIssue = 'authorization' | 'data';
function planIssue(cause: unknown): PlanIssue {
  return requestFailure(cause).kind === 'AUTHORIZATION' ? 'authorization' : 'data';
}
const loading = ref(false), summaryLoading = ref(false), initializing = ref(true);
const loadIssue = ref<PlanIssue>(), syncIssue = ref<PlanIssue>();
const syncingAccount = ref<string>();
const syncing = computed(() => syncingAccount.value !== undefined);
const syncWarning = ref(''), total = ref(0);
const accountStore = useAdvertisingAccountsStore();
const { accounts, accountId, campaignSetup, needsAuthorization, authorizationExpired, selectedAccount } = storeToRefs(accountStore);
const needsReauth = computed(() => authorizationExpired.value || (user.authorizationAccess &&
  (loadIssue.value === 'authorization' || syncIssue.value === 'authorization')));
const dataFailed = computed(() => !!accountStore.error || loadIssue.value === 'data' || syncIssue.value === 'data');
const createOpen = ref(false);
const createMode = computed(() => needsReauth.value ? (user.paidAccess ? 'subscribed' : 'reconnect') : campaignSetup.value);
watch(createMode, () => { createOpen.value = false; });
const keyword = ref(''), status = ref(''), bidType = ref('');
const statusPicker = ref<CascaderInstance>();
function closeStatusFilter() { statusPicker.value?.togglePopperVisible(false); }
function selectStatusLabel(option: PlanStatusOption, event: MouseEvent) {
  if(option.children?.length) return;
  event.stopPropagation(); status.value = option.value; closeStatusFilter();
}
const filtersExpanded = ref(false), deliveryPlatform = ref('ALL'), createdWithin = ref<number | null>(null);
const records = ref<PlanListVo[]>([]);
const showSync = computed(() => syncingAccount.value === accountId.value && !syncWarning.value && !records.value.length);
const setupEmpty = computed(() => !records.value.length && (!loading.value || needsAuthorization.value || showSync.value || needsReauth.value));
const overviewHint = computed(() => {
  if (needsReauth.value) return '账户授权已失效，请重新授权';
  if (dataFailed.value) return '数据获取失败，请重试';
  if (needsAuthorization.value) return '授权广告账户后即可查看投放数据';
  return showSync.value ? '正在同步千川投放数据' : '';
});
const hasSeenPlans = ref(false);
const bannerMode = computed(() => {
  if (needsReauth.value || dataFailed.value) return null;
  if (campaignSetup.value) return campaignSetup.value;
  if (initializing.value || !displayedFilters.value || hasSeenPlans.value || syncWarning.value || !user.paidAccess || user.me?.memberRole !== 'OWNER') return null;
  return hasQianchuanAuthorization(selectedAccount.value ? [selectedAccount.value] : accounts.value) ? 'ready' : null;
});
function resetFilters() {
  keyword.value = status.value = deliveryPlatform.value = bidType.value = '';
  createdWithin.value = null;
  filtersExpanded.value = false;
  pageNum.value = 1;
}
async function retryPlans() {
  if (accountStore.error) await accountStore.load();
  if (accountStore.error || unmounted) return;
  if (syncIssue.value) await syncRemote(false);
  else await load();
}
const optimizationStatuses = ref<Record<string, PlanOptimizationStatus>>({});
const optimizationLoading = ref(false), optimizationFailed = ref(false);
let optimizationRevision = 0;
function optimizationPresentation(row: PlanListVo) { return planOptimizationPresentation(row, optimizationStatuses.value[row.planId], optimizationLoading.value, optimizationFailed.value); }
async function loadOptimizationStatuses(rows: PlanListVo[], signal?: AbortSignal) {
  const revision = ++optimizationRevision;
  const ids = rows.filter(hasPlanOptimization).map(row => row.planId);
  if (!signal || !ids.length) {
    optimizationStatuses.value = {}; optimizationFailed.value = false; optimizationLoading.value = !!ids.length;
  }
  if (!ids.length) return;
  try {
    const states = await getOptimizationStatuses(ids, signal);
    if (revision === optimizationRevision && !signal?.aborted) {
      optimizationStatuses.value = Object.fromEntries(states.map(state => [state.planId, state]));
      optimizationFailed.value = false;
    }
  } catch { if (revision === optimizationRevision && !signal) optimizationFailed.value = true; }
  finally { if (revision === optimizationRevision) optimizationLoading.value = false; }
}
function openOptimization(row: PlanListVo) {
  if (optimizationFailed.value) { void loadOptimizationStatuses(records.value); return; }
  void router.push(insightsLink(row.planId, planOptimizationEntryTab(row, optimizationStatuses.value[row.planId])));
}
const openByPlan = ref<Record<string, string[]>>({});
const pageNum = ref(1), pageSize = ref(10), compact = ref(false), showTools = ref(true);
const hasControlTools = (row: PlanListVo) => row.smartBidType === 'SMART_BID_CUSTOM';
const readOnlyRole = computed(() => user.me?.memberRole === 'VIEWER');
const toolsColumnVisible = computed(() => !readOnlyRole.value && showTools.value && records.value.some(hasControlTools));
type SortField = MetricField;
const metricTemplate = ref<PlanMetricTemplate>('PAYMENT'), displayedMetricTemplate = ref<PlanMetricTemplate>('PAYMENT');
const metricColumns = computed(() => metricTemplates[displayedMetricTemplate.value].columns);
const tableColumns = computed(() => campaignTableColumns(displayedMetricTemplate.value, toolsColumnVisible.value)
  .filter(column => !readOnlyRole.value || column.key !== 'optimization'));
const columnWidthsStorageKey = computed(() => columnWidthsPreferenceKey(user.me?.tenantId, user.me?.userId));
const { tableRef, columnWidth, tableStyle, resizingColumn, startResize, moveResize, endResize, cancelResize, resizeKey } = useCampaignColumnResize(tableColumns, columnWidthsStorageKey);
const templateStorageKey = computed(() => templatePreferenceKey(user.me?.tenantId, user.me?.userId));
try { if (templateStorageKey.value && localStorage.getItem(templateStorageKey.value) === 'NET') metricTemplate.value = displayedMetricTemplate.value = 'NET'; } catch { /* Use defaults if storage is unavailable. */ }
function selectMetricTemplate(value: PlanMetricTemplate) {
  if (!(value in metricTemplates)) return;
  if (metricTemplate.value === value) { if (!loading.value && displayedMetricTemplate.value !== value) void load(); return; }
  if (sortField.value && sortField.value !== 'name' && !metricTemplates[value].columns.some(column => column.field === sortField.value)) sortField.value = '';
  metricTemplate.value = value;
}
const sortField = ref<SortField | 'name' | ''>(''), sortDescending = ref(true);
const summary = ref<PageResult<PlanListVo>['summary']>();
const bindingPeriods = ref<NonNullable<PageResult<PlanListVo>['bindingPeriods']>>({});
const incompleteBindings = ref<string[]>([]);
const usageStatus = (row: PlanListVo) => bindingUsageLabel(row.costYuan,bindingPeriods.value[row.accountId || ''],
  ...displayedRange.value,incompleteBindings.value.includes(row.accountId || ''));
const displayedFilters = ref<PlanFilters>();
const campaignTrend = ref<CampaignStatisticsTrend>(), trendLoading = ref(false), trendError = ref(''), trendVersion = ref(0);
let trendSerial = 0, trendLoadedAt = 0, trendNeedsRefresh = false;
function clearCampaignTrend(refresh: boolean) { trendSerial++; trendVersion.value++; campaignTrend.value = undefined; trendLoading.value = false; trendError.value = ''; trendLoadedAt = 0; trendNeedsRefresh = refresh; }
async function loadCampaignTrend(refresh = false) {
  if (!displayedFilters.value || loading.value || metricTemplate.value !== displayedMetricTemplate.value || trendLoading.value) return;
  if (!refresh && campaignTrend.value && Date.now() - trendLoadedAt < 60000) return;
  const serial = ++trendSerial, filters = { ...displayedFilters.value, refreshStatistics: refresh || trendNeedsRefresh };
  trendLoading.value = true; trendError.value = '';
  try {
    const result = await getCampaignTrend(filters);
    if (serial !== trendSerial) return;
    if (result.metricTemplate !== filters.metricTemplate || result.statisticsRange.startDate !== filters.startDate || result.statisticsRange.endDate !== filters.endDate) throw new Error('趋势范围不匹配');
    campaignTrend.value = result; trendLoadedAt = Date.now(); trendNeedsRefresh = false;
  } catch { if (serial === trendSerial) trendError.value = '趋势数据加载失败，请重试'; }
  finally { if (serial === trendSerial) trendLoading.value = false; }
}
const actingId = ref(''), transferringId = ref('');
const statisticsRange = ref<StatisticsRange>(recentRange(1));
const rangeDraft = ref<StatisticsRange>([...statisticsRange.value]);
const displayedRange = ref<StatisticsRange>([...statisticsRange.value]);
const calendarStart = ref<string | null>(null);
const pickerDate = (day: string) => new Date(`${day}T00:00:00`);
const rangeShortcuts = [
  { text: '今天', value: () => recentRange(1).map(pickerDate) },
  { text: '昨天', value: () => { const day = shiftDay(shanghaiToday(), -1); return [pickerDate(day), pickerDate(day)]; } },
  ...[7, 30, 180].map(days => ({ text: `近${days}天`, value: () => recentRange(days).map(pickerDate) })),
];
function calendarDay(date: Date) { return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`; }
function disabledStatisticsDate(date: Date) {
  const day = calendarDay(date);
  if (day > shanghaiToday()) return true;
  return calendarStart.value != null && Math.abs(Date.parse(`${day}T00:00:00Z`) - Date.parse(`${calendarStart.value}T00:00:00Z`)) / 86400000 >= 180;
}
function onRangeCalendar(values: [Date, Date | null]) { calendarStart.value = values[1] ? null : calendarDay(values[0]); }
function onRangeVisible(visible: boolean) { if (!visible) calendarStart.value = null; }
function applyStatisticsRange(value: StatisticsRange | null) {
  calendarStart.value = null;
  if (!value) { rangeDraft.value = [...statisticsRange.value]; return; }
  const error = rangeError(value);
  if (error) { ElMessage.warning(error); rangeDraft.value = [...statisticsRange.value]; return; }
  statisticsRange.value = [...value];
}
const tools = ['一键起量', '素材追投'];
const quickReportOpen = ref(false), quickReportPlan = ref<PlanListVo>(), quickReportKind = ref('');
const quickReportTask = ref<ControlTask>(), quickReportTasks = ref<ControlTask[]>([]);
const quickReportLoading = ref(false), quickReportError = ref(''), quickReportRange = ref<StatisticsRange>(recentRange(7));
let quickReportSerial = 0;
function canViewToolReport(row: PlanListVo, tool: string) { return !isDeleted(row) && hasControlTools(row) && !!row.qcPlanId && ['一键起量', '素材追投'].includes(tool); }
function openToolReport(row: PlanListVo, tool: string) {
  if (!canViewToolReport(row, tool)) return;
  quickReportPlan.value = row; quickReportKind.value = tool; quickReportRange.value = [...displayedRange.value]; quickReportOpen.value = true;
  void loadQuickReportTasks();
}
async function loadQuickReportTasks() {
  const turn = ++quickReportSerial, planId = quickReportPlan.value?.planId, kind = quickReportKind.value;
  quickReportTask.value = undefined; quickReportTasks.value = []; quickReportError.value = ''; quickReportLoading.value = true;
  if (!quickReportOpen.value || !planId) { quickReportLoading.value = false; return; }
  try {
    const tasks = await listControlTasks(planId, kind, [...quickReportRange.value]);
    if (turn !== quickReportSerial || !quickReportOpen.value) return;
    quickReportTasks.value = tasks.filter(task => task.task_status !== 'DELETED').sort((a, b) => (b.create_time || '').localeCompare(a.create_time || ''));
    quickReportTask.value = quickReportTasks.value[0];
  } catch (e: any) { if (turn === quickReportSerial && quickReportOpen.value) quickReportError.value = e?.response?.data?.message || e?.message || '调控任务加载失败，请重试'; }
  finally { if (turn === quickReportSerial) quickReportLoading.value = false; }
}
function selectQuickReportTask(id: string) { quickReportTask.value = quickReportTasks.value.find(task => task.id === id); }
watch(quickReportOpen, value => { if (!value) { quickReportSerial++; quickReportLoading.value = false; quickReportTask.value = undefined; quickReportTasks.value = []; quickReportError.value = ''; } });
onUnmounted(() => { quickReportSerial++; });
const operationOpen = ref(false), operationKind = ref(''), operationPlan = ref<PlanListVo | null>(null);
const confirmOpen = ref(false), confirmPlan = ref<PlanListVo | null>(null);
type ConfirmMode = 'normal' | 'switch' | 'resume-for-transfer';
const confirmMode = ref<ConfirmMode>('normal');
const activationVerb = computed(() => confirmMode.value === 'switch' ? '转投' : '恢复');
const restorePending = ref(false), restoreError = ref('');
const restoreBlockedReason = computed(() => confirmPlan.value ? restoreUnavailableReason(confirmPlan.value, shanghaiToday()) : '');
const deleteOpen = ref(false), deleteTarget = ref<PlanListVo | null>(null), deletingId = ref('');
const platformOptions = [{ value: 'ALL', label: '商品全域投放' }, { value: 'STANDARD', label: '标准投放' }];
const bidOptions = [{ value: 'SMART_BID_CONSERVATIVE', label: '放量投放' }, { value: 'SMART_BID_CUSTOM', label: '控成本投放' }];
try { const settings = JSON.parse(localStorage.getItem('lynx.campaign.display') || '{}'); compact.value = settings.compact === true; showTools.value = settings.showTools !== false; if ([10, 20, 50].includes(settings.pageSize)) pageSize.value = settings.pageSize; } catch { /* Use defaults for invalid preferences. */ }
watch([compact, showTools, pageSize], () => { try { localStorage.setItem('lynx.campaign.display', JSON.stringify({ compact: compact.value, showTools: showTools.value, pageSize: pageSize.value })); } catch { /* Display remains usable when storage is unavailable. */ } });
const budgetText = (value?: number | null) => value == null ? '—' : `¥${Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 })}`;
const goalText = (value?: number | null) => value == null ? '—' : Number(value).toString();
const fullDate = (date: string) => date.slice(0, 10);
const isDeleted = (row: PlanListVo) => planStatusDisplay(row.status,row.qcStatus).group === 'DELETED';
const canManage = (row: PlanListVo) => !readOnlyRole.value && !isDeleted(row) && user.paidAccess && row.canEdit === true;
const canQuickEditSettings = (row: PlanListVo) => canManage(row) && (!!row.qcPlanId || row.status === 'PAUSED' && row.qcStatus === 'TRANSFER_ARCHIVED');
const canAct = (row: PlanListVo) => row.qcStatus === 'TRANSFER_ARCHIVED'
  ? row.canTransfer && !readOnlyRole.value && user.paidAccess : canManage(row);
const canShowTransfer = (row: PlanListVo) => row.status === 'PAUSED'
  ? row.canTransfer === true && canAct(row)
  : !!row.qcPlanId && canManage(row) && row.canTransfer !== false;
const isDraft = (row: PlanListVo) => row.status === 'DRAFT' && !row.qcPlanId && row.source !== 'EXTERNAL';
const canDelete = (row: PlanListVo) => !readOnlyRole.value && !isDeleted(row) && user.paidAccess && (
  row.status === 'PAUSED' && row.qcStatus === 'TRANSFER_ARCHIVED' ||
  (row.qcPlanId
    ? row.status !== 'SUBMITTING' && accounts.value.some(a => a.accountId === row.accountId && a.status === 'ACTIVE')
    : row.status === 'DRAFT' && row.source !== 'EXTERNAL'));
const canSwitchDraft = (row: PlanListVo) => !readOnlyRole.value && user.paidAccess && !row.qcPlanId && row.source !== 'EXTERNAL' && ['DRAFT', 'REJECTED'].includes(row.status);
const alertsOf = (id: string) => openByPlan.value[id] || [];
const filtered = computed(() => records.value);
const pagedRows = computed(() => records.value);
const AUTO_REFRESH_MS = 30_000;
let loadTimer: ReturnType<typeof setTimeout> | undefined;
let autoRefreshTimer: ReturnType<typeof setTimeout> | undefined;
let autoRefreshController: AbortController | undefined;
let requestVersion = 0;
let unmounted = false;
function scheduleLoad() {
  requestVersion++;
  clearTimeout(autoRefreshTimer);
  autoRefreshController?.abort();
  clearTimeout(loadTimer);
  loadTimer = setTimeout(() => void load(), 250);
}
function scheduleAutoRefresh() {
  clearTimeout(autoRefreshTimer);
  if (!unmounted) autoRefreshTimer = setTimeout(refreshInBackground, AUTO_REFRESH_MS);
}
async function refreshInBackground() {
  if (document.visibilityState !== 'visible' || syncing.value || createOpen.value || resizingColumn.value ||
      actingId.value || transferringId.value || deletingId.value || operationOpen.value ||
      confirmOpen.value || deleteOpen.value || quickReportOpen.value || insightsPlanId.value || optimizationPlanId.value) {
    scheduleAutoRefresh();
    return;
  }
  const controller = new AbortController();
  autoRefreshController = controller;
  try { await load(false, controller.signal); }
  finally { if (autoRefreshController === controller) autoRefreshController = undefined; }
}
watch([keyword, status, deliveryPlatform, bidType, createdWithin, pageSize, accountId, sortField, sortDescending, statisticsRange, metricTemplate], () => { pageNum.value = 1; scheduleLoad(); });
watch(pageNum, scheduleLoad);
watch(accountId, () => {
  loadIssue.value = syncIssue.value = undefined;
  syncWarning.value = '';
  loading.value = true;
  displayedFilters.value = undefined;
  clearCampaignTrend(false);
  records.value = []; total.value = 0; summary.value = undefined;
  hasSeenPlans.value = false;
});
watch(() => user.paidAccess, paid => {
  if (paid) return;
  operationOpen.value = confirmOpen.value = deleteOpen.value = quickReportOpen.value = false;
  if (showOptimization.value || insightsTab.value === 'controls') closeInsights();
});
onUnmounted(() => {
  unmounted = true;
  clearTimeout(loadTimer); clearTimeout(autoRefreshTimer); autoRefreshController?.abort();
  requestVersion++; trendSerial++; optimizationRevision++;
});
function toggleSort(field: SortField | 'name') { sortDescending.value = sortField.value === field ? !sortDescending.value : field !== 'name'; sortField.value = field; }
function remainingDays(date: string) {
  const now = new Date(); now.setHours(0, 0, 0, 0);
  const days = Math.round((new Date(`${date}T00:00:00`).getTime() - now.getTime()) / 86400000);
  return days < 0 ? '投放时间已结束' : days === 0 ? '今日结束' : `剩余 ${days} 天`;
}
function openOperation(title: string, row: PlanListVo) { operationKind.value = title; operationPlan.value = row; operationOpen.value = true; }
async function load(refreshStatistics = false, signal?: AbortSignal) {
  if (unmounted) return;
  clearTimeout(autoRefreshTimer);
  if (!signal) autoRefreshController?.abort();
  const version = ++requestVersion;
  const isCurrent = () => version === requestVersion && !signal?.aborted;
  const requestedTemplate = metricTemplate.value;
  const filters = queryFilters();
  if (!signal) { loading.value = true; summaryLoading.value = true; }
  const plansTask = (async () => {
    try {
      const result = await listPlans(pageNum.value, pageSize.value, { ...filters, refreshStatistics }, signal, true);
      if (!isCurrent()) return;
      if ((result.metricTemplate || 'PAYMENT') !== requestedTemplate) throw new Error('指标模板与报表不匹配');
      if (!displayedFilters.value || campaignTrendScope(displayedFilters.value) !== campaignTrendScope(filters) || refreshStatistics) clearCampaignTrend(refreshStatistics);
      displayedFilters.value = filters;
      records.value = result.records; total.value = result.total; summary.value = result.summary;
      bindingPeriods.value = result.bindingPeriods || {};
      incompleteBindings.value = result.incompleteBindings || [];
      loadIssue.value = undefined;
      if (result.total > 0) hasSeenPlans.value = true;
      displayedMetricTemplate.value = requestedTemplate;
      try { if (templateStorageKey.value) localStorage.setItem(templateStorageKey.value, requestedTemplate); } catch { /* Storage is optional. */ }
      if (result.statisticsRange) displayedRange.value = [result.statisticsRange.startDate, result.statisticsRange.endDate];
      if (!readOnlyRole.value && user.paidAccess) {
        const statusesTask = loadOptimizationStatuses(result.records, signal);
        if (signal) await statusesTask;
      }
    } catch (cause) { if (isCurrent() && !signal) loadIssue.value = planIssue(cause); }
    finally { if (isCurrent() && !signal) { loading.value = false; summaryLoading.value = false; } }
  })();
  const alertsTask = (async () => {
    if (readOnlyRole.value || !user.paidAccess) return;
    const actions = await listActions(signal).catch(() => signal ? undefined : []);
    if (!isCurrent() || !actions) return;
    const grouped: Record<string, string[]> = {};
    for (const row of actions) if (row.open) { const list = grouped[row.planId] ||= []; if (!list.includes(row.type)) list.push(row.type); }
    openByPlan.value = grouped;
  })();
  try { await Promise.all([plansTask, alertsTask]); }
  finally { if (isCurrent()) scheduleAutoRefresh(); }
}
function queryFilters() { return { keyword: keyword.value, status: status.value, platform: deliveryPlatform.value, bidType: bidType.value, createdWithin: createdWithin.value, accountId: accountId.value, sortField: sortField.value, descending: sortDescending.value, startDate: statisticsRange.value[0], endDate: statisticsRange.value[1], metricTemplate: metricTemplate.value }; }
async function syncRemote(notify = true) {
  if (syncing.value) return;
  if (!user.authorizationAccess || needsAuthorization.value || authorizationExpired.value) return load();
  const requestedAccount = accountId.value;
  syncingAccount.value = requestedAccount;
  syncIssue.value = undefined;
  syncWarning.value = '';
  try {
    const result = await syncPlans(requestedAccount || undefined);
    if (unmounted || accountId.value !== requestedAccount) return;
    // A partial failure in the all-accounts view must not hide other shops' plans.
    const scope = result.accounts.filter(a => !requestedAccount || a.accountId === requestedAccount);
    if (scope.length && scope.every(a => a.warnings.some(w => /授权已?失效|重新授权/.test(w)))) {
      syncIssue.value = 'authorization';
    } else if (scope.length && scope.every(a => a.warnings.some(w => w.startsWith('计划同步：')))) {
      syncIssue.value = 'data';
    }
    syncWarning.value = result.accounts.flatMap(a => a.warnings.map(w => `${accounts.value.find(x => x.accountId === a.accountId)?.accountName || a.accountId}：${w}`)).join('；');
    if (notify && !syncWarning.value) ElMessage.success(result.accounts.length ? '账户计划已同步' : '没有可同步的有效授权账户');
    await load(true);
  } catch (cause) {
    if (unmounted || accountId.value !== requestedAccount) return;
    syncIssue.value = planIssue(cause);
    syncWarning.value = '千川同步失败，已保留最近同步的计划，请稍后刷新重试。';
  }
  finally { syncingAccount.value = undefined; }
}
async function onAct(row: PlanListVo, mode: ConfirmMode = 'normal', knownContext?: PlanTransferContext) {
  if (actingId.value || transferringId.value || deletingId.value || !canAct(row)) return;
  const asTransfer = mode === 'switch';
  restorePending.value = false; restoreError.value = '';
  if (row.qcStatus === 'TRANSFER_ARCHIVED' || asTransfer) {
    actingId.value = row.planId;
    try {
      const context = knownContext ?? await getPlanTransfer(row.planId);
      if (context.pendingKey) {
        restorePending.value = true;
        restoreError.value = context.pendingError || `${asTransfer ? '转投' : '恢复'}结果待确认，请查询当前状态。`;
      }
    } catch { ElMessage.warning('暂时无法核查转投状态，请稍后重试。'); return; }
    finally { actingId.value = ''; }
  }
  confirmMode.value = mode;
  confirmPlan.value = row; confirmOpen.value = true;
}
async function verifyRestore() {
  const row = confirmPlan.value;
  if (!row || actingId.value || !restorePending.value) return;
  actingId.value = row.planId;
  try {
    const { plan, result } = await checkTransferredRestore(row.planId);
    const feedback = transferredRestoreFeedback(plan, result, activationVerb.value);
    if (feedback.pending) { restoreError.value = feedback.message; return; }
    restorePending.value = false; confirmOpen.value = false;
    ElMessage({ type: feedback.type, message: feedback.message });
    await load();
  } catch { restoreError.value = `暂时无法查询${activationVerb.value}结果，请稍后再查。`; }
  finally { actingId.value = ''; }
}
async function confirmAction(pauseReason?: PlanPauseReason) {
  const row = confirmPlan.value;
  if (!row || actingId.value || restorePending.value || !canAct(row) || !['DELIVERING', 'PAUSED'].includes(row.status)) return;
  const restoring = row.status === 'PAUSED';
  const transferred = restoring && (confirmMode.value === 'switch' || row.qcStatus === 'TRANSFER_ARCHIVED');
  const resumeForTransfer = confirmMode.value === 'resume-for-transfer';
  const verb = activationVerb.value;
  if (!restoring && !isPlanPauseReason(pauseReason)) { ElMessage.warning('请选择暂停原因'); return; }
  if (restoring) {
    const reason = restoreUnavailableReason(row, shanghaiToday());
    if (reason) { ElMessage.warning(reason); return; }
  }
  actingId.value = row.planId;
  try {
    await actPlan(row.planId, restoring ? 'ENABLE' : 'DISABLE', pauseReason, transferred || resumeForTransfer);
    confirmOpen.value = false;
    if (restoring) {
      try {
        const latest = await syncPlanDetail(row.planId, true);
        const feedback = restoreResultFeedback(latest, verb);
        if (resumeForTransfer && feedback.type === 'success') {
          await router.push(`/campaigns/${row.planId}/transfer?step=2`);
          return;
        }
        if (resumeForTransfer) ElMessage.warning('恢复指令已提交，计划恢复投放后可继续转投。');
        else ElMessage({ type: feedback.type, message: feedback.message });
      } catch { ElMessage.warning(`${verb}指令已提交，暂未获取最新状态，请刷新核查。`); }
    } else ElMessage.success('计划已暂停');
    await load();
  }
  catch (cause) {
    const failure = requestFailure(cause, { method: 'POST' });
    if (failure.kind === 'CANCELLED' || failure.kind === 'LOGIN') return;
    if (resumeForTransfer) {
      confirmOpen.value = false;
      ElMessage.warning(failure.kind === 'UNCERTAIN' ? '恢复结果待确认，请先查看计划状态。' : '暂时无法恢复投放，请刷新后重试。');
      await load();
    } else if (transferred) {
      if (failure.kind === 'UNCERTAIN') {
        restorePending.value = true;
        restoreError.value = `${verb}结果待确认，请查询当前状态。`;
      } else { confirmOpen.value = false; failure.notifyOnce(ElMessage.warning); await load(); }
    }
  }
  finally { actingId.value = ''; }
}
function onDelete(row: PlanListVo) {
  if (deletingId.value || actingId.value || transferringId.value || !canDelete(row)) return;
  deleteTarget.value = row; deleteOpen.value = true;
}
async function confirmDelete() {
  const row = deleteTarget.value;
  if (!row || deletingId.value || !canDelete(row)) return;
  deletingId.value = row.planId;
  try {
    await deletePlan(row.planId, row.qcStatus === 'TRANSFER_ARCHIVED');
    requestVersion++;
    deleteOpen.value = false; deleteTarget.value = null;
    records.value = records.value.filter(p => p.planId !== row.planId);
    total.value = Math.max(0, total.value - 1);
    pageNum.value = Math.min(pageNum.value, Math.max(1, Math.ceil(total.value / pageSize.value)));
    ElMessage.success('计划已删除');
    await nextTick(); clearTimeout(loadTimer);
    await load(true);
  } catch { /* Keep the confirmation open; API interceptor displays the platform error. */ }
  finally { deletingId.value = ''; }
}
async function onTransfer(row: PlanListVo) {
  if (transferringId.value || actingId.value || deletingId.value || !canShowTransfer(row)) return;
  if (row.qcStatus === 'TRANSFER_ARCHIVED') {
    await onAct(row, 'switch');
    return;
  }
  transferringId.value = row.planId;
  let context: PlanTransferContext;
  let targetPlan = row;
  let mode: ConfirmMode = 'switch';
  try {
    context = await getPlanTransfer(row.planId);
    if (!context.reuse || !context.counterpartPlanId) {
      if (row.status === 'PAUSED' && context.requiresResume) mode = 'resume-for-transfer';
      else {
        await router.push(`/campaigns/${row.planId}/transfer?step=2`);
        return;
      }
    } else if (row.status !== 'PAUSED') {
      if (!context.available && !context.pendingKey) {
        ElMessage.warning(context.reason || '暂时无法转投，请稍后重试。');
        return;
      }
      const target = await getPlan(context.counterpartPlanId, { quiet: true });
      if (target.planId !== context.counterpartPlanId || target.status !== 'PAUSED' || target.accountId !== row.accountId) {
        ElMessage.warning('关联计划状态已变化，请刷新列表后再操作。');
        return;
      }
      targetPlan = { ...target, canEdit: row.canEdit, canTransfer: true };
    }
  } catch {
    ElMessage.warning('暂时无法核查转投状态，请稍后重试。');
    return;
  } finally { transferringId.value = ''; }
  await onAct(targetPlan, mode, context);
}
async function exportRows() {
  if (loading.value || metricTemplate.value !== displayedMetricTemplate.value) return;
  const template = displayedMetricTemplate.value;
  const exportPrincipal = [user.me?.tenantId,user.me?.userId].join('/');
  const exportFilters = { ...(displayedFilters.value || queryFilters()), startDate: displayedRange.value[0], endDate: displayedRange.value[1], metricTemplate: template };
  let rows: PlanListVo[];
  let periods: NonNullable<PageResult<PlanListVo>['bindingPeriods']>;
  let incomplete: string[];
  {
    try {
      const first = await listPlans(1, 100, exportFilters);
      if ((first.metricTemplate || 'PAYMENT') !== template) throw new Error('导出指标模板不匹配');
      periods = first.bindingPeriods || {};
      incomplete = (first.incompleteBindings || []).slice().sort();
      const fingerprint = bindingPeriodFingerprint(periods);
      rows = [...first.records];
      for (let page = 2; page <= Math.ceil(first.total / 100); page++) {
        const next = await listPlans(page, 100, exportFilters);
        if ((next.metricTemplate || 'PAYMENT') !== template || next.total !== first.total ||
            bindingPeriodFingerprint(next.bindingPeriods) !== fingerprint ||
            JSON.stringify((next.incompleteBindings || []).slice().sort()) !== JSON.stringify(incomplete)) throw new Error('导出范围已变化');
        rows.push(...next.records);
      }
      if (new Set(rows.map(row => row.planId)).size !== first.total) throw new Error('导出范围已变化');
      if (exportPrincipal !== [user.me?.tenantId,user.me?.userId].join('/')) throw new Error('工作空间已变化');
    } catch { ElMessage.warning('导出范围已变化或数据暂未同步，请刷新后重试。'); return; }
  }
  // Neutralize spreadsheet formulas in names and IDs before producing CSV.
  const cell = (value: unknown) => { let s = value == null ? '' : String(value); if (/^[=+\-@\t\r]/.test(s)) s = `'${s}`; return `"${s.replaceAll('"', '""')}"`; };
  const header = ['计划名称', '计划ID', '状态', '投放方式', '每日预算', '净成交ROI目标', '投放开始日期', '投放结束日期', ...metricTemplates[template].columns.map(column => column.kind === 'rate' ? `${column.label}(%)` : column.label), '统计开始日期', '统计结束日期', '数据同步时间','绑定编号','绑定起点（北京时间）','绑定截止（北京时间）','数据状态'];
  const csv = [header, ...rows.map(r => [r.name, r.qcPlanId || r.planId, planStatusLabel(r.status,r.qcStatus), BID_TYPE[r.smartBidType || ''], r.budget, r.roi2Goal, r.startDate, r.endDate, ...metricRowValues(r, template), exportFilters.startDate, exportFilters.endDate, r.snapshotTs,
    r.accountId, attributionTime(periods[r.accountId || '']?.startedAt), attributionTime(periods[r.accountId || '']?.endedAt),
    bindingUsageLabel(r.costYuan,periods[r.accountId || ''],exportFilters.startDate,exportFilters.endDate,incomplete.includes(r.accountId || ''))])].map(row => row.map(cell).join(',')).join('\r\n');
  const url = URL.createObjectURL(new Blob(['\uFEFF', csv], { type: 'text/csv;charset=utf-8;' }));
  const link = document.createElement('a'); link.href = url; link.download = `投放计划-${new Date().toLocaleDateString('sv-SE')}.csv`; link.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
  ElMessage.success(`已导出 ${rows.length} 条计划`);
}
onMounted(async () => {
  await nextTick();
  clearTimeout(loadTimer);
  await load();
  if (!unmounted && !loadIssue.value && !readOnlyRole.value && accounts.value.some(a => a.status === 'ACTIVE')) await syncRemote(false);
  initializing.value = false;
});
</script>

<style scoped>
.overview-heading { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 12px; }
.overview-heading span { display: inline-flex; gap: 6px; align-items: center; color: #6b7090; font-size: 13px; }
.overview-heading .el-icon { font-size: 15px; }
.plan-table.without-tools.setup-table { min-width: 1100px; }
.setup-table col:first-child { width: 18%; }
.setup-table col:nth-child(2), .setup-table col:nth-child(5) { width: 8%; }
.setup-table col:nth-child(6) { width: 6%; }
.setup-table col:nth-child(8), .setup-table col:nth-child(9) { width: 12%; }
.setup-empty { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; min-height: 172px; padding: 12px 8px; box-sizing: border-box; text-align: center; background: #fafaff; border-bottom: 1px solid #eeeff9; color: #696e90; font-size: 14px; line-height: 21px; }
.setup-empty span { display: grid; place-items: center; height: 42px; width: 42px; border-radius: 14px; background: #eeedff; }
.setup-empty img { width: 24px; height: 24px; }
.setup-empty strong { margin-top: 4px; font-size: 16px; line-height: 24px; color: #1a1b2e; }
.setup-empty p { margin: 0; }
.setup-empty :is(a, button) { margin-top: 3px; color: #514df1; font: inherit; font-weight: 600; text-decoration: none; border: 0; padding: 0; background: transparent; cursor: pointer; }
.setup-empty :is(a, button):hover { text-decoration: underline; }
.plan-table th { position: relative; }
.column-resizer { position: absolute; top: 0; bottom: 0; right: -4px; width: 8px; z-index: 2; cursor: col-resize; touch-action: none; outline: none; }
.plan-table th:last-child > .column-resizer { right: 0; }
.column-resizer::after { content: ''; position: absolute; left: 3px; top: 8px; bottom: 8px; width: 1px; background: #dad8eb; opacity: 0; transition: opacity .12s; }
.plan-table th:hover > .column-resizer::after, .column-resizer:focus-visible::after, .column-resizer--active::after { opacity: 1; }
.column-resizer:focus-visible::after, .column-resizer--active::after { background: #6860ef; width: 2px; }
.plan-table.is-resizing { user-select: none; }
.plan-table .sort-heading { max-width: 100%; min-width: 0; padding-right: 4px; }
.sort-heading .metric-label { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; min-width: 0; }
.sort-heading .el-icon { flex-shrink: 0; }
.plan-table td { overflow: hidden; }
.schedule-range { overflow: hidden; text-overflow: ellipsis; }

.metric-label { text-decoration: underline dashed #aaa8ba; text-underline-offset: 4px; cursor: help; }
.metric-label:focus-visible { outline: 2px solid #575cf6; outline-offset: 4px; border-radius: 2px; }
:global(.campaign-metric-tooltip) { max-width: 320px; color: #45445c; font-size: 12px; line-height: 1.7; }
.template-trigger { gap: 6px; color: #575cf6; }
:global(.campaign-template-menu .el-dropdown-menu__item) { gap: 8px; padding: 10px 14px; }
:global(.campaign-template-menu .is-active) { color: #575cf6; background: #f0eeff; }
.template-check { width: 16px; margin-right: 0; }
.template-badge { margin-left: 20px; padding: 2px 5px; color: #7775ad; background: #f0eeff; border-radius: 4px; font-size: 11px; }
.statistics-picker { display: flex; flex-direction: column; gap: 4px; }
.statistics-picker :deep(.el-date-editor) { width: 300px; height: 38px; border-radius: 10px; }
@media (max-width: 700px) {
  .statistics-picker { flex: 1; min-width: 0; }
  .statistics-picker :deep(.el-date-editor) { width: 100%; min-width: 0; box-sizing: border-box; }
  .title-actions { width: 100%; }
  .overview .section-heading { align-items: flex-start; flex-direction: column; gap: 8px; }
  :global(.campaign-date-picker) { max-width: calc(100vw - 24px); max-height: 75vh; overflow: auto; }
  :global(.campaign-date-picker .el-date-range-picker) { width: calc(100vw - 24px); min-width: 0; }
  :global(.campaign-date-picker .el-picker-panel__sidebar) { position: static; width: 100%; display: flex; flex-wrap: wrap; }
  :global(.campaign-date-picker .el-picker-panel__shortcut) { width: auto; }
  :global(.campaign-date-picker .el-picker-panel__body) { display: block; margin-left: 0; min-width: 0; width: 100%; }
  :global(.campaign-date-picker .el-date-range-picker__content) { display: block; float: none; width: 100%; border: 0; box-sizing: border-box; }
}
.number-cell .statistics-date { display: block; margin-top: 5px; font-size: 10px; line-height: 16px; color: #7c7f99; white-space: nowrap; }
.campaign-page { --el-color-primary: #575cf6; --el-color-primary-light-3: #9189f8; --el-color-primary-light-9: #f0eeff; --el-border-radius-base: 8px; color: #303044; }
.title-row, .title-group, .title-actions, .section-heading, .toolbar, .toolbar-left, .toolbar-right, .pager { display: flex; align-items: center; }
.title-row { justify-content: space-between; gap: 16px; margin: 8px 0 19px; }.title-group { gap: 14px; }
h1 { margin: 0; padding-right: 14px; border-right: 3px solid #575cf6; font-size: 24px; line-height: 24px; font-weight: 750; }.platform-chip { padding: 5px 12px; font-size: 12px; border-radius: 20px; color: #fff; background: #575cf6; }
.title-actions { gap: 10px; }.snapshot-label { display: flex; gap: 8px; align-items: center; background: #fff; padding: 10px 14px; border: 1px solid #e9e8f1; border-radius: 8px; font-size: 12px; color: #666679; }.trial-alert { margin-bottom: 20px; }
.panel { background: #fff; border: 1px solid #eeedf6; border-radius: 24px; padding: 24px 32px 28px; box-shadow: 0 2px 8px #24204003; }.overview { margin-bottom: 24px; padding-bottom: 24px; }.section-heading { justify-content: space-between; margin-bottom: 18px; }.overview .section-heading { margin-bottom: 16px; }
h2 { margin: 0; font-size: 18px; line-height: 24px; font-weight: 700; color: #252537; }.section-heading > span { color: #aaa8ba; font-size: 12px; }
.metrics { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 20px; }
.actions-cell button.pause-action { color: #dc777a; }.actions-cell button.enable-action { color: #45aa79; }
.toolbar { justify-content: space-between; gap: 16px; margin-bottom: 20px; flex-wrap: wrap; }.toolbar-left, .toolbar-right { gap: 10px; }
.toolbar :deep(.el-button), .title-actions :deep(.el-button) { height: 38px; margin-left: 0; font-size: 12px; padding: 0 14px; }.toolbar :deep(.el-button .el-icon) { margin-right: 5px; font-size: 14px; }.toolbar :deep(.el-button--primary) { padding: 0 18px; font-size: 13px; box-shadow: 0 3px 8px #575cf618; }
.search-input { width: 300px; }.status-select { width: 134px; }.toolbar :deep(.el-input__wrapper), .toolbar :deep(.el-select__wrapper) { min-height: 38px; font-size: 12px; box-shadow: 0 0 0 1px #e9e8f1 inset; }
.toolbar :deep(.el-input__wrapper.is-focus), .toolbar :deep(.el-select__wrapper.is-focused) { box-shadow: 0 0 0 1px #575cf6 inset; }.toolbar :deep(.square-button), .title-actions :deep(.square-button) { width: 38px; padding: 0; }.toolbar :deep(.square-button .el-icon) { margin: 0; }
.filter-active { color: #575cf6; border-color: #bcb7fb; background: #f7f6ff; }.filter-dot { width: 5px; height: 5px; border-radius: 50%; background: #575cf6; margin-left: 4px; }.column-setting { display: flex; align-items: center; justify-content: space-between; padding: 8px 0; font-size: 13px; }
.selection-bar { display: flex; align-items: center; gap: 12px; font-size: 12px; background: #f4f2ff; color: #575cf6; padding: 4px 12px; border-radius: 8px; margin-bottom: 12px; }.table-scroll { overflow-x: auto; }
.plan-table { border-collapse: collapse; width: 100%; min-width: 1508px; table-layout: fixed; text-align: left; }.plan-table.without-tools { min-width: 1372px; }
th { background: #f7f8fb; padding: 13px 8px; color: #8b899d; font-size: 12px; font-weight: 500; white-space: nowrap; }th:first-child { border-radius: 8px 0 0 8px; padding-left: 12px; }th:last-child { border-radius: 0 8px 8px 0; }
td { vertical-align: top; border-bottom: 1px solid #f0eff5; padding: 18px 8px; font-size: 12px; line-height: 20px; }td:first-child { padding-left: 12px; }tbody tr:hover, tbody tr.selected { background: #faf9ff; }.compact td { padding-top: 10px; padding-bottom: 10px; }
.plan-table :deep(.el-checkbox) { height: 18px; vertical-align: top; }.plan-table :deep(.el-checkbox__inner) { border-color: #dbd9e9; border-radius: 4px; }.plan-table :deep(.is-checked .el-checkbox__inner) { border-color: #575cf6; }
.sort-heading { display: flex; gap: 4px; align-items: center; border: 0; padding: 0; background: none; color: inherit; font: inherit; cursor: pointer; }.sort-heading .el-icon { font-size: 11px; color: #c2bfce; }.sort-heading .sort-active { color: #575cf6; }
.plan-name { display: block; max-width: 100%; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; font-size: 13px; font-weight: 500; color: #55536a; }.plan-name:hover { color: #575cf6; }.plan-id { color: #aaa7b9; font-size: 11px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.product-line { display: flex; gap: 8px; align-items: center; margin-top: 3px; }.product-trigger { display: inline-flex; align-items: center; gap: 4px; color: #88849d; font-size: 11px; background: none; border: 0; padding: 0; line-height: 20px; }.product-trigger:is(button) { cursor: pointer; }.product-trigger:is(button):hover { color: #575cf6; }
.source-tag { color: #7d70e3; background: #f0edff; font-size: 10px; border-radius: 4px; padding: 0 5px; line-height: 16px; }.source-tag.external { background: #f2f3f6; color: #9693a5; }.product-preview { display: flex; gap: 10px; align-items: center; padding: 6px 0; font-size: 12px; }.product-preview .el-image { width: 40px; height: 40px; border-radius: 6px; flex-shrink: 0; }.alert-link { display: block; color: #df726f; font-size: 11px; line-height: 16px; margin-top: 4px; }
.status-pill { display: inline-flex; gap: 5px; align-items: center; border-radius: 20px; font-size: 11px; line-height: 22px; padding: 0 9px; color: #9391a5; background: #f2f2f6; }.status-pill i { width: 5px; height: 5px; border-radius: 50%; background: currentColor; }.status-pill.delivering { background: #eaf8ee; color: #53ac6e; }.status-pill.paused { background: #fff4e9; color: #d5a367; }.status-pill.rejected { color: #d87272; background: #fff0f0; }.status-pill.pending_audit { color: #8680d2; background: #f0efff; }
.settings-cell { color: #878499; font-size: 11px; }.settings-cell > div { display: flex; align-items: center; gap: 2px; white-space: nowrap; }.settings-cell b { color: #625e77; font-weight: 500; }.settings-cell b.roi-goal { color: #45ab76; }.inline-edit { border: 0; background: none; color: #b0a6ed; cursor: pointer; padding: 0 4px; height: 18px; display: inline-flex; align-items: center; opacity: 0; pointer-events: none; transition: opacity .15s; }.inline-edit:hover { color: #575cf6; }tr:hover .inline-edit, tr:focus-within .inline-edit { opacity: 1; pointer-events: auto; }.inline-edit:focus-visible { outline: 2px solid #575cf6; outline-offset: 2px; }.bid-mode { color: #a5a0b8; }.bid-edit { opacity: 0; }tr:hover .bid-edit, .bid-edit:focus-visible { opacity: 1; }
@media (hover: none) { .inline-edit { opacity: 1; pointer-events: auto; } }
.schedule-cell { color: #9b97ad; font-size: 11px; line-height: 19px; }.schedule-cell small { display: block; color: #b4b0c1; font-size: 10px; }.number-cell { color: #504c65; font-size: 14px; font-weight: 600; font-variant-numeric: tabular-nums; white-space: nowrap; }.number-cell small { color: #aba6ba; font-size: 10px; font-weight: 400; }.number-cell.roi-good { color: #46ad77; }
.tools-cell button, .actions-cell button, .actions-cell a { display: flex; align-items: center; justify-content: space-between; color: #8e83df; background: none; border: 0; padding: 0; font-size: 11px; line-height: 20px; cursor: pointer; }.tools-cell button { width: 85px; color: #9995ad; }.tools-cell button span { color: #a897ed; font-size: 14px; }.tools-cell button:hover, .actions-cell a:hover, .actions-cell button:hover { color: #575cf6; }.tools-cell button:disabled, .tools-cell button:disabled span, .actions-cell button:disabled { color: #ccc8d9; cursor: not-allowed; }.actions-cell { padding-left: 14px; }.muted { color: #b0acbd; }
.pager { justify-content: flex-end; gap: 18px; margin-top: 20px; color: #aaa5ba; font-size: 11px; }.pager :deep(.el-pagination) { font-size: 12px; --el-pagination-button-width: 30px; --el-pagination-button-height: 30px; }.pager :deep(.el-pagination button), .pager :deep(.el-pager li) { background: #fff; border: 1px solid #e9e6f3; border-radius: 6px; font-size: 12px; font-weight: 400; }.pager :deep(.el-pager li.is-active) { color: #575cf6; background: #f3f0ff; border-color: #d0c7ff; }.pager :deep(.el-pagination__jump) { margin-left: 8px; color: #aaa5ba; font-size: 11px; }
/* Match the reference typography, including native controls and secondary text. */
.campaign-page { color: #4e5069; }
h1 { font-weight: 700; color: #1a1b2e; }h2 { color: #1a1b2e; }
.section-heading > span { color: #7c7f99; }
.snapshot-label { cursor: pointer; font-size: 13px; height: 38px; color: #4e5069; }.snapshot-label:hover { border-color: #bfc1fc; }
.toolbar :deep(.el-button), .toolbar :deep(.el-input__wrapper), .toolbar :deep(.el-select__wrapper) { font-size: 13px; }
th { color: #7c7f99; padding-top: 12px; padding-bottom: 12px; }
td { font-size: 13px; line-height: 22px; padding-top: 14px; padding-bottom: 14px; }.compact td { padding-top: 8px; padding-bottom: 8px; }
.plan-name { font-size: 13px; font-weight: 400; color: #7c7f99; }.plan-id { font-size: 12px; color: #7c7f99; line-height: 20px; }.product-line { margin-top: 6px; }.product-trigger { font-size: 13px; color: #4e5069; }.source-tag { font-size: 11px; }
.status-pill { font-size: 12px; font-weight: 500; }.status-pill.delivering { color: #0ba05f; }.status-pill.paused { color: #cc8b19; }.status-pill.rejected { color: #d54c54; }
.settings-cell { font-size: 13px; color: #4e5069; }.settings-cell b { font-weight: 500; color: #4e5069; }.settings-cell b.roi-goal { color: #0ba05f; }.bid-mode { color: #4e5069; }.inline-edit { color: #575cf6; padding: 2px 5px; }.schedule-cell { color: #4e5069; font-size: 13px; line-height: 20px; }.schedule-cell small { color: #7c7f99; font-size: 12px; }
.number-cell { color: #1a1b2e; }.number-cell small { color: #7c7f99; font-size: 12px; }.number-cell.roi-good { color: #0ba05f; }
.tools-cell button, .actions-cell button, .actions-cell a { font-size: 13px; line-height: 22px; }.tools-cell button { color: #4e5069; }.tools-cell button span { color: #575cf6; }.actions-cell a, .actions-cell button { color: #4348db; }.actions-cell button.pause-action, .actions-cell button.delete-action { color: #e5484d; }.actions-cell button.enable-action { color: #0ba05f; }.tools-cell button:disabled, .tools-cell button:disabled span, .actions-cell button:disabled { color: #a3a6bb; }
.tool-shortcuts{display:flex;align-items:center;gap:4px;min-height:26px}.tools-cell .tool-name{width:auto;white-space:nowrap}.tools-cell .tool-report{width:22px;height:24px;justify-content:center;color:#575cf6;border-radius:4px}.tools-cell .tool-report:hover{background:#eeedff}.tool-report .el-icon{font-size:16px}.tools-cell .tool-add{width:18px;justify-content:center;font-size:16px;color:#575cf6}.tools-cell button:focus-visible{outline:2px solid #575cf6;outline-offset:2px}
.plan-table .plan-locked { color:var(--el-text-color-secondary);background:none;border:none;padding:6px 0;cursor:pointer;font:inherit;font-size:13px; }
.plan-table .plan-locked:hover,.plan-table .plan-locked:focus-visible { color:var(--el-color-primary); }
.optimization-cell{vertical-align:top}.optimization-status{display:table;border-radius:5px;padding:1px 8px;font-size:12px;line-height:22px;white-space:nowrap;background:#f0eff7;color:#7c7f99}.optimization-status.success{background:#eaf8ef;color:#26976a}.optimization-status.warning{background:#fff4e4;color:#b27b27}.optimization-status.muted{color:#7c7f99}.optimization-link{display:block;margin-top:7px;padding:0;border:0;background:none;color:#575cf6;font:inherit;font-size:12px;cursor:pointer;white-space:nowrap}.optimization-link:hover{color:#4338db}.optimization-link:focus-visible{outline:2px solid #575cf6;outline-offset:3px}
.muted { color: #7c7f99; }.pager { color: #7c7f99; font-size: 12px; }.pager :deep(.el-pagination__jump) { font-size: 12px; color: #7c7f99; }.column-setting { padding: 14px 0; border-bottom: 1px solid #eeeff4; }.column-setting small { display: block; font-size: 11px; color: #7c7f99; margin-top: 5px; }
.toolbar.expanded { margin-bottom: 16px; }
.extra-filters { display: flex; align-items: center; flex-wrap: wrap; gap: 12px 24px; border-top: 1px solid #eeeff4; padding-top: 14px; margin-bottom: 18px; }
.inline-filter-group { display: flex; align-items: center; gap: 12px; font-size: 12px; color: #7c7f99; }
.inline-filter-group > span { white-space: nowrap; }
.inline-filter-group button { height: 30px; padding: 0 13px; border: 1px solid #e6e8f2; border-radius: 16px; color: #4e5069; background: #fff; font: inherit; white-space: nowrap; cursor: pointer; transition: border-color .15s, background .15s; }
.inline-filter-group button:hover { border-color: #a2a5ff; }
.inline-filter-group button.active { color: #575cf6; border-color: #575cf6; background: #f0eeff; }
.inline-filter-group button:focus-visible { outline: 2px solid #575cf6; outline-offset: 2px; }
.density-options { display: flex; background: #f4f5f9; padding: 3px; border-radius: 8px; }.density-options button { border: 0; color: #7c7f99; background: transparent; border-radius: 6px; padding: 5px 10px; font-size: 12px; cursor: pointer; }.density-options button.active { background: #fff; color: #4348db; box-shadow: 0 1px 4px #1a1b2e12; }.settings-hint { font-size: 12px; color: #7c7f99; margin: 14px 0 0; line-height: 20px; }
.snapshot-info { font-size: 13px; }.snapshot-info > span { display: block; color: #7c7f99; font-size: 12px; }.snapshot-info strong { display: block; margin: 5px 0 12px; color: #4e5069; font-weight: 500; }.snapshot-info p { color: #7c7f99; font-size: 12px; line-height: 20px; }.snapshot-note { padding: 10px 12px; border-radius: 8px; background: #f7f8fe; color: #7c7f99; font-size: 12px; }
.product-preview-list { max-height: 300px; overflow-y: auto; }.product-preview { padding: 10px 0; gap: 12px; border-top: 1px solid #eeeff4; }.product-thumbnail { display: grid; place-items: center; width: 48px; height: 48px; background: #f4f5f9; border-radius: 8px; flex-shrink: 0; color: #a0a3bf; font-size: 20px; }.product-preview .el-image { width: 48px; height: 48px; border-radius: 8px; }.product-preview > div { min-width: 0; }.product-preview strong { display: block; font-size: 13px; font-weight: 500; color: #4e5069; line-height: 20px; overflow-wrap: anywhere; }.product-preview div span { display: block; font-size: 12px; color: #7c7f99; margin-top: 4px; overflow-wrap: anywhere; }
.plan-info-cell .plan-name { color: #575cf6; line-height: 21px; }.plan-info-cell .plan-name:hover { color: #4348db; }.plan-info-cell .plan-id { margin-top: 1px; line-height: 21px; }.product-line { margin-top: 8px; min-height: 22px; }.product-trigger { gap: 8px; font-size: 13px; }.goods-thumb { display: inline-grid; place-items: center; width: 22px; height: 22px; background: #f7f8fa; border-radius: 4px; color: #9a9eb6; flex-shrink: 0; }.goods-thumb .el-image { width: 22px; height: 22px; border-radius: 4px; }.goods-thumb > .el-icon { font-size: 16px; }
.settings-cell > div { gap: 4px; line-height: 22px; }.settings-cell b { font-size: 14px; font-weight: 600; }.settings-cell .roi-setting, .settings-cell .roi-setting b { color: #0ba05f; font-size: 13px; }.settings-cell .bid-mode { display: flex; gap: 8px; }
.bid-mode-info { display: inline-flex; align-items: center; gap: 6px; border: 0; background: none; color: inherit; font: inherit; line-height: inherit; padding: 0; cursor: help; }.bid-mode-info .el-icon { color: #7c7f99; font-size: 12px; }.bid-mode-info:focus-visible { outline: 2px solid #575cf6; outline-offset: 2px; }
.transfer-link { gap: 4px; }.transfer-link.transfer-pending { opacity: 1; pointer-events: none; }.transfer-link:disabled { cursor: wait; }
.transfer-link :deep(.el-icon svg) { width: 12px; height: 12px; }
.schedule-range { display: block; white-space: nowrap; }.schedule-cell small { display: block; margin-top: 1px; line-height: 20px; }
.number-cell strong { font: inherit; font-weight: 600; line-height: 22px; }.number-cell.gmv-cell { color: #4e5069; }.number-cell small { font-weight: 400; }.metric-change-line { display: flex; align-items: center; margin-top: 1px; min-height: 20px; }.roi-line { display: flex; align-items: baseline; flex-wrap: wrap; column-gap: 8px; }.roi-line strong.roi-good { color: #0ba05f; }.roi-line strong.roi-low { color: #e5484d; }
@media (max-width: 1100px) { .toolbar-left { flex-wrap: wrap; }.search-input { width: 250px; }.panel { padding: 24px; }.metrics { gap: 12px; } }
@media (max-width: 700px) { .title-row { align-items: flex-start; flex-direction: column; gap: 16px; }.title-group { flex-wrap: wrap; gap: 12px; }h1 { font-size: 21px; }.panel { padding: 20px 16px; border-radius: 18px; }.metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }.toolbar-left { width: 100%; }.search-input { width: 100%; order: 3; }.toolbar-right { flex-wrap: wrap; }.pager { flex-wrap: wrap; justify-content: flex-start; }.pager :deep(.el-pagination) { flex-wrap: wrap; row-gap: 10px; } }
.plan-info-cell .plan-name { color: #34374f; font-size: 14px; font-weight: 600; line-height: 22px; }
tr:hover .plan-info-cell .plan-name, tr:focus-within .plan-info-cell .plan-name { color: #575cf6; }
.product-line { flex-wrap: wrap; }
.product-image-trigger { border-radius: 6px; flex-shrink: 0; }
.product-image-trigger:hover, .product-image-trigger:focus-visible { outline: 2px solid #575cf6; outline-offset: 2px; }
.goods-thumb { width: 36px; height: 36px; border: 1px solid #eeedf6; border-radius: 6px; overflow: hidden; }
.goods-thumb .el-image { width: 100%; height: 100%; border-radius: 6px; }
.review-delay-link{display:block;margin-top:5px;font-size:12px;line-height:1.5;color:#986226;white-space:normal;}
.bid-edit { max-width: 0; opacity: 0; overflow: hidden; padding: 0; transition: max-width .18s, opacity .18s; }
tr:hover .bid-edit, tr:focus-within .bid-edit { max-width: 120px; opacity: 1; }
@media (hover: none) { .bid-edit { max-width: 120px; opacity: 1; } }
.status-pill{max-width:100%;box-sizing:border-box;white-space:nowrap}.status-pill i{flex:none}.status-pill__label{min-width:0;overflow:hidden;text-overflow:ellipsis}.status-pill.audit,.status-pill.reaudit{color:#d08a1c;background:#fff8e7}.status-pill.completed,.status-pill.terminated,.status-pill.deleted{color:#89899b;background:#f4f4f8}
:global(.campaign-status-menu.el-cascader__dropdown .status-option-label){display:block;width:100%}:global(.campaign-status-menu.el-cascader__dropdown .el-cascader-menu){min-width:185px}:global(.campaign-status-menu.el-cascader__dropdown .el-cascader-menu__wrap){height:310px}:global(.campaign-status-menu.el-cascader__dropdown .el-cascader-node){font-size:13px;min-height:34px}:global(.campaign-status-menu.el-cascader__dropdown .el-cascader-node__label){padding-right:16px}
</style>
<style>
.optimization-drawer .el-drawer__body{padding:0;overflow:hidden}
.plan-insights-drawer .el-drawer__body{padding:0;overflow:auto}.plan-insights-drawer .insights-header{padding-right:65px}.plan-insights-drawer .insights-close{position:absolute;right:15px;top:16px;z-index:2;display:flex;align-items:center;justify-content:center;width:32px;height:32px;border:1px solid #e8e9f4;border-radius:7px;background:white;color:#737892;font-size:25px;cursor:pointer}.plan-insights-drawer .insights-close:hover{color:#5b57ff;background:#f6f6ff}@media(max-width:700px){.plan-insights-drawer{width:100%!important}}
</style>
