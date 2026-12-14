<template>
  <div v-if="loading" class="acct-card nodata" role="status">正在加载订阅信息…</div>
  <div v-else-if="loadError" class="acct-card nodata"><p class="account-error">{{ loadError }}</p><button class="obtn mt-[18px]" @click="reload">重新加载</button></div>
  <div v-else class="subscription-page">
    <section class="acct-card subscription-overview" aria-labelledby="subscription-current-heading">
      <div class="subscription-overview__strip">
        <div class="subscription-overview__identity">
          <span class="subscription-mark"><AccountIcon name="sparkle" /></span>
          <div>
            <div class="subscription-overview__eyebrow">
              <h2 id="subscription-current-heading">当前套餐</h2>
              <span v-if="currentStatus" class="subscription-status" :class="{ 'subscription-status--active': currentStatus === '使用中' }">{{ currentStatus }}</span>
            </div>
            <p class="subscription-overview__name">{{ currentPlanName }} <small>{{ seriesLabel(workspaceSeries) }}</small></p>
            <p v-if="currentEndsAt" class="subscription-muted">当前服务期至 {{ date(currentEndsAt) }} · {{ termLabel(currentTerm) }}</p>
          </div>
        </div>
        <div v-if="canSeeBalance" class="subscription-overview__metric">
          <p>{{ (workspace?.wallet?.available ?? 0) < 0 ? '积分余额（欠分）' : '可用积分' }}</p>
          <strong>{{ formatCount(workspace?.wallet?.available) }}</strong><small v-if="workspace?.wallet"> 积分</small>
          <p class="subscription-muted"><span v-if="agreement.current?.nextGrantAt">下次发放 {{ date(agreement.current.nextGrantAt) }} · </span><button type="button" class="link-act" @click="pointsOpen=true">查看积分明细</button></p>
        </div>
        <div class="subscription-overview__metric">
          <p>可接入广告账户</p>
          <strong>{{ formatCount(workspace?.accountsUsed) }}</strong><small> / {{ formatCount(workspace?.accountLimit) }} 个</small>
          <p v-if="canManage" class="subscription-muted"><router-link class="link-act" to="/accounts?tab=oauth">已接入 / 套餐总容量 · 管理</router-link></p>
        </div>
        <div v-if="canManage || hasCurrentSubscription" class="subscription-overview__actions">
          <template v-if="canManage">
            <a class="obtn" href="#subscription-recharge" @click="rechargeOpen=true">增购积分</a>
            <a href="#subscription-plans" class="subscription-button subscription-button--primary">{{ hasCurrentSubscription ? '升级套餐' : '查看套餐' }} <span aria-hidden="true">↗</span></a>
          </template>
          <button v-if="hasCurrentSubscription" class="link-act subscription-overview__manage" type="button"
            :aria-expanded="showCurrentDetails" aria-controls="subscription-current-details" @click="showCurrentDetails=!showCurrentDetails">
            {{ canManage ? '管理订阅' : '查看订阅详情' }}
          </button>
        </div>
      </div>
      <div v-if="hasCurrentSubscription" v-show="showCurrentDetails" id="subscription-current-details" class="subscription-current-details">
        <dl>
          <div><dt>订阅周期</dt><dd>{{ date(agreement.current?.startsAt || sub?.periodStart) }} 至 {{ date(currentEndsAt) }}</dd></div>
          <div><dt>套餐价格</dt><dd>{{ money(currentDisplayPrice) }} / {{ currentTerm === 'YEAR' ? '年' : '月' }}</dd></div>
          <div v-if="sub?.hasPaidSubscription"><dt>剩余天数</dt><dd>{{ sub.remainingDays }} 天</dd></div>
          <div><dt>续订方式</dt><dd>
            <span v-if="agreement.current || sub?.payMethod==='ALIPAY'">手动续订</span>
            <button v-else-if="canManage" type="button" class="link-act" :disabled="renewing" @click="toggleRenew">{{ renewing ? '更新中…' : sub?.autoRenew ? '自动续费已开启' : '自动续费已关闭' }}</button>
            <span v-else>{{ sub?.autoRenew ? '自动续费已开启' : '自动续费已关闭' }}</span>
          </dd></div>
          <div><dt>支付方式</dt><dd>{{ payMethod(sub?.payMethod) }}</dd></div>
        </dl>
        <button v-if="canManage && agreement.current" class="subscription-button" type="button"
          :disabled="busy || !!agreement.next || !!agreement.outstanding" @click="onPlan(agreement.current.sku,currentTerm)">预约续订</button>
      </div>
      <div v-if="pendingOrder" class="account-pending-order">
        <p>有一笔待支付订单，应付 {{ money(pendingOrder.payableYuan) }}</p>
        <div v-if="canManage">
          <el-button type="primary" :disabled="busy" @click="openPending(false)">继续支付</el-button>
          <el-button type="primary" :disabled="busy" @click="viewPaymentResult(pendingOrder.orderId)">查询支付结果</el-button>
          <el-button type="primary" :disabled="busy" @click="openPending(true)">取消订单</el-button>
        </div>
      </div>
    </section>
    <section id="subscription-plans" class="acct-card subscription-section" aria-labelledby="subscription-plans-heading" tabindex="-1">
      <header class="subscription-section__head">
        <div><h2 id="subscription-plans-heading" class="acct-card__t">给现在的生意，选合适的方案</h2>
          <p class="subscription-muted">{{ series === 'TEAM' ? '先看协作人数与账户规模，再选共享积分用量。' : '先看素材用量，再看需要接入几个广告账户。' }}</p></div>
        <span class="subscription-shared"><AccountIcon name="sparkle" />积分与账户容量，整个订阅共享</span>
      </header>
      <div v-if="agreement.next || agreement.outstanding" class="subscription-notice" role="status">
        <p v-if="agreement.next">已支付下期方案：{{ agreement.next.sku.name }} · {{ termLabel(agreement.next.term) }} · {{ agreement.next.status === 'BLOCKED_CAPACITY' ? '容量待调整，尚未开通' : date(agreement.next.startsAt) + ' 生效' }}</p>
        <div v-if="canManage && agreement.next?.scheduledChange" class="subscription-links">
          <button class="link-act" :disabled="!!manageBusy" @click="editScheduledRetention">调整保留名单</button>
          <button v-if="agreement.next.status === 'BLOCKED_CAPACITY' || Date.parse(agreement.next.startsAt) > Date.now()"
            class="link-act" :disabled="!!manageBusy" @click="requestCancellation">申请撤销下期方案</button>
        </div>
        <p v-if="agreement.outstanding?.status === 'CANCEL_REQUESTED'">下期方案已停止开通，退款按原订单审核。
          <button v-if="canManage" class="link-act" @click="viewPaymentResult(agreement.outstanding.id)">查看撤销进度</button>
        </p>
        <p v-else-if="agreement.outstanding && !agreement.next">{{ agreement.outstanding.status === 'PAYMENT_RECORDED' ? '已付款，正在开通' : '已付款，权益待核对' }} · 不要重复支付。
          <button v-if="canManage" class="link-act" :disabled="busy" @click="reconcile">刷新开通状态</button>
        </p>
      </div>
      <div class="subscription-selectors">
        <el-radio-group v-model="series" class="subscription-switch subscription-switch--series" aria-label="套餐系列">
          <el-radio-button value="PERSONAL">个人工作</el-radio-button>
          <el-radio-button value="TEAM">团队协作</el-radio-button>
        </el-radio-group>
        <div class="subscription-cycle">
          <el-radio-group v-model="term" class="subscription-switch" aria-label="订阅周期">
            <el-radio-button value="MONTH">包月</el-radio-button>
            <el-radio-button value="YEAR">包年</el-radio-button>
          </el-radio-group>
          <span v-if="term==='YEAR' && savings" class="subscription-pill subscription-pill--savings">省{{ savings }}%</span>
        </div>
      </div>
      <div class="subscription-catalog-hint subscription-muted">
        <span>{{ series === 'TEAM' ? '适合直营企业、代运营及多人投放团队，一套订阅共享积分与容量。' : '适合商家老板、独立投手。企业开票不要求升级团队套餐。' }}</span>
        <span v-if="recommended" class="subscription-catalog-hint__recommend">{{ shortPlanName(recommended) }}：{{ series==='TEAM'
          ? `${formatCount(recommended.members)} 人协作 + ${formatCount(recommended.accounts)} 个广告账户`
          : `${formatCount(recommended.accounts)} 个广告账户 + ${formatCount(recommended.monthlyPoints)} 积分 / 月` }}</span>
      </div>
      <div v-if="cards.length" class="subscription-catalog" :class="{ 'subscription-catalog--team': series === 'TEAM' }">
        <article v-for="{ sku, price, isCurrentTier, isCurrent, copy, highlight } in cards" :key="sku.code" :data-plan="sku.code"
          class="subscription-plan" :class="{ 'subscription-plan--highlight': highlight }">
          <span v-if="highlight" class="subscription-plan__ribbon">{{ sku.code==='P2'?'主推 · 双账户持续投放':sku.code==='E2'?'推荐 · 多人多账户协作':'当前档位' }}</span>
          <header>
            <div class="subscription-plan__head">
              <h3>{{ shortPlanName(sku) }}</h3>
              <span class="subscription-plan__series">{{ isCurrent ? '当前使用' : seriesLabel(sku.series) }}</span>
            </div>
            <p class="subscription-muted subscription-plan__note">{{ copy?.intro || `${formatCount(sku.accounts)} 个广告账户 · ${formatCount(sku.members)} 人使用` }}</p>
          </header>
          <div class="subscription-plan__price">
            <p class="subscription-plan__price-line"><strong>{{ price.headline }}</strong><small>/月</small><del v-if="price.comparison">原价{{ price.comparison }}/月</del></p>
            <p class="subscription-muted subscription-plan__renewal">{{ price.contract }}　{{ price.renewal }}</p>
            <p class="subscription-muted subscription-plan__payment">{{ price.payment }}</p>
          </div>
          <button v-if="canManage" type="button" class="subscription-button subscription-plan__action"
            :class="{ 'subscription-button--primary': isCurrentTier }"
            :disabled="isCurrent || busy || (redirectTeam(sku) ? switchingTeam : !!agreement.next || !!agreement.outstanding)"
            @click="onPlan(sku)">{{ isCurrent ? '当前套餐' : actionLabel(sku) }}</button>
          <div class="subscription-plan__benefits">
            <div class="subscription-plan__points">
              <div><strong>{{ formatCount(sku.monthlyPoints) }}</strong> <small>积分/月</small></div>
              <span v-if="pointRatio(sku)" class="subscription-pill subscription-pill--ratio">↗ {{ series==='TEAM'?'标准版':'入门版' }} <b>约{{ pointRatio(sku) }}倍</b></span>
              <span v-else-if="copy?.points" class="subscription-plan__points-tag">{{ copy.points }}</span>
            </div>
            <p class="subscription-muted subscription-plan__points-note">逐服务月发放，整个订阅共享，不按账户或成员叠加</p>
            <dl class="subscription-plan__limits">
              <div><dt>可接入广告账户</dt><dd>{{ formatCount(sku.accounts) }}<small> 个</small></dd></div>
              <div><dt>使用成员</dt><dd>{{ formatCount(sku.members) }}<small> 人</small></dd></div>
            </dl>
          </div>
          <ul class="subscription-plan__features">
            <li><AccountIcon name="check" />智能素材生成、爆款复刻</li>
            <li><AccountIcon name="check" />创建并发布广告计划</li>
            <li :class="{ 'subscription-plan__feature--muted': !sku.monitoring }"><AccountIcon v-if="sku.monitoring" name="check" /><span v-else aria-hidden="true">—</span>{{ sku.monitoring ? '持续盯盘与投放优化' : '不含持续盯盘与自动优化' }}</li>
            <li v-if="sku.series === 'TEAM'"><AccountIcon name="check" />{{ formatCount(sku.spaces) }} 个客户空间 · 权限与审计</li>
          </ul>
          <div v-if="copy" class="subscription-plan__scenario"><strong>{{ copy.title }}</strong><p>{{ copy.description }}</p></div>
          <p class="subscription-plan__fineprint">{{ sku.series==='TEAM' ? '共享积分，成员总额包含所有者' : '个人独立使用，多账户共用套餐积分' }}</p>
        </article>
      </div>
      <p v-else class="nodata">当前暂无可展示的套餐。</p>
      <div v-if="cards.length" class="subscription-rules subscription-muted">
        <div class="subscription-rules__checks"><strong>付费后可使用</strong><span v-for="label in includedFeatures" :key="label"><AccountIcon name="check" />{{ label }}</span></div>
        <p v-if="term === 'YEAR'">包年一次支付，积分逐月发放、当月有效；套餐与广告费用分别计量，实付及续订金额以报价为准。</p>
        <p v-else>套餐按服务月计费，订阅积分当月有效。增购积分单独记录，广告费用另计。</p>
      </div>
      <div v-if="canManage" id="subscription-recharge" class="subscription-recharge">
        <span class="subscription-mark subscription-mark--small"><AccountIcon name="sparkle" /></span>
        <div><strong>账户够用，只想增加素材额度？</strong><p class="subscription-muted">可单独增购积分，不增加账户或成员名额。</p></div>
        <a href="#subscription-benefits" class="link-act">比较增购与升级 →</a>
        <button class="obtn" type="button" :aria-expanded="rechargeOpen" aria-controls="subscription-recharge-panel" @click="rechargeOpen=!rechargeOpen">{{ rechargeOpen?'收起':'增购积分' }}</button>
      </div>
      <WorkspaceRecharge v-if="canManage && rechargeOpen" id="subscription-recharge-panel" :key="user.me?.tenantId" @terminal="orderTerminal" />
    </section>
    <section v-if="visiblePlans.length" id="subscription-benefits" class="acct-card subscription-section" aria-labelledby="subscription-benefits-heading" tabindex="-1">
      <header class="subscription-section__head">
        <div><h2 id="subscription-benefits-heading" class="acct-card__t">权益对比</h2><p class="subscription-muted">套餐包含什么，积分用在哪里，一次看清。</p></div>
        <a class="link-act" href="#subscription-plans">返回选购 ↑</a>
      </header>
      <div class="subscription-table-wrap" tabindex="0" role="region" aria-label="套餐权益对比表">
        <table class="subscription-table">
          <thead><tr><th scope="col">套餐权益</th><th v-for="plan in cards" :key="plan.sku.code" scope="col" :class="{ 'subscription-table__current': plan.highlight }">{{ shortPlanName(plan.sku) }}</th></tr></thead>
          <tbody><tr v-for="row in comparison" :key="row.label">
            <th scope="row">{{ row.label }}</th>
            <td v-for="(value, index) in row.values" :key="index" :class="{ 'subscription-table__current': cards[index]?.highlight }"><span v-if="value==='包含'" aria-hidden="true">✓ </span>{{ value }}</td>
          </tr></tbody>
        </table>
      </div>
      <p class="subscription-footnote subscription-muted">账户容量与持续盯盘能力分别列示。增购积分不增加广告账户、成员或客户空间名额；已购权益按原合同执行。</p>
    </section>
    <section id="subscription-billing-rules" class="acct-card subscription-section" aria-labelledby="subscription-faq-heading" tabindex="-1">
      <header class="subscription-section__head"><h2 id="subscription-faq-heading" class="acct-card__t">常见问题</h2><button class="link-act" type="button" @click="billingRulesOpen=true">查看完整计费规则 ↗</button></header>
      <div class="subscription-faq">
        <details v-for="item in billingQuestions" :key="item.title">
          <summary>{{ item.title }} <AccountIcon name="plus" /></summary>
          <p>{{ item.answer }}</p>
        </details>
      </div>
    </section>
    <PaymentBills v-if="canManage" id="subscription-bills" tabindex="-1" :key="user.me?.tenantId || ''" :refresh-key="billRefresh" @detail="viewPaymentResult" @terminal="orderTerminal" />
  </div>
  <AccountModal v-if="pointsOpen && canSeeBalance" title="积分明细" expanded @close="pointsOpen=false">
    <PointLedgerTable :fetch-page="workspacePointHistory" show-date-filter />
    <template #footer><button class="av4-button" type="button" @click="pointsOpen=false">关闭</button></template>
  </AccountModal>
  <AccountModal v-if="billingRulesOpen && !loading && !loadError" title="计费规则" expanded @close="billingRulesOpen=false">
    <dl class="billing-rules"><div v-for="item in billingQuestions" :key="item.title"><dt>{{ item.title }}</dt><dd>{{ item.answer }}</dd></div></dl>
    <template #footer><button class="av4-button" type="button" @click="billingRulesOpen=false">关闭</button></template>
  </AccountModal>
  <AccountModal v-if="detailOrder && canManage" title="订单详情" expanded @close="detailOrder=undefined">
    <PaymentResult :embedded-order-id="detailOrder" />
    <template #footer><button class="av4-button" type="button" @click="detailOrder=undefined">关闭</button></template>
  </AccountModal>
  <UnifiedCheckout v-if="checkoutOrder || selectedPlan" :key="checkoutOrder || selectedPlan?.code"
    :existing-id="checkoutOrder" :cancel-only="checkoutCancel" :purchase="checkoutOrder ? undefined : purchase"
    @close="closeCheckout" @ordered="rememberOrder" @terminal="orderTerminal">
    <template v-if="!checkoutOrder">
      <label v-if="newTeamCheckout" class="flex items-center gap-2">团队名称
        <el-input v-model="teamName" maxlength="128" placeholder="输入新团队名称" :disabled="!!pendingOrder || quoting" />
      </label>
      <button v-if="newTeamCheckout && !offer" type="button" class="obtn"
        :disabled="quoting || !teamName.trim() || !!pendingOrder" @click="requestTeamQuote">查看报价</button>
      <template v-if="downgrade && draftOptions && !offer">
        <RetentionPicker v-model="draftRetention" :options="draftOptions" :disabled="quoting" />
        <button type="button" class="obtn" :disabled="quoting" @click="requestDowngradeQuote">核对保留名单并报价</button>
      </template>
      <p v-if="quoting" role="status">正在核对报价…</p>
      <p v-if="error" class="account-error" role="alert">{{ error }}</p>
      <p v-if="pendingOrder && !offer">请先处理已有的待支付订单。</p>
    </template>
  </UnifiedCheckout>
  <el-dialog v-model="manageOpen" title="下期保留名单" width="min(620px, 94vw)" :close-on-click-modal="false">
    <RetentionPicker v-if="manageOptions" v-model="scheduledRetention" :options="manageOptions" :disabled="!!manageBusy" />
    <p v-if="manageBusy === 'load'" role="status">正在读取当前资源…</p>
    <p v-if="manageError" class="account-error" role="alert">{{ manageError }}</p>
    <template #footer>
      <el-button :disabled="!!manageBusy" @click="manageOpen = false">关闭</el-button>
      <el-button v-if="manageOptions" type="primary" :loading="manageBusy === 'save'" :disabled="!!manageBusy"
        @click="saveRetention">保存保留名单</el-button>
    </template>
  </el-dialog>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { switchWorkspace, workspaceOverview, workspacePointHistory, type WorkspaceOverview } from '@/features/tenant/workspaceApi';
