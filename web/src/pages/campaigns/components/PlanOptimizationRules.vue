<template>
  <div v-loading="loading" class="rules-editor">
    <header>
      <div class="heading"><h2>{{ reviewingConfig ? '核对盯盘规则' : configured ? '修改盯盘规则' : '设置盯盘优化规则' }}</h2><span v-if="view" class="tag" :class="{ 'paused-tag': paused || reviewingConfig }">{{ reviewingConfig ? '需核对配置' : paused ? '盯盘优化：已暂停' : view.policy.enabled ? '已开启' : '尚未开启' }}</span><button class="close" aria-label="关闭盯盘规则" :disabled="saving" @click="emit('close')">×</button></div>
      <div class="plan"><div><strong>{{ plan?.name || '当前投放计划' }}</strong><small>广告账户：{{ accountName || plan?.accountId || '—' }}</small></div><el-tag size="small">{{ planStatus }}</el-tag></div>
      <nav><button v-for="(title, i) in sections" :key="title" :class="{ active: active === i }" :aria-current="active === i ? 'location' : undefined" @click="jump(i)">{{ title }}</button></nav>
    </header>
    <main ref="scrollArea" @scroll="onScroll">
      <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
      <section v-if="conflict">
        <strong>规则已变化，您的输入已保留。请对照最新配置后重新确认。</strong>
        <p v-for="line in ruleDifferences(conflict.pendingRules || conflict.policy.rules, form)" :key="line">{{ line }}</p>
        <el-button @click="useLatest(false)">载入最新配置</el-button>
        <el-button @click="useLatest(true)">保留输入，重新核对</el-button>
      </section>
      <el-alert v-if="view && !view.available" :title="view.unavailableReason || '当前计划暂不可开启盯盘'" type="warning" :closable="false" />
      <template v-if="form">
        <el-alert v-if="transferReview" :title="paused ? '请按新投放方式核对规则。确认后仍保持盯盘暂停，不会恢复广告。' : '请按新投放方式核对规则。预检校验通过后恢复经营规则，不会恢复广告。'" type="warning" :closable="false" show-icon />
        <el-alert v-else-if="paused" title="保存规则后，盯盘优化仍为暂停状态" type="warning" :closable="false" show-icon />
        <div v-else class="base"><el-icon><CircleCheckFilled /></el-icon><div><strong>基础状态检查</strong><small>{{ view?.policy.enabled ? '随盯盘检查投放状态，数据异常时暂停受影响的判断。' : '保存并开启后，持续检查投放状态与可用数据。' }}</small></div></div>
        <section ref="roiSection">
          <h3><b>01</b>目标ROI保护</h3>
          <el-form-item label="期望净成交ROI不低于" required :error="errors.roiFloor" class="roi-input"><el-input v-model="form.roiFloor" inputmode="decimal" aria-label="期望净成交ROI不低于" /></el-form-item>
          <p>用于盯盘判断，不修改平台的出价或ROI目标。</p>
          <template v-if="!paused">
            <div class="panel"><h4>小灵会关注这些情况 <span class="tag">了解即可</span></h4><div class="concerns"><span>ROI低于要求，或持续走低</span><span>持续产生消耗，但成交没有跟上</span><span>点击、转化表现或流量成本异常</span><span>退款增加、素材衰减，或商品与素材的成交贡献变化</span></div></div>
            <div class="panel"><h4>效果变差后怎样处理？</h4><p>先核对数据更新、成交回传、商品与素材，再分析原因并给出建议。调整预算、更新素材或暂停计划，均需你确认。</p><small>数据不足时继续观察，避免因短时波动贸然调整。</small></div>
          </template>
        </section>
        <section ref="spendSection">
          <h3><b>02</b>消耗保护</h3>
          <div class="pair"><el-form-item label="当天消耗提醒金额" required :error="errors.spendReminder"><el-input v-model="form.spendReminder" inputmode="decimal" aria-label="当天消耗提醒金额"><template #append>元</template></el-input></el-form-item><el-form-item label="当天消耗保护金额" required :error="errors.spendProtection"><el-input v-model="form.spendProtection" inputmode="decimal" aria-label="当天消耗保护金额"><template #append>元</template></el-input></el-form-item></div>
          <p>达到提醒金额时通知你；达到保护金额时，按以下方式处理。</p>
          <el-form-item label="达到保护金额后的处理方式" required :error="errors.protectionAction" class="protection-action"><el-radio-group v-model="form.protectionAction"><el-radio value="CONFIRM">提醒我确认暂停</el-radio><el-radio value="AUTO_PAUSE">允许小灵自动暂停本计划</el-radio></el-radio-group></el-form-item>
          <p>选择自动暂停即授予本计划消耗保护权限；独立调控任务另行处理。恢复投放始终需你确认。</p>
          <div class="panel runaway">
            <h4>跑飞拦截 · <span class="tag">每分钟检查</span></h4>
            <div class="runaway-fields">
              <el-form-item label="最近" required :error="errors.runawayMinutes">
                <el-input v-model="form.runawayMinutes" inputmode="numeric" aria-label="跑飞观察时长"><template #append>分钟</template></el-input>
              </el-form-item>
              <el-form-item label="消耗达到" required :error="errors.runawaySpend">
                <el-input v-model="form.runawaySpend" inputmode="decimal" aria-label="跑飞拦截消耗"><template #append>元</template></el-input>
              </el-form-item>
            </div>
            <el-form-item label="达到跑飞标准后的处理方式" required :error="errors.runawayAction" class="protection-action">
              <el-radio-group v-model="form.runawayAction" aria-label="达到跑飞标准后的处理方式">
                <el-radio value="CONFIRM">提醒我确认暂停</el-radio>
                <el-radio value="AUTO_PAUSE">允许小灵自动暂停本计划</el-radio>
              </el-radio-group>
            </el-form-item>
            <small>时段内净成交 ROI 低于目标时，{{ form.runawayAction === 'AUTO_PAUSE' ? '核实后自动暂停本计划' : '提醒你确认是否暂停' }}。数据延迟时先核实。</small>
          </div>
          <p class="note">暂停生效和数据更新存在延迟，最终消耗可能超过设置金额。</p>
        </section>
        <section ref="growthSection">
          <h3><b>03</b>增长机会洞察</h3><p>表现稳健时，寻找合适的增长机会；没有合适机会时保持当前设置。</p>
          <div class="summary">沿用本计划要求：<strong>净成交ROI不低于 {{ format(form.roiFloor) }}</strong><strong>消耗保护金额 ¥{{ format(form.spendProtection) }}</strong></div>
          <div class="pair"><el-form-item label="每次最多追加预算" required :error="errors.maxAddition"><el-input v-model="form.maxAddition" inputmode="decimal" aria-label="每次最多追加预算"><template #append>元</template></el-input></el-form-item><el-form-item label="每天累计最多追加预算" required :error="errors.dailyAddition"><el-input v-model="form.dailyAddition" inputmode="decimal" aria-label="每天累计最多追加预算"><template #append>元</template></el-input></el-form-item></div>
          <p>预算增加、素材追投和一键起量的追加预算合并核对，避免连续多次超出设置。</p><p class="note">这些金额只约束建议范围，不代表授权自动花费。每次追加预算仍需你确认。</p>
        </section>
        <section class="capabilities"><button class="expand" :aria-expanded="expanded" @click="expanded = !expanded"><h3>能力与处理说明 <span class="tag">了解即可</span></h3><span>{{ expanded ? '收起' : '展开' }}⌄</span></button><template v-if="expanded"><h4>小灵会寻找哪些机会？</h4><table><thead><tr><th>发现的表现</th><th>对应处理建议</th></tr></thead><tbody><tr v-for="row in opportunities" :key="row[0]"><td>{{ row[0] }}</td><td>{{ row[1] }}</td></tr></tbody></table><h4>发现机会后怎样处理？</h4><p>先核对数据、投放资格、当前消耗和运行任务，再给出具体建议。每次说明原因、预算和观察安排，由你确认后执行，并继续跟踪结果。</p><p>有跑飞或其他消耗风险时，先处理风险，暂缓追加投入建议；不会自动提高消耗保护金额。</p></template></section>
      </template>
    </main>
    <footer><small>{{ dirty ? '修改尚未保存' : '' }}</small><div><el-button :disabled="saving" @click="emit('close')">取消</el-button><el-button v-if="view?.available" type="primary" :loading="saving" :disabled="!form || !!conflict" @click="save">{{ saveLabel }}</el-button></div></footer>
  </div>