import { getSubscription, patchAutoRenew, getPendingOrder, type OrderView, type SubscriptionView } from '@/features/billing/billingApi';
import { listContractSkus,getContracts,quoteContract,checkoutContract,refreshContracts,
  getRetentionOptions,getScheduledRetention,saveScheduledRetention,cancelScheduledContract,
  type ContractSku,type ContractSeries,type ContractTerm,type ContractQuote,type ContractState,
  type RetentionChoice,type RetentionOptions } from '@/features/billing/contractApi';
import type { CheckoutPurchase } from '@/features/billing/checkoutApi';
import { annualSavings, benefitRows, catalogCardPrice, currentTier, formatCount, parseTerm, planAction, seriesLabel,
  seriesPlans, shortPlanName, termLabel } from '@/features/billing/subscriptionPresentation';
import AccountIcon from '@/pages/accounts/AccountIcon.vue';
import AccountModal from '@/pages/accounts/AccountModal.vue';
import PointLedgerTable from '@/components/PointLedgerTable.vue';
import WorkspaceRecharge from '@/pages/accounts/WorkspaceRecharge.vue';
import { date } from '@/pages/accounts/accountFormat';
import PaymentBills from './PaymentBills.vue';
import PaymentResult from './PaymentResult.vue';
import UnifiedCheckout from './UnifiedCheckout.vue';
import RetentionPicker from './RetentionPicker.vue';

const user=useUserStore(),route=useRoute(),router=useRouter();
const pointsOpen=ref(false),rechargeOpen=ref(false),detailOrder=ref<string>();
const billingRulesOpen=defineModel<boolean>('billingRules',{default:false});
const sub=ref<SubscriptionView|null>(null), plans=ref<ContractSku[]>([]), workspace=ref<WorkspaceOverview>();
const series=ref<ContractSeries>('PERSONAL'),term=ref<ContractTerm>('MONTH'),agreement=ref<ContractState>({});
const workspaceSeries=computed(() => agreement.value.workspaceSeries ?? agreement.value.current?.sku.series
  ?? (workspace.value?.isTeam ? 'TEAM' : 'PERSONAL'));
const currentTerm=computed(() => agreement.value.current?.term ?? 'MONTH');
const currentEndsAt=computed(() => agreement.value.current?.endsAt ?? sub.value?.periodEnd);
const currentPlanName=computed(() => agreement.value.current ? shortPlanName(agreement.value.current.sku) : sub.value?.planName || '未开通套餐');
const hasCurrentSubscription=computed(() => !!agreement.value.current || !!sub.value?.hasPaidSubscription);
const currentStatus=computed(() => hasCurrentSubscription.value ? '使用中' : undefined);
const showCurrentDetails=ref(false);
const currentDisplayPrice=computed(()=>agreement.value.current
  ? (agreement.value.current.term==='YEAR'?agreement.value.current.sku.yearFen:agreement.value.current.sku.monthFen)/100
  : sub.value?.listPriceYuan);