</template>
<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleCheckFilled } from '@element-plus/icons-vue';
import { requestFailure } from '@/api/apiErrors';
import { getOptimizationRules, previewOptimizationRules, saveOptimizationRules, type OptimizationRules, type OptimizationView } from '@/features/delivery/optimizationApi';
import { activeOptimizationRuleSection, defaultOptimizationRules, isOptimizationConfigHold, numericOptimizationRules, optimizationRuleScrollTarget, validateOptimizationRules } from '@/features/delivery/optimizationRules';
import { planStatusDisplay } from '@/features/delivery/planStatus';
import { ruleDifferences } from '@/features/delivery/monitoringPresentation';
import type { PlanListVo } from '@/features/delivery/deliveryApi';
const props = defineProps<{ planId: string; plan?: PlanListVo; accountName?: string }>();
const emit = defineEmits<{ saved: []; close: [] }>();
const sections = ['目标ROI保护', '消耗保护', '增长机会洞察'];
const opportunities = [['ROI与成交持续稳健', '判断是否适合增长，也可保持现状'], ['某条素材持续带来较好成交', '建议素材追投，说明预算与时长'], ['效果较好，但素材数量或更新不足', '建议补充新素材或制作不同版本'], ['表现较好，但预算限制继续投放', '核对消耗后，建议是否增加预算'], ['起量或追投任务表现较好', '评估续投机会，重新请你确认'], ['商品或新素材值得进一步验证', '建议小范围试投，并安排后续观察']];
const view = ref<OptimizationView>(), form = ref<OptimizationRules>(), errors = ref<ReturnType<typeof validateOptimizationRules>>({});
const planStatus = computed(() => planStatusDisplay(view.value?.planStatus || props.plan?.status, view.value?.qcStatus ?? props.plan?.qcStatus).label);
const configured = computed(() => !!(view.value?.policy.rules || view.value?.policy.enabled));
const paused = computed(() => configured.value && !view.value?.policy.enabled);
const transferReview = computed(() => view.value?.holdReason === 'TRANSFER_REVIEW');
const reviewingConfig = computed(() => transferReview.value || !!view.value?.policy.rules && view.value.policy.enabled && isOptimizationConfigHold(view.value.holdReason));
const loading = ref(true), saving = ref(false), error = ref(''), expanded = ref(false), active = ref(0);
const scrollArea = ref<HTMLElement>(), roiSection = ref<HTMLElement>(), spendSection = ref<HTMLElement>(), growthSection = ref<HTMLElement>();
let disposed = false;
const saved = ref(''), conflict = ref<OptimizationView>();
async function canDiscard() {
  if (saving.value) return false;
  if (!dirty.value) return true;
  try {
    await ElMessageBox.confirm('修改尚未保存，确定放弃这些修改？', '放弃修改', { confirmButtonText: '放弃修改', cancelButtonText: '继续编辑' });
    return true;
  } catch { return false; }
}
defineExpose({ canDiscard });
function useLatest(keep: boolean) {
  const value = conflict.value;
  if (!value) return;
  view.value = value;
  const rules = value.pendingRules || value.policy.rules;
  if (!keep && rules) form.value = numericOptimizationRules(rules);
  saved.value = JSON.stringify(rules ? numericOptimizationRules(rules) : {});
  conflict.value = undefined;
  error.value = '';
}
const dirty = computed(() => !!form.value && JSON.stringify(form.value) !== saved.value);
const saveLabel = computed(() => transferReview.value ? (paused.value ? '确认并保存' : '确认盯盘规则') : paused.value ? '保存规则，不恢复' : reviewingConfig.value ? dirty.value ? '保存并核对' : '确认沿用' : configured.value ? '保存修改' : '保存并开启');
const format = (value: unknown) => value == null || value === '' || !Number.isFinite(Number(value)) ? '—' : Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 });
function jump(index: number, behavior: ScrollBehavior = 'instant') {
  const area=scrollArea.value, element=[roiSection.value,spendSection.value,growthSection.value][index];
  if(!area||!element)return;
  const top=optimizationRuleScrollTarget(element.getBoundingClientRect().top,area.getBoundingClientRect().top,area.scrollTop,area.scrollHeight,area.clientHeight);
  area.scrollTo({top,behavior});
  active.value=index;
}
function onScroll() {
  const area = scrollArea.value;
  if (!area) return;
  const viewportTop = area.getBoundingClientRect().top;
  const tops = [roiSection.value, spendSection.value, growthSection.value].map(section =>
    section ? section.getBoundingClientRect().top - viewportTop : undefined);
  active.value = activeOptimizationRuleSection(tops, area.scrollTop, area.scrollHeight, area.clientHeight);
}
async function save() {
  if (!form.value || !view.value?.available || conflict.value || saving.value) return;
  errors.value = validateOptimizationRules(form.value);
  if (Object.keys(errors.value).length) {
    const key=Object.keys(errors.value)[0];
    const section=key==='roiFloor'?0:['maxAddition','dailyAddition'].includes(key!)?2:1;
    await nextTick();
    const field=[roiSection.value,spendSection.value,growthSection.value][section]?.querySelector<HTMLElement>('.el-form-item.is-error input');
    if(field){field.focus({preventScroll:true});field.closest('.el-form-item')?.scrollIntoView({block:'nearest'});onScroll();}
    else jump(section);
    return;
  }
  saving.value = true; error.value = '';
  const rules = numericOptimizationRules(form.value);
  const expectedVersion = view.value.version;
  const wasReviewing = reviewingConfig.value;
  const confirmingTransfer = transferReview.value;
  try {
    const triggers = [];
    if (rules.protectionAction === 'AUTO_PAUSE') triggers.push(`当天消耗达到 ¥${format(rules.spendProtection)}`);
    if (rules.runawayAction === 'AUTO_PAUSE') triggers.push(`最近 ${rules.runawayMinutes} 分钟消耗达到 ¥${format(rules.runawaySpend)} 且时段净成交 ROI 低于 ${rules.roiFloor}`);
    if (triggers.length) {
      try {
        await ElMessageBox.confirm(
          `盯盘开启后，${triggers.join('；或')}，允许小灵核实后自动暂停本计划。独立调控任务不在此次授权内，恢复投放需再次确认。`,
          '确认消耗保护授权', { confirmButtonText: '确认并保存', cancelButtonText: '取消' },
        );
      } catch { return; }
    }
    if (disposed) return;
    let value: OptimizationView;
    try {
      value = await saveOptimizationRules(props.planId, rules, !paused.value, expectedVersion, undefined, confirmingTransfer);
    } catch (cause) {
      if (requestFailure(cause).code !== 1815) throw cause;
      const { version, day, planStatus, outcome, ticket, spend } = await previewOptimizationRules(props.planId, rules, expectedVersion, confirmingTransfer);
      if (disposed) return;
      if (outcome === 'LIMIT_PAUSE') {
        try {
          await ElMessageBox.confirm(
            `当天已消耗 ¥${format(spend)}，达到保护金额 ¥${format(rules.spendProtection)}。${confirmingTransfer ? '确认后，系统将在下一次可靠检查时按已确认规则处理本计划。' : '确认后将提交暂停本广告计划的请求。'}`,
            '确认暂停广告计划', { confirmButtonText: confirmingTransfer ? '恢复盯盘并授权暂停本计划' : '保存并暂停广告计划', cancelButtonText: '取消' },
          );
        } catch { return; }
      }
      if (disposed) return;
      value = await saveOptimizationRules(props.planId, rules, !paused.value, expectedVersion, { version, day, planStatus, outcome, ticket }, confirmingTransfer);
    }
    if (disposed) return;
    view.value = value;
    saved.value = JSON.stringify(form.value);
    ElMessage.success({ message: value.pendingRules ? '规则已保存，待核对生效' : !value.policy.enabled ? '规则已保存，盯盘仍为暂停' : value.holdReason ? '已保存，解除限制后需再次核对' : wasReviewing ? '盯盘规则已核对' : '已保存并启用规则', duration: 3000 });
    emit('saved');
  } catch (cause) {
    if (disposed) return;
    const problem = requestFailure(cause, { method: 'PUT' });
    error.value = problem.message;
    if (problem.code === 1804) {
      try { conflict.value = await getOptimizationRules(props.planId); }
      catch { error.value = '最新规则加载失败，已保留输入，请稍后重试'; }
    }
    scrollArea.value?.scrollTo({ top: 0 });
  }
  finally { saving.value = false; }
}
onMounted(async () => { try { const value = await getOptimizationRules(props.planId); if (!disposed) { view.value = value; form.value = numericOptimizationRules(value.pendingRules || value.policy.rules || defaultOptimizationRules(props.plan?.roi2Goal, props.plan?.budget)); saved.value = JSON.stringify(form.value); } } catch (err: any) { if (!disposed) error.value = err?.response?.data?.message || err?.message || '暂时无法加载规则，请重试'; } finally { if (!disposed) loading.value = false; } });
watch(form, () => { if (form.value && Object.keys(errors.value).length) errors.value = validateOptimizationRules(form.value); }, { deep: true });
onBeforeUnmount(() => { disposed = true; });
</script>
<style scoped>
.rules-editor {
  --rules-gutter: 20px;
  --section-gap: 10px;
  --field-gap: 8px;
  --copy-gap: 4px;
  height: 100%; display: flex; flex-direction: column; background: #fff; color: #202444;
}
header { flex: none; padding: 14px var(--rules-gutter) 0; }
.heading { display: flex; align-items: center; gap: var(--section-gap); }
h2 { font-size: 18px; margin: 0; }
.tag { font-size: 11px; padding: 3px 10px; border-radius: 16px; background: #efefff; color: #6f7399; }
.tag.paused-tag { background: #fff0db; color: #a45c10; }
.close { margin-left: auto; border: 0; background: none; font-size: 27px; color: #72779a; cursor: pointer; }
.plan { display: flex; align-items: center; justify-content: space-between; gap: var(--section-gap); padding: 10px 12px; margin: 12px 0 var(--copy-gap); background: linear-gradient(100deg,#f6f5ff,#f2f6ff); border: 1px solid #e3e5f7; border-radius: 7px; }
.plan strong { font-size: 14px; overflow-wrap: anywhere; }
small { display: block; font-size: 12px; color: #7d83a6; line-height: 1.5; }
.plan small, .base small { margin-top: 2px; }
nav { display: flex; border-bottom: 1px solid #dedff1; }
nav button { width: 33.333%; min-height: 40px; padding: 8px 3px; border: 0; border-bottom: 2px solid transparent; background: white; color: #666d90; cursor: pointer; font-size: 14px; font-weight: 600; }
nav button.active { color: #5546ff; border-bottom-color: #5546ff; }
main { flex: 1; min-height: 0; overflow: auto; position: relative; padding: 12px var(--rules-gutter) 16px; }
main > .el-alert { margin-bottom: var(--section-gap); }
section { padding: 12px 14px; border: 1px solid #e1e5f4; border-radius: 8px; margin-bottom: var(--section-gap); }
section:last-child { margin-bottom: 0; }
h3 { display: flex; align-items: center; gap: var(--field-gap); font-size: 16px; line-height: 1.4; margin: 0 0 var(--section-gap); }
h3 > b { padding: 5px; background: #eeecff; color: #5849ff; border-radius: 50%; font-size: 14px; }
.base { display: flex; gap: var(--section-gap); align-items: center; background: #efedff; border-radius: 7px; padding: 10px 12px; margin-bottom: var(--section-gap); color: #5947fb; }
.base > .el-icon { font-size: 25px; }
.base strong { font-size: 14px; }
p { font-size: 12px; color: #7d83a6; line-height: 1.55; margin: var(--copy-gap) 0 var(--field-gap); }
p:last-child { margin-bottom: 0; }
:deep(.el-form-item) { min-width: 0; margin: 0 0 var(--field-gap); }
:deep(.el-form-item__label) { font-size: 13px; font-weight: 600; height: auto; line-height: 1.5; }
:deep(.el-form-item__error) { position: static; flex-basis: 100%; padding-top: var(--copy-gap); line-height: 1.45; white-space: normal; overflow-wrap: anywhere; }
:deep(.el-input__wrapper) { box-shadow: 0 0 0 1px #d7dcef inset; background: #fff; }
:deep(.el-input__inner) { font-weight: 600; color: #23264d; }
:deep(.el-form-item.is-error .el-input__wrapper) { box-shadow: 0 0 0 1px var(--el-color-danger) inset; }
.roi-input, .protection-action { align-items: center; gap: var(--copy-gap) var(--field-gap); flex-wrap: wrap; }
.roi-input :deep(.el-form-item__content) { max-width: 190px; }
.protection-action :deep(.el-radio-group) { gap: 0 14px; }
.protection-action :deep(.el-radio) { margin-right: 0; }
.pair, .concerns, .runaway-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--field-gap); }
.pair, .runaway-fields { column-gap: 12px; margin-bottom: var(--field-gap); }
.pair :deep(.el-form-item), .runaway-fields :deep(.el-form-item) { display: block; margin: 0; }
.pair :deep(.el-form-item__label), .runaway-fields :deep(.el-form-item__label) { display: flex; margin: 0 0 var(--copy-gap); }
.panel { padding: 10px 12px; margin-top: var(--field-gap); background: #f5f4ff; border-radius: 7px; }
h4 { font-size: 13px; line-height: 1.5; margin: 0 0 var(--copy-gap); }
.concerns span { background: #fff; padding: 6px 8px; font-size: 11px; line-height: 1.5; color: #7d83a6; border-radius: 5px; }
.runaway { border: 1px solid #dad5ff; background: #f4f1ff; }
.runaway h4 { color: #5947fb; }
.runaway-fields { grid-template-columns: minmax(0, 185px) minmax(0, 235px); align-items: start; }
.runaway-fields :deep(.el-form-item) { display: flex; flex-direction: row; align-items: flex-start; }
.runaway-fields :deep(.el-form-item__label) { white-space: nowrap; margin: 0 8px 0 0; line-height: 32px; }
.runaway-fields :deep(.el-input-group__append) { padding-inline: 10px; }
.note { background: #f1efff; color: #737aa0; border-radius: 6px; padding: 8px 10px; }
.summary { background: #f2f3ff; border-radius: 6px; padding: 8px 10px; margin-bottom: var(--section-gap); display: flex; flex-wrap: wrap; gap: var(--copy-gap) var(--section-gap); font-size: 12px; line-height: 1.5; }
.expand { display: flex; justify-content: space-between; align-items: center; gap: var(--section-gap); width: 100%; padding: 0; border: 0; background: none; cursor: pointer; color: inherit; }
.expand h3 { margin: 0; font-size: 14px; flex-wrap: wrap; }
.expand > span { font-size: 12px; color: #5947fb; white-space: nowrap; }
.capabilities h4 { margin-top: var(--section-gap); }
table { border-collapse: collapse; width: 100%; font-size: 12px; color: #737aa0; margin: var(--field-gap) 0 var(--section-gap); }
th, td { border: 1px solid #e1e4f7; padding: 5px 7px; text-align: left; }
th { background: #efefff; color: #31365d; }
footer { flex: none; display: flex; justify-content: space-between; align-items: center; gap: var(--field-gap); border-top: 1px solid #e6e7f4; padding: 10px var(--rules-gutter); }
footer > div { display: flex; gap: var(--field-gap); }
footer :deep(.el-button + .el-button) { margin-left: 0; }
@media (max-width: 600px) {
  .rules-editor { --rules-gutter: 14px; }
  .pair, .concerns { grid-template-columns: minmax(0, 1fr); }
  .roi-input, .protection-action { display: block; }
  .roi-input :deep(.el-form-item__label), .protection-action :deep(.el-form-item__label) { display: flex; margin-bottom: var(--copy-gap); }
  .roi-input :deep(.el-form-item__content) { max-width: none; }
  nav button, .plan strong { font-size: 12px; }
  section { padding-inline: 12px; }
}
@media (max-width: 500px) {
  .runaway-fields { grid-template-columns: minmax(0, 1fr); }
}
</style>