const offer=ref<ContractQuote>(),quoting=ref(false),teamName=ref(''),switchingTeam=ref(false);
const busy=ref(false),renewing=ref(false),loading=ref(true),loadError=ref(''),error=ref('');
const canManage=computed(()=>user.me?.memberRole==='OWNER');
const canSeeBalance=computed(() => canManage.value || user.me?.memberRole === 'FINANCE' || user.me?.memberRoles?.includes('FINANCE'));
const pendingOrder=ref<OrderView|null>(null),checkoutOrder=ref<string>(),checkoutCancel=ref(false),billRefresh=ref(0);
const aliases:Record<string,string>={basic:'P1',pro:'P2',flagship:'P3'};
const visiblePlans=computed(() => seriesPlans(plans.value, series.value));
const recommended=computed(() => visiblePlans.value.find(sku => sku.code===(series.value==='TEAM'?'E2':'P2')));
const featuredCode=computed(() => visiblePlans.value.find(sku=>currentTier(agreement.value,sku))?.code ?? recommended.value?.code);
const savings=computed(() => annualSavings(visiblePlans.value));
const comparison=computed(() => benefitRows(series.value, visiblePlans.value));
const cards=computed(() => visiblePlans.value.map(sku => {
  const isCurrentTier=currentTier(agreement.value, sku);
  return {sku, price:catalogCardPrice(sku,term.value), isCurrentTier, isCurrent:isCurrentTier && currentTerm.value===term.value,
    copy:planNotes[sku.code],highlight:sku.code===featuredCode.value};
}));
const routePlanCode=computed(() => typeof route.query.plan === 'string' ? aliases[route.query.plan] || route.query.plan : undefined);
const selectedPlan=computed(()=>canManage.value?plans.value.find(p=>p.code===routePlanCode.value):undefined);
const checkoutTerm=computed(() => parseTerm(route.query.term) ?? term.value);
const newTeamCheckout=computed(()=>selectedPlan.value?.series==='TEAM'&&agreement.value.workspaceSeries==='PERSONAL');
const downgrade=computed(()=>{
  const target=selectedPlan.value, current=agreement.value.current;
  return !!target&&!!current&&target.series===current.sku.series&&target.rank<current.sku.rank;
});
const emptyRetention=():RetentionChoice=>({ accounts:[],members:[],spaces:[] });
const draftOptions=ref<RetentionOptions>(), draftRetention=ref<RetentionChoice>(emptyRetention());
const manageOpen=ref(false), manageOptions=ref<RetentionOptions>(), scheduledRetention=ref<RetentionChoice>(emptyRetention());
const manageOrder=ref<string>(), manageError=ref(''),manageBusy=ref<'load'|'save'|'cancel'>();
const planNotes: Record<string, {intro:string;title:string;description:string;points?:string}> = {
  P0:{intro:'先验证素材与投放流程',title:'小成本，先跑通首投',description:'用少量素材测试商品，从准备素材、创建计划到发布，熟悉完整流程。',points:'小成本验证'},
  P1:{intro:'单账户，轻量持续投放',title:'一个账户，从日常经营开始',description:'适合独立运营一个广告账户，用于日常更新素材和基础投放。',points:'积分基准'},
  P2:{intro:'双账户，月用量更充裕',title:'双账户持续投放推荐',description:'适合两条业务线或多个商品并行投放，多个广告账户共同使用套餐积分。'},
  P3:{intro:'更多素材，单人高产能',title:'多账户经营，高频更新素材',description:'适合同时管理多个广告账户，集中准备素材并开展多账户投放。'},
  E1:{intro:'小团队，分工协作投放',title:'多人分工，从小团队开始',description:'套用按成员和广告账户授权的管理方式，小团队可在同一服务内分工。',points:'积分基准'},
  E2:{intro:'多人协作，多业务持续投放',title:'多人、多账户协作推荐',description:'适合更多成员和广告账户协同使用，按客户空间划分业务并共享积分。'},
  E3:{intro:'多项目团队，规模化管理客户',title:'集中管理，更清晰地交接',description:'适合多业务线与多客户场景，集中管理团队权限、账户和客户空间。'},
};
const includedFeatures = ['创建与发布广告', '智能素材生成', '爆款复刻', '积分按任务结算'];
function pointRatio(sku: ContractSku) {
  const baseline=visiblePlans.value.find(plan=>plan.code===(sku.series==='TEAM'?'E1':'P1'));
  return baseline?.monthlyPoints && sku.monthlyPoints>baseline.monthlyPoints
    ? (sku.monthlyPoints/baseline.monthlyPoints).toLocaleString('zh-CN',{maximumFractionDigits:1}) : '';
}
const billingQuestions = [
  {title:'积分用完，小灵还会继续盯盘吗？',answer:'可用积分不足时，不会启动新的付费生成任务。盯盘和自动优化能力以当前套餐、服务状态和账户授权为准。'},
  {title:'包年提前取消，怎么结算？',answer:'包年一次支付，套餐积分按服务月发放。是否可取消及退款金额以订单状态和适用服务规则为准。'},
  {title:'增购积分有有效期，停订后能用吗？',answer:'增购积分的有效期以增购页为准，不延长订阅服务期。付费任务仍以当前服务是否有效为准。'},
  {title:'更换广告账户，会立即释放名额吗？',answer:'解绑保护期或交接未结束时，账户仍占用名额；释放时间以对应账户的实际状态为准。'},
];
function initialRetention(value:RetentionOptions):RetentionChoice{
  const choose=(key:keyof RetentionChoice)=>value[key].filter(x=>x.required
    ||(value.saved ? value.saved[key].includes(x.id) : value[key].length<=value.target[key])).map(x=>x.id);
  return { accounts:choose('accounts'),members:choose('members'),spaces:choose('spaces') };
}
const purchase=computed<CheckoutPurchase|undefined>(()=>{
  const q=offer.value;
  if(!q||q.sku.code!==selectedPlan.value?.code||q.term!==checkoutTerm.value||(newTeamCheckout.value&&q.newTeamName!==teamName.value.trim()))return;
  const details=[q.term==='YEAR'?'包年 · 积分按月发放':'包月',`每服务月 ${q.sku.monthlyPoints.toLocaleString('zh-CN')} 积分`,
    `${q.sku.accounts} 个广告账户${q.sku.series==='TEAM'?' · '+q.sku.members+' 位成员':''}`];
  if(q.newTeamName)details.push(`付款后开通独立团队「${q.newTeamName}」，套餐与积分归新团队。`);
  else if(q.action==='UPGRADE')details.push(`即时升级补差，本月补发 ${q.bonusPoints.toLocaleString('zh-CN')} 积分。原周期不变。`);
  else if(q.action==='NEXT')details.push(`从 ${date(q.startsAt)} 起生效，当前合同不变。`);
  else details.push('付款开通后开始计期。');
  if(downgrade.value)details.push('生效前须完成保留名单内的容量调整，未完成则暂不启用下期权益。');
  return {key:q.id,title:q.sku.name,payableFen:q.amountFen,details,createOrder:()=>checkoutContract(q)};
});
function money(value?:number){return value==null?'—':`¥${value.toLocaleString('zh-CN',{maximumFractionDigits:2})}`;}
function payMethod(raw?:string|null){
  const labels:Record<string,string>={ALIPAY:'支付宝',WECHAT:'微信支付',WX:'微信支付',MOCK:'演示支付',ADMIN:'后台调整'};
  return raw?labels[raw]??raw:'—';
}
function redirectTeam(p:ContractSku){return p.series==='TEAM'&&agreement.value.workspaceSeries==='PERSONAL'?agreement.value.ownedTeamId:null;}
function actionLabel(p:ContractSku){
  if (currentTier(agreement.value,p) || redirectTeam(p)) return planAction(agreement.value,p,term.value,hasCurrentSubscription.value);
  return '选择'+shortPlanName(p);
}
let overviewRequest: AbortController|undefined;
async function readOverview(){
  overviewRequest?.abort();
  const request=new AbortController();
  overviewRequest=request;
  try {
    const snapshot=await workspaceOverview(request.signal);
    if(!request.signal.aborted&&(!user.me?.tenantId||user.me.tenantId===snapshot.tenantId))workspace.value=snapshot;
  } catch { /* Quota and balance are optional; catalog and original orders remain usable. */ }
}
async function reload(){
  loading.value=true;loadError.value='';
  try {
    const [s,p,c,o]=await Promise.all([getSubscription(),listContractSkus(),getContracts(),canManage.value?getPendingOrder():Promise.resolve(null)]);
    sub.value=s;
    if(!plans.value.length){
      series.value=p.find(sku=>sku.code===routePlanCode.value)?.series??c.workspaceSeries??c.current?.sku.series??'PERSONAL';
      term.value=parseTerm(route.query.term)??c.current?.term??'MONTH';
    }
    plans.value=p;agreement.value=c;pendingOrder.value=o;
    void readOverview();
    await user.loadMe();
  } catch { loadError.value='订阅与账单加载失败，请重试'; }
  finally { loading.value=false; }
}
async function onPlan(p:ContractSku,cycle=term.value){
  error.value='';
  const team=redirectTeam(p);
  if(!team){
    if(pendingOrder.value){openPending(false);return;}
    teamName.value='';void router.push({query:{...route.query,plan:p.code,term:cycle},hash:route.hash});return;
  }
  switchingTeam.value=true;
  try {
    const session=await switchWorkspace(team);
    localStorage.setItem('lynx.token',session.token);
    window.location.assign('/subscription?term='+cycle);
  } catch(failure){ElMessage.error(requestFailure(failure).message);switchingTeam.value=false;}
}
function closeCheckout(){
  checkoutOrder.value=undefined;checkoutCancel.value=false;
  if(route.query.plan)void router.replace({query:{...route.query,plan:undefined,term:undefined},hash:route.hash});
}
function openPending(cancel:boolean){
  if(!pendingOrder.value)return;
  checkoutCancel.value=cancel;checkoutOrder.value=pendingOrder.value.orderId;
}
function rememberOrder(order:OrderView){if(order.status==='PENDING_PAY')pendingOrder.value=order;}
function viewPaymentResult(orderId:string){detailOrder.value=orderId;}
async function editScheduledRetention(){
  const id=agreement.value.next?.id;
  if(!id||manageBusy.value)return;
  manageOpen.value=true;manageOrder.value=id;manageOptions.value=undefined;manageError.value='';manageBusy.value='load';
  try {
    const result=await getScheduledRetention(id);
    manageOptions.value=result;scheduledRetention.value=initialRetention(result);
  } catch(failure){manageError.value=requestFailure(failure).message;}
  finally {manageBusy.value=undefined;}
}
async function saveRetention(){
  const id=manageOrder.value;
  if(!id||manageBusy.value)return;
  manageBusy.value='save';manageError.value='';
  try {
    agreement.value=await saveScheduledRetention(id,scheduledRetention.value);
    manageOpen.value=false;
  } catch(failure){manageError.value=requestFailure(failure).message;}
  finally {manageBusy.value=undefined;}
}
async function requestCancellation(){
  const id=agreement.value.next?.id;
  if(!id||manageBusy.value)return;
  manageBusy.value='cancel';
  try {
    try { await ElMessageBox.confirm('下期方案将停止开通，本期权益不变。退款由平台核对原订单后另行处理。','撤销已付款的下期方案',
      { confirmButtonText:'提交撤销',cancelButtonText:'返回',type:'warning' }); }
    catch { return; }
    if(agreement.value.next?.id!==id)return;
    await cancelScheduledContract(id);
    await reload();
    ElMessage.success('已提交撤销，退款待核对');
  } catch(failure){ElMessage.error(requestFailure(failure).message);}
  finally {manageBusy.value=undefined;}
}
async function orderTerminal(order:OrderView){
  if(pendingOrder.value?.orderId===order.orderId)pendingOrder.value=null;
  billRefresh.value++;
  if(order.status!=='PAID')return;
  if(order.type!=='POINT_RECHARGE') {
    try {
      agreement.value=await refreshContracts();
      sub.value=await getSubscription();
      await user.loadMe();
    } catch { /* Payment is confirmed; the original order retains fulfillment status. */ }
  }
  void readOverview();
}
async function toggleRenew(){
  if(!sub.value?.hasPaidSubscription||renewing.value)return;
  renewing.value=true;
  try {
    await patchAutoRenew(!sub.value.autoRenew);sub.value=await getSubscription();await user.loadMe();
    ElMessage.success(sub.value.autoRenew?'已开启自动续费':'已关闭自动续费');
  } catch { /* API reports failure. */ } finally { renewing.value=false; }
}
let teamQuoteRequest:AbortController|undefined;
watch([selectedPlan,checkoutTerm,newTeamCheckout,teamName,downgrade],([plan,cycle,isNewTeam,_name,isDowngrade],_previous,onCleanup)=>{
  teamQuoteRequest?.abort();
  offer.value=undefined;draftOptions.value=undefined;quoting.value=false;error.value='';
  if(!plan||pendingOrder.value||isNewTeam)return;
  const request=new AbortController();
  onCleanup(()=>request.abort());
  quoting.value=true;
  if(isDowngrade){
    void getRetentionOptions(plan.code,request.signal)
      .then(value=>{if(!request.signal.aborted){draftOptions.value=value;draftRetention.value=initialRetention(value);}})
      .catch(failure=>{if(!request.signal.aborted)error.value=requestFailure(failure).message;})
      .finally(()=>{if(!request.signal.aborted)quoting.value=false;});
    return;
  }
  void quoteContract(plan.code,cycle,request.signal).then(value=>{if(!request.signal.aborted)offer.value=value;})
    .catch(failure=>{if(!request.signal.aborted)error.value=requestFailure(failure).message;})
    .finally(()=>{if(!request.signal.aborted)quoting.value=false;});
});
async function requestDowngradeQuote(){
  const plan=selectedPlan.value;
  if(!plan||!downgrade.value||!draftOptions.value||quoting.value)return;
  const request=new AbortController();
  teamQuoteRequest=request;quoting.value=true;error.value='';
  try{
    const q=await quoteContract(plan.code,checkoutTerm.value,request.signal,undefined,draftRetention.value);
    if(!request.signal.aborted)offer.value=q;
  }catch(failure){if(!request.signal.aborted)error.value=requestFailure(failure).message;}
  finally{if(!request.signal.aborted)quoting.value=false;}
}
async function requestTeamQuote(){
  const plan=selectedPlan.value,name=teamName.value.trim();
  if(!plan||!newTeamCheckout.value||!name||quoting.value||pendingOrder.value)return;
  const request=new AbortController();
  teamQuoteRequest=request;
  quoting.value=true;error.value='';
  try {
    const q=await quoteContract(plan.code,checkoutTerm.value,request.signal,name);
    if(!request.signal.aborted)offer.value=q;
  } catch(failure){if(!request.signal.aborted)error.value=requestFailure(failure).message;}
  finally{if(!request.signal.aborted)quoting.value=false;}
}
async function reconcile(){
  if(busy.value)return;busy.value=true;
  try{await refreshContracts();await reload();}catch{ElMessage.error('暂时无法核对开通状态');}
  finally{busy.value=false;}
}
onMounted(reload);
onBeforeUnmount(()=>{teamQuoteRequest?.abort();overviewRequest?.abort();});
</script>

<style scoped>
.subscription-page {
  container-type: inline-size;
  --sub-cta: #6354f6;
  --sub-accent: color-mix(in srgb,var(--av4-brand) 70%,#8752df);
  --sub-line: var(--av4-line);
  --sub-card-line: color-mix(in srgb, var(--sub-accent) 14%, var(--sub-line));
  --sub-tint: var(--av4-soft);
  --sub-selected: var(--av4-selected);
  --sub-text: var(--av4-ink);
  --sub-muted: var(--av4-muted);
  --sub-card: var(--av4-card);
  color: var(--sub-text);
}
.subscription-page > .acct-card {
  padding: clamp(16px, 1.7cqi, 22px);
  border: 1px solid var(--sub-line);
  border-radius: 15px;
  background: var(--sub-card);
  box-shadow: none;
}
.subscription-page > .acct-card + .acct-card { margin-top: 18px; }
.subscription-page :is(#subscription-plans, #subscription-benefits, #subscription-billing-rules, #subscription-bills) { scroll-margin-top: 82px; }
.subscription-page :is(button, a, summary, .subscription-table-wrap):focus-visible { outline: 2px solid rgb(var(--c-primary)); outline-offset: 3px; }
.subscription-page :is(.link-act, .obtn) { font-size: 11px; }
.subscription-page .obtn { border-color: var(--sub-card-line); }
.subscription-muted { color: var(--sub-muted); font-size: 11px; line-height: 1.6; }
.subscription-page .subscription-overview { background: linear-gradient(95deg, color-mix(in srgb,var(--sub-tint) 45%,var(--sub-card)), var(--sub-card) 54%); padding-block: 21px; }
.subscription-overview__strip { display: flex; align-items: stretch; gap: 0; min-height: 76px; }
.subscription-overview__identity { display: flex; align-items: center; flex: 1.45; gap: 14px; min-width: 0; padding-inline-end: 16px; }
.subscription-mark {
  display: grid; place-items: center; flex: none; width: 46px; height: 46px;
  border: 1px solid var(--sub-card-line); border-radius: 13px; background: var(--sub-tint); color: var(--sub-accent);
}
.subscription-mark svg { width: 24px; height: 24px; }
.subscription-mark--small { width: 30px; height: 30px; border-radius: 8px; }
.subscription-mark--small svg { width: 17px; height: 17px; }
.subscription-overview__eyebrow, .subscription-overview__actions, .subscription-links { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; }
.subscription-overview__eyebrow h2, .subscription-overview__metric > p:first-child { color: var(--sub-muted); font-size: 12px; font-weight: 500; }
.subscription-overview__name { margin: 3px 0; font-size: 20px; font-weight: 700; line-height: 1.35; overflow-wrap: anywhere; }
.subscription-overview__name small, .subscription-overview__metric small { font-size: 12px; color: var(--sub-muted); font-weight: 400; }
.subscription-overview__metric { flex: 1; min-width: 0; padding-inline: clamp(12px,1.6cqi,22px); border-left: 1px solid var(--sub-line); }
.subscription-overview__metric strong { font-size: 28px; line-height: 1.42; font-weight: 750; letter-spacing: -.03em; font-variant-numeric: tabular-nums; }
.subscription-overview__actions { flex: none; justify-content: flex-end; align-content: center; gap: 9px; }
.subscription-overview__manage { display: inline-flex; align-items: center; gap: 2px; white-space: nowrap; }
.subscription-status, .subscription-pill {
  display: inline-flex; align-items: center; padding: 2px 7px; border-radius: 5px; white-space: nowrap;
  background: var(--sub-selected); color: var(--sub-accent); font-size: 10px; line-height: 1.5;
}
.subscription-status--active { background: var(--el-color-success-light-9); color: var(--el-color-success-dark-2); }
.subscription-current-details, .subscription-rules, .subscription-recharge { border-top: 1px solid var(--sub-line); margin-top: 14px; padding-top: 12px; }
.subscription-rules, .subscription-recharge { margin-top: 18px; padding-top: 14px; }
.subscription-current-details dl { display: flex; flex-wrap: wrap; gap: 10px 24px; }
.subscription-current-details dt { color: var(--sub-muted); font-size: 12px; }
.subscription-current-details dd { margin: 3px 0 0; font-size: 13px; }
.subscription-current-details > button { margin-top: 12px; }
.subscription-section__head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.subscription-section__head h2 { font-size: 16px; line-height: 1.4; }
.subscription-section__head p { margin-top: 5px; }
.subscription-section__head .link-act { display: inline-flex; align-items: center; gap: 4px; }
.subscription-section__head svg, .subscription-button svg { width: 15px; height: 15px; }
.subscription-shared { display: inline-flex; align-items: center; gap: 4px; color: var(--sub-muted); font-size: 10px; }
.subscription-shared svg { width: 12px; height: 12px; }
.subscription-notice { display: grid; gap: 5px; margin-top: 12px; padding: 10px 13px; border-radius: 8px; background: var(--sub-tint); font-size: 13px; }
.subscription-selectors { display: grid; grid-template-columns: 1fr auto 1fr; align-items: center; gap: 8px; margin-top: 19px; }
.subscription-switch--series { grid-column: 2; }
.subscription-cycle { justify-self: end; display: flex; align-items: center; gap: 6px; }
.subscription-switch {
  --el-radio-button-checked-bg-color: rgb(var(--c-primary));
  --el-radio-button-checked-border-color: rgb(var(--c-primary));
  padding: 4px; gap: 2px; border-radius: 8px; background: color-mix(in srgb,var(--sub-selected) 65%,var(--sub-card)); white-space: nowrap;
}
.subscription-switch :deep(.el-radio-button__inner) { border: 0; border-radius: 5px; min-width: 52px; padding: 7px 11px; background: transparent; color: var(--sub-muted); font-size: 11px; box-shadow: none !important; transition: none; }
.subscription-switch :deep(.el-radio-button.is-active .el-radio-button__inner) { background: var(--sub-cta); color: var(--el-color-white); }
.subscription-switch--series :deep(.el-radio-button__inner) { min-width: 102px; padding-block: 9px; font-size: 12px; }
.subscription-switch--series :deep(.el-radio-button.is-active .el-radio-button__inner) { background: var(--sub-card); color: var(--sub-text); font-weight: 600; }
.subscription-switch :deep(.el-radio-button__original-radio:focus-visible + .el-radio-button__inner) { outline: 2px solid var(--sub-accent); }
.subscription-catalog-hint { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 4px 14px; margin: 10px 0 31px; }
.subscription-catalog-hint__recommend { color: var(--sub-accent); }
.subscription-catalog { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.subscription-catalog--team { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.subscription-plan {
  box-sizing: border-box; position: relative; display: flex; flex-direction: column; min-width: 0;
  min-height: 600px; padding: 20px clamp(12px,1.35cqi,17px) 13px;
  border: 1px solid var(--sub-card-line); border-radius: 12px; background: var(--sub-card);
}
.subscription-plan--highlight { border-color: var(--sub-accent); background: linear-gradient(180deg,var(--sub-tint),var(--sub-card)); }
.subscription-plan__ribbon { position:absolute;inset-block-start:-10px;inset-inline-start:14px;background:var(--sub-accent);color:var(--el-color-white);border-radius:5px;padding:2px 9px;font-size:10px;font-weight:600;line-height:1.5; }
.subscription-plan__head { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 4px; }
.subscription-plan__head h3 { margin: 0; font-size: 17px; font-weight: 700; }
.subscription-plan__series { padding: 1px 4px; border-radius: 3px; color: var(--sub-muted); background: var(--sub-tint); font-size: 9px; white-space: nowrap; }
.subscription-plan__note { margin-top: 6px; min-height: 1.65em; }
.subscription-plan__price { margin-top: 28px; }
.subscription-plan__price-line { display: flex; align-items: baseline; flex-wrap: wrap; gap: 2px 4px; line-height: 1.12; }
.subscription-plan__price strong { font-size: clamp(25px, 2.7cqi, 32px); font-weight: 750; letter-spacing: -.045em; font-variant-numeric: tabular-nums; white-space: nowrap; }
.subscription-plan__price small, .subscription-plan__points small, .subscription-plan__limits small { color: var(--sub-muted); font-size: 10px; font-weight: 400; white-space: nowrap; }
.subscription-plan__renewal { min-height: 18px; margin-top: 5px; }
.subscription-plan__payment { margin: 18px 0 9px; }
.subscription-button {
  display: inline-flex; align-items: center; justify-content: center; gap: 5px; text-align: center;
  min-height: 34px; padding: 6px 11px; border: 1px solid var(--sub-line); border-radius: 7px;
  background: var(--el-bg-color); color: var(--sub-text); font-size: 13px; font-weight: 600;
}
.subscription-button:not(:disabled):hover { border-color: rgb(var(--c-primary)); color: var(--sub-accent); }
.subscription-button--primary { border-color: var(--sub-cta); background: var(--sub-cta); color: var(--el-color-white); }
.subscription-button--primary:not(:disabled):hover { background: rgb(var(--c-primary-hover)); color: var(--el-color-white); }
.subscription-button:disabled { opacity: .55; cursor: not-allowed; }
.subscription-plan__action { width: 100%; min-height: 34px; font-size: 11px; }
.subscription-plan__benefits { margin-top: 14px; padding-top: 13px; border-top: 1px solid var(--sub-line); }
.subscription-plan__points strong { font-size: 23px; font-weight: 750; line-height: 1.2; letter-spacing: -.035em; }
.subscription-plan__points { display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:3px 5px; }
.subscription-pill--ratio { gap: 3px; padding: 2px 6px; font-size: 9px; }
.subscription-pill--ratio b { font-size: 15px; letter-spacing: -.045em; }
.subscription-plan__points-tag { font-size: 9px; color: var(--sub-muted); }
.subscription-plan__points-note { margin-top: 5px; font-size: 10px; }
.subscription-plan__scenario { margin-top:auto; min-height: 70px; padding: 11px 10px; border-radius: 7px; background:var(--sub-tint); color:var(--sub-muted); font-size: 10px; line-height: 1.6; }
.subscription-plan__scenario strong { color: var(--sub-accent); font-size: 11px; font-weight: 600; }
.subscription-plan__scenario p { margin-top: 4px; }
.subscription-plan--highlight .subscription-plan__scenario { background: var(--sub-selected); }
.subscription-plan__fineprint { margin-top: 10px; color: var(--sub-muted); font-size: 9px; }
.subscription-plan__limits { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); margin: 24px 0 0; }
.subscription-plan__limits > div { display: flex; flex-direction: column-reverse; }
.subscription-plan__limits > div + div { padding-left: 12px; border-left: 1px solid var(--sub-line); }
.subscription-plan__limits dt { font-size: 10px; color: var(--sub-muted); }
.subscription-plan__limits dd { margin: 0; font-size: 19px; font-weight: 700; color: color-mix(in srgb,var(--sub-accent) 53%,var(--sub-text)); }
.subscription-plan__features { display: grid; gap: 4px; margin: 16px 0 14px; color: var(--sub-muted); font-size: 11px; line-height: 1.5; }
.subscription-plan__features li { display: flex; align-items: center; gap: 5px; }
.subscription-plan__features svg { width: 14px; height: 14px; flex: none; color: var(--sub-accent); }
.subscription-plan__feature--muted span { display: inline-block; flex: 0 0 14px; text-align: center; }
.subscription-rules p { margin-top: 7px; }
.subscription-rules__checks, .subscription-rules__checks span { display: flex; flex-wrap: wrap; align-items: center; gap: 5px 10px; }
.subscription-rules__checks svg { width: 12px; height: 12px; color: var(--sub-accent); }
.subscription-rules__checks span { gap: 3px; }
.subscription-recharge { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; font-size: 12px; }
.subscription-recharge > div { flex: 1; }
.subscription-table-wrap { margin-top: 16px; overflow-x: auto; }
.subscription-table { width: 100%; min-width: 470px; border-collapse: collapse; table-layout: fixed; font-size: 11px; color: var(--sub-muted); }
.subscription-table :is(th, td) { height: 39px; padding: 7px 10px; text-align: center; }
.subscription-table thead { background: var(--sub-tint); }
.subscription-table tbody tr { border-bottom: 1px solid var(--sub-line); }
.subscription-table th:first-child { width: 28%; text-align: left; }
.subscription-table tbody th { font-weight: 500; }
.subscription-table__current { background: color-mix(in srgb,var(--sub-tint) 78%,var(--sub-card)); color: var(--sub-accent); }
.subscription-footnote { margin-top: 11px; }
.subscription-faq { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: 24px; align-items: start; margin-top: 21px; }
.subscription-faq details { border-top: 1px solid var(--sub-line); }
.subscription-faq summary { display: flex; justify-content: space-between; align-items: center; gap: 9px; min-height: 38px; padding: 9px 0; cursor: pointer; font-size: 11px; color: var(--sub-muted); }
.subscription-faq summary::-webkit-details-marker { display: none; }
.subscription-faq svg { flex: none; width: 14px; height: 14px; color: var(--sub-accent); }
.subscription-faq details[open] svg { transform: rotate(45deg); }
.subscription-faq p { padding-bottom: 10px; color: var(--sub-muted); font-size: 13px; line-height: 1.6; }
.subscription-plan__price del { color: var(--sub-muted); font-size: 9px; white-space: nowrap; }
.billing-rules { display:grid; gap:12px; }.billing-rules dt{font-weight:600}.billing-rules dd{margin:4px 0 0;color:var(--av4-muted);font-size:13px}
@container (max-width: 850px) {
  .subscription-overview__strip { flex-wrap: wrap; }
  .subscription-overview__identity { flex-basis: 31%; }
  .subscription-overview__actions { flex: 0 0 100%; justify-content: flex-start; margin-top: 12px; }
  .subscription-catalog { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .subscription-catalog--team { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .subscription-plan { min-height: 0; }
}
@container (max-width: 580px) {
  .subscription-selectors { display: flex; justify-content: space-between; flex-wrap: wrap; }
  .subscription-overview__identity { flex-basis: 100%; }
  .subscription-overview__strip { gap: 8px; }
  .subscription-overview__metric { flex-basis: 45%; border-left: 0; border-top: 1px solid var(--sub-line); padding: 9px 0 0; }
  .subscription-catalog--team { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .subscription-faq { grid-template-columns: minmax(0, 1fr); }
  .subscription-table th:first-child { position: sticky; left: 0; background: var(--sub-card); }
  .subscription-table thead th:first-child { background: var(--sub-tint); }
}
@container (max-width: 365px) {
  .subscription-catalog, .subscription-catalog--team { grid-template-columns: minmax(0, 1fr); }
}
.account-pending-order .el-button {
    height: 36px;
    padding-inline: 14px;
    border-radius: 8px;
    font-size: 13px;
    font-weight: 600;
    line-height: 1.25;
}
.account-pending-order .el-button:not(:disabled) {
    background-color: var(--el-button-bg-color);
    color: var(--el-button-text-color);
}
.account-pending-order .el-button:not(:disabled):hover { background-color: var(--el-button-hover-bg-color); }
.account-pending-order .el-button + .el-button { margin-left: 0; }
@media (max-width: 639px) {
    .account-pending-order .el-button {
        height: 40px;
        padding-inline: 12px;
    }
}
</style>
