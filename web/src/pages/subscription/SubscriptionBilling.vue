<template>
  <div v-if="loading" class="acct-card nodata" role="status">正在加载订阅信息…</div>
  <div v-else-if="loadError" class="acct-card nodata"><p class="account-error">{{ loadError }}</p><button class="obtn mt-[18px]" @click="reload">重新加载</button></div>
  <div v-else class="subscription-page">
    <nav class="billing-tabs" aria-label="订阅与积分">
      <button v-for="tab in tabs" :key="tab.id" type="button" :aria-current="active===tab.id?'page':undefined" @click="selectTab(tab.id)">{{ tab.label }}</button>
    </nav>
    <p v-if="overviewError" role="alert" class="account-error">余额与账户容量加载失败。<button class="link-act" @click="readOverview()">重试</button></p>
    <template v-if="active==='plans'">
    <section class="acct-card subscription-overview" aria-labelledby="subscription-current-heading">
      <header class="subscription-section__head">
        <h2 id="subscription-current-heading" class="acct-card__t">当前订阅</h2>
        <span class="subscription-muted">{{ workspaceSeries==='TEAM'?'团队共享积分与容量':'个人工作 · 仅本人使用' }}</span>
      </header>
      <div class="subscription-overview__strip">
        <div class="subscription-overview__identity">
          <div class="subscription-overview__eyebrow">
            <p class="subscription-overview__name">{{ seriesLabel(workspaceSeries) }} · {{ currentPlanName }}</p>
            <span v-if="currentStatus" class="subscription-status" :class="{ 'subscription-status--active': currentStatus === '使用中' }">{{ currentStatus }}</span>
          </div>
          <p v-if="currentEndsAt" class="subscription-muted">{{ time(agreement.current?.startsAt || sub?.periodStart).slice(0,16) }} 至 {{ time(currentEndsAt).slice(0,16) }} · {{ termLabel(currentTerm) }}</p>
        </div>
        <div class="subscription-overview__metric">
          <p>{{ (workspace?.wallet?.available ?? 0) < 0 ? '积分余额（欠分）' : '当前可用积分' }}</p>
          <strong class="balance-number">{{ formatCount(workspace?.wallet?.available ?? workspace?.availablePoints) }}</strong><small v-if="workspace"> 积分</small>
          <p class="subscription-muted"><span v-if="agreement.current?.nextGrantAt">下次发放 {{ date(agreement.current.nextGrantAt) }} · </span><button v-if="canManage" type="button" class="link-act" @click="batchOpen=true">积分批次与有效期 →</button><button v-else class="link-act" @click="selectTab('points')">积分明细 →</button></p>
        </div>
        <div class="subscription-overview__metric">
          <p>可接入广告账户</p>
          <strong>{{ formatCount(workspace?.accountsUsed) }}</strong><small> / {{ formatCount(workspace?.accountLimit) }} 个</small>
          <p v-if="canManage" class="subscription-muted"><router-link class="link-act" to="/accounts?tab=oauth">已接入 / 套餐总容量 · 管理</router-link></p>
        </div>
        <div v-if="canManage || hasCurrentSubscription" class="subscription-overview__actions">
          <template v-if="canManage">
            <button v-if="canTopUp" class="obtn" @click="rechargeOpen=true">增购积分</button>
            <a href="#subscription-plans" class="subscription-button subscription-button--primary">{{ trial ? '升级正式套餐' : '查看套餐' }} <span aria-hidden="true">↗</span></a>
          </template>
          <button v-if="hasCurrentSubscription" class="link-act subscription-overview__manage" type="button"
            :aria-expanded="showCurrentDetails" aria-controls="subscription-current-details" @click="showCurrentDetails=!showCurrentDetails">
            {{ canManage ? '管理订阅' : '查看订阅详情' }}
          </button>
        </div>
      </div>
      <p class="billing-tip"><AccountIcon name="sparkle" />{{ currentHint }}</p>
      <AccountModal v-if="hasCurrentSubscription && showCurrentDetails" :title="canManage?'管理订阅':'订阅详情'" @close="showCurrentDetails=false">
      <div id="subscription-current-details" class="subscription-current-details">
        <h3>{{ seriesLabel(workspaceSeries) }} · {{ currentPlanName }} · {{ termLabel(currentTerm) }}</h3>
        <dl>
          <div><dt>订阅周期</dt><dd>{{ date(agreement.current?.startsAt || sub?.periodStart) }} 至 {{ date(currentEndsAt) }}</dd></div>
          <div v-if="agreement.current?.sku.standardMonthFen && !trial"><dt>标准月付价格</dt><dd>{{ money(agreement.current.sku.standardMonthFen/100) }}</dd></div>
          <div><dt>套餐价格</dt><dd>{{ money(currentDisplayPrice) }} / {{ trial ? '7天' : currentTerm === 'YEAR' ? '年' : '月' }}</dd></div>
          <div v-if="sub?.hasPaidSubscription"><dt>剩余天数</dt><dd>{{ sub.remainingDays }} 天</dd></div>
          <div><dt>续订方式</dt><dd>
            <span v-if="agreement.current || sub?.payMethod==='ALIPAY'">手动续订</span>
            <button v-else-if="canManage" type="button" class="link-act" :disabled="renewing" @click="toggleRenew">{{ renewing ? '更新中…' : sub?.autoRenew ? '自动续费已开启' : '自动续费已关闭' }}</button>
            <span v-else>{{ sub?.autoRenew ? '自动续费已开启' : '自动续费已关闭' }}</span>
          </dd></div>
          <div><dt>支付方式</dt><dd>{{ payMethod(sub?.payMethod) }}</dd></div>
        </dl>
        <button v-if="canManage && agreement.current && !trial" class="subscription-button" type="button"
          :disabled="busy || !!agreement.next || !!agreement.outstanding" @click="onPlan(agreement.current.sku,currentTerm)">预约续订</button>
        <button v-if="canManage" class="link-act" type="button" @click="showCurrentDetails=false;selectTab('bills')">订单与退款 →</button>
        <p class="billing-tip">{{ trial?'体验版不支持普通退订退款。':'已使用当月不作普通退订退款；未来未开始服务月按实付分摊退款，年付不按标准月价倒扣。' }}法定及平台未履约例外保留。</p>
        <p class="billing-tip">订阅到期不会自动停止广告投放，请在广告平台核对投放状态。</p>
      </div>
      <template #footer><a v-if="canManage" href="#subscription-plans" class="btn-modal-ghost" @click="showCurrentDetails=false">变更套餐</a><button class="btn-modal-primary" type="button" @click="showCurrentDetails=false">我知道了</button></template>
      </AccountModal>
      <div v-if="pendingOrder" class="account-pending-order">
        <p>{{ pendingOrder.cancellationRequested ? '订单取消处理中，原订单金额' : '有一笔待支付订单，应付' }} {{ money(pendingOrder.payableYuan) }}</p>
        <div v-if="canManage">
          <el-button type="primary" :disabled="busy" @click="openPending(false)">{{ pendingOrder.cancellationRequested ? '查看取消进度' : '继续支付' }}</el-button>
          <el-button type="primary" :disabled="busy" @click="viewPaymentResult(pendingOrder.orderId)">查询支付结果</el-button>
          <el-button v-if="!pendingOrder.cancellationRequested" type="primary" :disabled="busy" @click="openPending(true)">取消订单</el-button>
        </div>
      </div>
    </section>
    <section id="subscription-plans" class="acct-card subscription-section" aria-labelledby="subscription-plans-heading" tabindex="-1">
      <header class="subscription-section__head">
        <div><h2 id="subscription-plans-heading" class="acct-card__t">选择适合你的服务方案</h2>
          <p class="subscription-muted">根据广告账户数量和协作人数，按需选择套餐。</p></div>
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
        <span>{{ series === 'TEAM' ? '适合直营企业、代运营及多人投放团队，一套订阅共享积分与容量。' : '适合商家、独立投手及企业内个人经营投放。' }}</span>
      </div>
      <div v-if="cards.length" class="subscription-catalog" :class="{ 'subscription-catalog--team': series === 'TEAM' }">
        <article v-for="{ sku, price, isCurrent, copy, selected } in cards" :key="sku.code" :data-plan="sku.code"
          class="subscription-plan" :class="{ 'subscription-plan--selected': selected }" @click="selectCard(sku)">
          <span v-if="sku.code===recommendedCode" class="subscription-plan__ribbon">{{ sku.code==='P2'?'推荐·持续经营投放':'推荐·多人多账户协作' }}</span>
          <header>
            <div class="subscription-plan__head">
              <h3>
                <input type="radio" name="subscription-plan" class="subscription-plan__choice"
                  :aria-label="sku.name" :checked="selected" @change="selectCard(sku)" />
                {{ shortPlanName(sku) }}
              </h3>
              <span class="subscription-plan__series">{{ sku.code==='P0' ? '7天体验' : isCurrent ? '当前使用' : seriesLabel(sku.series) }}</span>
            </div>
            <p class="subscription-muted subscription-plan__note">{{ copy?.intro || `${formatCount(sku.accounts)} 个广告账户 · ${formatCount(sku.members)} 人使用` }}</p>
          </header>
          <div class="subscription-plan__price">
            <p class="subscription-plan__price-line"><strong>{{ price.headline }}</strong><small>{{ sku.code==='P0'?'/7天':'/月' }}</small><del v-if="price.comparison">{{ term==='YEAR'?'月付标准':'标准价' }}{{ price.comparison }}/月</del></p>
            <p class="subscription-muted subscription-plan__renewal">{{ price.contract }}<template v-if="price.renewal"><br v-if="term==='YEAR'"><span v-else> · </span>{{ price.renewal }}</template></p>
            <p class="subscription-muted subscription-plan__payment">{{ price.payment }}</p>
          </div>
          <button v-if="canManage" type="button" class="subscription-button subscription-plan__action"
            :class="{ 'subscription-button--primary': selected }"
            :disabled="(sku.code==='P0' && !canTrial) || busy || (redirectTeam(sku) ? switchingTeam : !!agreement.next || !!agreement.outstanding)"
            @click.stop="onPlan(sku)">{{ actionLabel(sku) }}</button>
          <div class="subscription-plan__benefits">
            <div class="subscription-plan__points">
              <div><strong>{{ formatCount(sku.monthlyPoints) }}</strong> <small>{{ sku.code==='P0'?'积分/7天':'积分/月' }}</small></div>
              <span v-if="pointRatio(sku)" class="subscription-pill subscription-pill--ratio">较{{ series==='TEAM'?'标准版':'入门版' }} <b>{{ pointRatio(sku) }}倍</b></span>
              <span v-else-if="copy?.points" class="subscription-plan__points-tag">{{ copy.points }}</span>
            </div>
            <p class="subscription-muted subscription-plan__points-note">{{ sku.code==='P0'?'7天共用一份积分':'逐服务月发放，当月有效' }}</p>
            <dl class="subscription-plan__limits">
              <div><dt>可接入广告账户</dt><dd>{{ formatCount(sku.accounts) }}<small> 个</small></dd></div>
              <div><dt>使用人数 · 含所有者</dt><dd>{{ formatCount(sku.members) }}<small> 人</small></dd></div>
            </dl>
          </div>
          <ul class="subscription-plan__features">
            <li><AccountIcon name="check" />智能素材生成 · 爆款复刻</li>
            <li><AccountIcon name="check" />商品投流组合推荐</li>
            <li><AccountIcon name="check" />盯盘优化 · 授权内执行</li>
            <li><AccountIcon name="check" />{{ sku.series==='TEAM' ? '成员协作 · 角色权限管理' : '个人经营 · 多账户管理' }}</li>
          </ul>
          <div v-if="copy" class="subscription-plan__scenario"><strong>{{ copy.title }}</strong><p>{{ copy.description }}</p></div>
          <p class="subscription-plan__fineprint">{{ sku.series==='TEAM' ? '共享积分，成员总额包含所有者' : '个人独立使用，多账户共用套餐积分' }}</p>
        </article>
      </div>
      <p v-else class="nodata">当前暂无可展示的套餐。</p>
      <div v-if="cards.length" class="subscription-rules subscription-muted">
        <div class="subscription-rules__checks"><strong>经营服务＋按需用量</strong><span v-for="label in includedFeatures" :key="label"><AccountIcon name="check" />{{ label }}</span></div>
        <p>首月优惠仅限符合条件的首次正式订阅；年付{{ savings ? '省'+savings+'%，' : '' }}不叠加首月优惠。包年一次支付，积分按服务月发放，当月有效。次年价格按当前在售价测算，下单前确认。</p>
        <p>套餐价格不包含广告投放费用，广告费由广告平台另行收取。</p>
      </div>
      <div v-if="canTopUp" id="subscription-recharge" class="subscription-recharge">
        <span class="subscription-mark subscription-mark--small"><AccountIcon name="sparkle" /></span>
        <div><strong>账户容量够用，只需补充素材？</strong><p class="subscription-muted">{{ topUpLine }}</p></div>
        <button class="link-act" @click="billingRulesOpen=true">查看扣分规则</button>
        <button class="obtn" type="button" :aria-expanded="rechargeOpen" aria-controls="subscription-recharge-panel" @click="rechargeOpen=!rechargeOpen">{{ rechargeOpen?'收起':'增购积分' }}</button>
      </div>
    </section>
    <section v-if="visiblePlans.length" id="subscription-benefits" class="acct-card subscription-section" aria-labelledby="subscription-benefits-heading" tabindex="-1">
      <header class="subscription-section__head">
        <div><h2 id="subscription-benefits-heading" class="acct-card__t">权益与素材参考量</h2><p class="subscription-muted">各类数量为积分全部用于单一任务的参考，不能叠加。</p></div>
        <button class="link-act" type="button" @click="billingRulesOpen=true">查看计费规则</button>
      </header>
      <div class="subscription-table-wrap" tabindex="0" role="region" aria-label="套餐权益对比表">
        <table class="subscription-table">
          <thead><tr><th scope="col">套餐权益</th><th v-for="plan in cards" :key="plan.sku.code" scope="col" :class="{ 'subscription-table__current': plan.selected }">{{ shortPlanName(plan.sku) }}</th></tr></thead>
          <tbody><tr v-for="row in comparison" :key="row.label">
            <th scope="row">{{ row.label }}</th>
            <td v-for="(value, index) in row.values" :key="index" :class="{ 'subscription-table__current': cards[index]?.selected }"><span v-if="value==='包含'" aria-hidden="true">✓ </span>{{ value }}</td>
          </tr></tbody>
        </table>
      </div>
      <p class="subscription-footnote subscription-muted">✧　基础20秒视频2,400积分，图片50积分；额外参考输入、文案、分析等收费环节计入任务报价。生成素材不可下载，自行上传原始素材可下载。</p>
    </section>
    <section id="subscription-billing-rules" class="acct-card subscription-section" aria-labelledby="subscription-faq-heading" tabindex="-1">
      <header class="subscription-section__head"><h2 id="subscription-faq-heading" class="acct-card__t">购买前了解</h2><button class="link-act" type="button" @click="billingRulesOpen=true">完整计费规则 ↗</button></header>
      <div class="subscription-faq">
        <div v-for="item in purchaseQuestions" :key="item.title">
          <b>{{ item.title }}</b><p class="subscription-muted">{{ item.answer }}</p>
        </div>
      </div>
    </section>
    <div v-if="canManage" class="finance-entry subscription-muted">
      <span>付款记录、退款进度及开票申请统一在“账单与发票”管理。</span>
      <button class="link-act" type="button" @click="selectTab('bills')">查看账单与发票 →</button>
    </div>
    </template>
    <template v-else-if="active==='points'">
      <section class="acct-card usage-summary">
        <div><span class="usage-label">当前可用积分</span><strong class="balance-number">{{ formatCount(workspace?.wallet?.available ?? workspace?.availablePoints) }}</strong>
          <small v-if="(workspace?.wallet?.available ?? workspace?.availablePoints ?? 0) < 0">充值先抵欠分，余额大于 0 后可发起新任务。</small>
        </div>
        <div v-if="usage"><span>{{ usage.scope==='SELF'?'本服务月本人已使用':'本服务月已使用' }}</span><strong>{{ formatCount(Number(usage.used)) }}</strong></div>
        <div v-if="usageError" role="alert">用量加载失败 <button class="link-act" @click="readUsage">重试</button></div>
        <div v-if="held>0"><span>任务暂占</span><strong>{{ formatCount(held) }}</strong>
          <button class="link-act" @click="heldOpen=true">暂占是什么？</button>
        </div>
        <div v-if="canManage" class="usage-links"><button class="link-act" @click="batchOpen=true">查看积分详情 →</button>
          <button class="link-act" @click="pointsOpen=true">查看积分流水 →</button></div>
        <button v-if="canTopUp && !headerActions" class="subscription-button subscription-button--primary" @click="rechargeOpen=true">增购积分</button>
        <p v-if="usage" class="subscription-muted w-full">截至 {{ date(usage.snapshotAt) }} · {{ usage.scope==='SELF'?'共享余额，使用量仅统计本人':'当前服务用量' }}<span v-if="usage.earliestExpiry"> · 最早到期 {{ date(usage.earliestExpiry) }}</span></p>
      </section>
      <PointTaskDetails subscription :initial-filter="initialFilter" :service-month="!initialFilter" :owner="workspaceSeries==='TEAM' && (canManage || user.me?.memberRole==='ADMIN')" :refresh-key="billRefresh" />
      <WorkflowBudgets v-if="canManage" :key="user.me?.tenantId" />
    </template>
    <template v-else>
    <PaymentBills v-if="canManage" id="subscription-bills" tabindex="-1" :key="user.me?.tenantId || ''" :refresh-key="billRefresh" @detail="viewPaymentResult" @ordered="rememberOrder" @terminal="orderTerminal" />
    </template>
  </div>
  <AccountModal v-if="canManage && rechargeOpen && !canTopUp" title="增购需要有效正式订阅" @close="rechargeOpen=false">
    <p>{{ trial?'体验期间不能增购积分。':'当前没有有效的正式订阅。' }}开通正式套餐后可增购，增购不会延长服务期。</p>
    <template #footer><a href="#subscription-plans" class="btn-modal-primary" @click="rechargeOpen=false;active='plans'">查看套餐</a></template>
  </AccountModal>
  <template v-else-if="canTopUp">
  <WorkspaceRecharge v-if="canManage && rechargeOpen" embedded :plan-name="currentPlanName" :key="user.me?.tenantId" @close="rechargeOpen=false" @ordered="rememberOrder" @terminal="orderTerminal" />
  </template>
  <PointBatchDetails v-if="batchOpen && canManage" @close="batchOpen=false" />
  <AccountModal v-if="heldOpen" title="任务暂占积分" @close="heldOpen=false">
    <p>仅历史任务按原约定暂占积分，暂占不等于实际扣费。新任务不预扣、不冻结积分。</p>
    <dl class="billing-rules">
      <div><dt>1 · 开始任务</dt><dd>预留本次最高预算，避免同一笔积分被重复使用。</dd></div>
      <div><dt>2 · 核对交付</dt><dd>以实际交付和核实的用量结算。结果不确定时，暂占会保留到核对结束或超时释放。</dd></div>
      <div><dt>3 · 释放余额</dt><dd>未用完的积分按原批次释放，有效期不延长。</dd></div>
    </dl>
    <p class="billing-tip">例如：暂占 2,600 积分，实际使用 2,400 积分，剩余 200 积分退回原批次。已过期的积分不再可用。</p>
    <template #footer><button type="button" class="btn-modal-primary" @click="heldOpen=false">我知道了</button></template>
  </AccountModal>
  <AccountModal v-if="pointsOpen && canSeeBalance" title="积分明细" expanded @close="pointsOpen=false">
    <PointLedgerTable :fetch-page="workspacePointHistory" show-date-filter />
    <template #footer><button class="av4-button" type="button" @click="pointsOpen=false">关闭</button></template>
  </AccountModal>
  <AccountModal v-if="billingRulesOpen && !loading && !loadError" title="计费规则" expanded @close="billingRulesOpen=false">
    <dl class="billing-rules">
      <div><dt>基础素材如何计费？</dt><dd>基础 720p 视频每秒 120 积分，20 秒为 2,400 积分；独立图片每张 50 积分，五图图文的图片部分为 250 积分。额外输入、文案和分析以任务报价为准。</dd></div>
      <div v-if="topUpRate"><dt>增购怎么换算？</dt><dd>每积分 {{ topUpRate }} 元；基础20秒视频折合 {{ money(topUpRate*2400) }}，以实际任务用量和报价为准。</dd></div>
      <div><dt>复刻会重复计费吗？</dt><dd>复刻按实际收费环节合计，不按固定倍数计费。提价需重新确认，平台原因重试不重复收费。</dd></div>
      <div><dt>积分什么时候扣？</dt><dd>可用积分大于 0 即可发起计费任务，不预扣、不冻结。按成功交付的实际用量扣分，不超过已确认的计费上限。未交付不扣分。</dd></div>
      <div><dt>实际用量超过余额怎么办？</dt><dd>本次正常交付，余额可以为负。充值先抵欠分，未还清的部分继续保留；余额大于 0 后可发起新的计费任务。</dd></div>
      <div v-for="item in billingQuestions" :key="item.title"><dt>{{ item.title }}</dt><dd>{{ item.answer }}</dd></div></dl>
    <template #footer><button class="av4-button" type="button" @click="billingRulesOpen=false">关闭</button></template>
  </AccountModal>
  <AccountModal v-if="detailOrder && canManage" title="订单详情" expanded @close="detailOrder=undefined">
    <PaymentResult :embedded-order-id="detailOrder" />
    <template #footer><button class="av4-button" type="button" @click="detailOrder=undefined">关闭</button></template>
  </AccountModal>
  <UnifiedCheckout v-if="checkoutOrder || selectedPlan" :key="checkoutOrder || `${selectedPlan?.code}:${checkoutTerm}`"
    :existing-id="checkoutOrder" :existing-title="checkoutOrder ? undefined : selectedPlan?.name"
    :cancel-only="checkoutCancel" :purchase="checkoutOrder ? undefined : purchase"
    :preview-only="!!pendingOrder && !checkoutOrder" :pending-cancellation="pendingOrder?.cancellationRequested" @view-pending="openPending(false)"
    @close="closeCheckout" @ordered="rememberOrder" @terminal="orderTerminal">
    <template v-if="!checkoutOrder">
      <label v-if="newTeamCheckout" class="flex items-center gap-2">团队名称
        <el-input v-model="teamName" maxlength="128" placeholder="输入新团队名称" :disabled="quoting" />
      </label>
      <button v-if="newTeamCheckout && !offer" type="button" class="obtn"
        :disabled="quoting || !teamName.trim()" @click="requestTeamQuote">查看报价</button>
      <template v-if="downgrade && draftOptions && !offer">
        <RetentionPicker v-model="draftRetention" :options="draftOptions" :disabled="quoting" />
        <button type="button" class="obtn" :disabled="quoting" @click="requestDowngradeQuote">核对保留名单并报价</button>
      </template>
      <p v-if="quoting" role="status">正在核对报价…</p>
      <p v-if="error" class="account-error" role="alert">{{ error }}</p>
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
import { switchWorkspace, workspacePointHistory } from '@/features/tenant/workspaceApi';
import { getSubscription, patchAutoRenew, getPendingOrder, getRechargeCatalog, type OrderView, type SubscriptionView } from '@/features/billing/billingApi';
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
import { useWorkspaceBalance } from '@/features/tenant/useWorkspaceBalance';
import { date, time } from '@/pages/accounts/accountFormat';
import {readUsageSummary,type UsageSummary} from '@/features/billing/pointTaskReportApi';
import WorkflowBudgets from './WorkflowBudgets.vue';
import PointTaskDetails from '@/pages/accounts/PointTaskDetails.vue';
import PointBatchDetails from '@/pages/accounts/PointBatchDetails.vue';
import PaymentBills from './PaymentBills.vue';
import PaymentResult from './PaymentResult.vue';
import UnifiedCheckout from './UnifiedCheckout.vue';
import { useCancellationRefresh } from '@/features/billing/useCancellationRefresh';
import RetentionPicker from './RetentionPicker.vue';

const user=useUserStore(),route=useRoute(),router=useRouter();
const { initialFilter }=defineProps<{headerActions?:boolean;initialFilter?:{binding?:string;actor?:string;from?:string;to?:string}}>();
function tabForHash(hash: string) {
  if (hash==='#subscription-bills' && user.me?.memberRole==='OWNER') return 'bills';
  return hash==='#subscription-points' ? 'points' : 'plans';
}
const active=ref<string>(initialFilter?'points':tabForHash(route.hash));
watch(()=>route.hash,hash=>{active.value=tabForHash(hash);});
function selectTab(tab: string) {
  active.value=tab;
  const hash=tab==='plans'?'':'#subscription-'+tab;
  if(route.hash!==hash) void router.replace({query:route.query,hash});
  window.scrollTo(0,0);
}
const topUpRate=ref<number>();
const topUpLine=ref('增购不增加账户或成员名额，不延长服务期。');
const batchOpen=ref(false),heldOpen=ref(false);
const pointsOpen=ref(false),rechargeOpen=ref(false),detailOrder=ref<string>();
const billingRulesOpen=defineModel<boolean>('billingRules',{default:false});
const sub=ref<SubscriptionView|null>(null), plans=ref<ContractSku[]>([]);
const { data:workspace, isError:overviewError, refetch:readOverview }=useWorkspaceBalance(false);
const series=ref<ContractSeries>('PERSONAL'),term=ref<ContractTerm>('MONTH'),agreement=ref<ContractState>({});
const workspaceSeries=computed(() => agreement.value.workspaceSeries ?? agreement.value.current?.sku.series
  ?? (workspace.value?.isTeam ? 'TEAM' : 'PERSONAL'));
const currentTerm=computed(() => agreement.value.current?.term ?? 'MONTH');
const currentEndsAt=computed(() => agreement.value.current?.endsAt ?? sub.value?.periodEnd);
const currentPlanName=computed(() => agreement.value.current ? shortPlanName(agreement.value.current.sku) : sub.value?.hasPaidSubscription ? sub.value.planName : expired.value ? '已到期' : '尚未开通');
const hasCurrentSubscription=computed(() => !!agreement.value.current || !!sub.value?.hasPaidSubscription);
const expired=computed(()=>!hasCurrentSubscription.value && !!sub.value?.periodEnd && Date.parse(sub.value.periodEnd)<=Date.now());
const trial=computed(()=>agreement.value.current ? agreement.value.current.term==='TRIAL' : sub.value?.planCode==='P0'&&hasCurrentSubscription.value);
const currentStatus=computed(() => hasCurrentSubscription.value ? '使用中' : undefined);
const showCurrentDetails=ref(false);
const currentDisplayPrice=computed(()=>agreement.value.current
  ? (agreement.value.current.term==='YEAR'?agreement.value.current.sku.yearFen:agreement.value.current.sku.monthFen)/100
  : sub.value?.listPriceYuan);
const offer=ref<ContractQuote>(),quoting=ref(false),teamName=ref(''),switchingTeam=ref(false);
const busy=ref(false),renewing=ref(false),loading=ref(true),loadError=ref(''),error=ref('');
const canManage=computed(()=>user.me?.memberRole==='OWNER');
const tabs=computed(()=>[{id:'plans',label:canManage.value?'套餐与订阅':'套餐权益'},{id:'points',label:'积分明细'},
  ...(canManage.value?[{id:'bills',label:'账单与发票'}]:[])]);
const canTopUp=computed(()=>canManage.value && hasCurrentSubscription.value && !trial.value);
defineExpose({
  showTopUp:computed(()=>active.value==='points'&&canTopUp.value&&!loading.value&&!loadError.value),
  topUp:()=>{if(canTopUp.value)rechargeOpen.value=true;},
});
const canTrial=computed(()=>agreement.value.trialEligible===true && !hasCurrentSubscription.value);
const currentHint=computed(()=>{
  if(expired.value)return '订阅已到期，请续订后继续使用。原广告可能仍在消耗，订阅到期不会自动停投。';
  if(!hasCurrentSubscription.value)return canTrial.value?'可购买7天体验，或直接选择正式套餐。':'选择正式套餐，开通后即可使用。';
  if(trial.value)return '体验剩余 '+sub.value?.remainingDays+' 天，体验积分于 '+date(currentEndsAt.value)+' 到期，不结转。';
  if(workspace.value?.wallet && workspace.value.wallet.available<=0)return '不需积分的功能仍可使用，新的计费任务需先补充积分。';
  return '套餐提供持续投放经营服务；生成、复刻及其他计费模型任务按积分使用。';
});
const canSeeBalance=computed(() => canManage.value || user.me?.memberRole === 'FINANCE' || user.me?.memberRoles?.includes('FINANCE'));
const pendingOrder=ref<OrderView|null>(null),checkoutOrder=ref<string>(),checkoutCancel=ref(false),billRefresh=ref(0);
const usage=ref<UsageSummary>(),usageError=ref(false);
const held=computed(()=>workspace.value?.wallet?.frozen??Number(usage.value?.held||0));
let usageRequest:AbortController|undefined;
async function readUsage(){
  usageRequest?.abort();
  const req=usageRequest=new AbortController();
  usage.value=undefined;usageError.value=false;
  try{const data=await readUsageSummary(req.signal);if(!req.signal.aborted)usage.value=data;}
  catch{if(!req.signal.aborted)usageError.value=true;}
}
watch([active,billRefresh],()=>{if(active.value==='points'){void readUsage();void readOverview();}});
const aliases:Record<string,string>={basic:'P1',pro:'P2',flagship:'P3'};
const visiblePlans=computed(() => seriesPlans(plans.value, series.value));
const recommendedCode=computed(() => series.value==='TEAM'?'E2':'P2');
// Comparing plans is independent of opening a quote or changing the active subscription.
const choices=ref<Partial<Record<ContractSeries,string>>>({});
const chosenCode=computed(() => {
  const visible=visiblePlans.value;
  return visible.find(p=>p.code===choices.value[series.value])?.code
    ?? visible.find(p=>p.code===recommendedCode.value)?.code ?? visible[0]?.code;
});
function selectCard(sku:ContractSku) {
  choices.value[sku.series]=sku.code;
}
const savings=computed(() => annualSavings(visiblePlans.value));
const comparison=computed(() => benefitRows(series.value, visiblePlans.value));
const cards=computed(() => visiblePlans.value.map(sku => {
  const isCurrentTier=currentTier(agreement.value, sku);
  return {sku, price:catalogCardPrice(sku,term.value), isCurrentTier, isCurrent:isCurrentTier && (sku.code==='P0'||currentTerm.value===term.value),
    copy:planNotes[sku.code],selected:sku.code===chosenCode.value};
}));
const routePlanCode=computed(() => typeof route.query.plan === 'string' ? aliases[route.query.plan] || route.query.plan : undefined);
const selectedPlan=computed(()=>canManage.value?plans.value.find(p=>p.code===routePlanCode.value):undefined);
watch(selectedPlan,plan=>{
  if(plan) {
    series.value=plan.series;
    selectCard(plan);
  }
});
const checkoutTerm=computed<ContractTerm>(() => selectedPlan.value?.code==='P0'?'TRIAL':parseTerm(route.query.term) ?? term.value);
const newTeamCheckout=computed(()=>selectedPlan.value?.series==='TEAM'&&agreement.value.workspaceSeries==='PERSONAL');
const downgrade=computed(()=>{
  const target=selectedPlan.value, current=agreement.value.current;
  return !!target&&target.code!=='P0'&&!!current&&target.series===current.sku.series&&target.rank<current.sku.rank;
});
const emptyRetention=():RetentionChoice=>({ accounts:[],members:[],spaces:[] });
const draftOptions=ref<RetentionOptions>(), draftRetention=ref<RetentionChoice>(emptyRetention());
const manageOpen=ref(false), manageOptions=ref<RetentionOptions>(), scheduledRetention=ref<RetentionChoice>(emptyRetention());
const manageOrder=ref<string>(), manageError=ref(''),manageBusy=ref<'load'|'save'|'cancel'>();
const planNotes: Record<string, {intro:string;title:string;description:string;points?:string}> = {
  P0:{intro:'7天体验投放经营流程',title:'先体验，再决定',description:'素材、策划与其他计费任务共享体验积分。',points:'一次性体验'},
  P1:{intro:'5个广告账户 · 个人经营投放',title:'适合持续开展投放经营',description:'日常更新素材，集中管理多个广告账户。',points:'积分基准'},
  P2:{intro:'10个广告账户 · 个人经营投放',title:'为持续投放经营而设计',description:'多个商品并行投放，持续测试创意。'},
  P3:{intro:'20个广告账户 · 个人经营投放',title:'适合高频开展投放经营',description:'高频更新素材，管理更多广告账户。'},
  E1:{intro:'3人协作 · 20个广告账户',title:'适合小团队分工',description:'团队共享积分，按成员授权分工。',points:'积分基准'},
  E2:{intro:'5人协作 · 50个广告账户',title:'适合多人多账户协作',description:'成员按角色分工，共同管理多条业务线。'},
  E3:{intro:'10人协作 · 100个广告账户',title:'适合规模化经营',description:'集中管理团队权限和广告账户。'},
};
const includedFeatures = ['素材生成与复刻', '投流组合推荐', '盯盘优化'];
function pointRatio(sku: ContractSku) {
  const baseline=visiblePlans.value.find(plan=>plan.code===(sku.series==='TEAM'?'E1':'P1'));
  return baseline?.monthlyPoints && sku.monthlyPoints>baseline.monthlyPoints
    ? (sku.monthlyPoints/baseline.monthlyPoints).toLocaleString('zh-CN',{minimumFractionDigits:1,maximumFractionDigits:1}) : '';
}
const purchaseQuestions = [
  {title:'积分不只用于生成视频？',answer:'生成、复刻及推荐、盯盘中的计费模型任务共用积分；无模型调用的普通查看不扣分。'},
  {title:'年付积分何时到账？',answer:'每服务月发放，当月有效，不一次发放全年积分。'},
  {title:'为什么增购不能替代套餐？',answer:'订阅提供持续经营服务与账户、成员容量；增购只补充积分。'},
  {title:'不再使用后如何退款？',answer:'已使用当月不作普通退订退款；未来未开始服务月按实付分摊退款，法定及平台未履约例外保留。'},
];
const billingQuestions = [
  ...purchaseQuestions,
  {title:'积分用完，小灵还会继续盯盘吗？',answer:'可用积分不足时，不会启动新的付费生成任务。盯盘和自动优化能力以当前套餐、服务状态和账户授权为准。'},
  {title:'包年提前取消，怎么结算？',answer:'包年一次支付，积分按服务月发放。普通取消时，未来未开始的服务月按实付金额分摊退款，不按标准月价倒扣。退款以原单核对结果为准。'},
  {title:'增购积分有有效期，停订后能用吗？',answer:'新增购积分自到账起有效 12 个月，停订期间有效期继续计算。恢复正式订阅后，可使用仍在有效期内的积分。'},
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
  const details=[seriesLabel(q.sku.series)+' · '+termLabel(q.term)];
  if(q.term==='MONTH' && q.sku.standardMonthFen && q.sku.monthFen<q.sku.standardMonthFen)
    details.push('首月优惠，续月标准价 '+money(q.sku.standardMonthFen/100)+'。');
  if(q.term==='YEAR')details.push('全年一次支付，积分逐月发放，不叠加首月优惠。');
  if(q.term==='TRIAL')details.push('体验为连续168小时，普通取消不退款，法定例外除外。');
  if(q.newTeamName)details.push(`付款后开通独立团队「${q.newTeamName}」，套餐与积分归新团队。`);
  else if(q.action==='UPGRADE')details.push(`即时升级补差，本月补发 ${q.bonusPoints.toLocaleString('zh-CN')} 积分。原周期不变。`);
  else if(q.action==='NEXT')details.push(`从 ${date(q.startsAt)} 起生效，当前合同不变。`);
  else details.push('付款开通后开始计期。');
  if(downgrade.value)details.push('生效前须完成保留名单内的容量调整，未完成则暂不启用下期权益。');
  return {key:q.id,quote:q,title:q.sku.name,payableFen:q.amountFen,details,createOrder:()=>checkoutContract(q)};
});
function money(value?:number){return value==null?'—':`¥${value.toLocaleString('zh-CN',{maximumFractionDigits:2})}`;}
function payMethod(raw?:string|null){
  const labels:Record<string,string>={ALIPAY:'支付宝',WECHAT:'微信支付',WX:'微信支付',MOCK:'演示支付',ADMIN:'后台调整'};
  return raw?labels[raw]??raw:'—';
}
function redirectTeam(p:ContractSku){return p.series==='TEAM'&&agreement.value.workspaceSeries==='PERSONAL'?agreement.value.ownedTeamId:null;}
function actionLabel(p:ContractSku){
  if(p.code==='P0')return trial.value?'当前体验中':canTrial.value?'购买7天体验':'暂不可购买';
  if (hasCurrentSubscription.value || p.series==='TEAM'&&workspaceSeries.value==='PERSONAL') return planAction(agreement.value,p,term.value,hasCurrentSubscription.value);
  return '选择'+shortPlanName(p);
}
async function reload(){
  loading.value=true;loadError.value='';
  try {
    const [s,p,c,o]=await Promise.all([getSubscription(),listContractSkus(),getContracts(),canManage.value?getPendingOrder():Promise.resolve(null)]);
    sub.value=s;
    if(!plans.value.length){
      series.value=p.find(sku=>sku.code===routePlanCode.value)?.series??c.workspaceSeries??c.current?.sku.series??'PERSONAL';
      term.value=parseTerm(route.query.term)??parseTerm(c.current?.term)??'MONTH';
    }
    if(!plans.value.length && !routePlanCode.value && route.query.recharge==='1' && canManage.value)rechargeOpen.value=true;
    plans.value=p;agreement.value=c;pendingOrder.value=o;
    void readOverview();
    topUpRate.value=undefined;
    if(canTopUp.value)void getRechargeCatalog().then(catalog=>{
      if(catalog.pending?.cancellationRequested)cancellingRecharge.value=catalog.pending.orderId;
      const first=catalog.options[0];
      if(first && first.points>0 && catalog.options.every(o=>o.points>0 && o.priceFen*first.points===first.priceFen*o.points))
        topUpRate.value=Number((first.priceFen/100/first.points).toFixed(6));
      if(catalog.options.length)topUpLine.value=catalog.options.map(item=>money(item.priceFen/100)+' / '+formatCount(item.points)+'积分').join('　·　');
    }).catch(()=>{ /* The cashier has a separate retry state. */ });
    await user.loadMe();
  } catch { loadError.value='订阅与账单加载失败，请重试'; }
  finally { loading.value=false; }
}
async function onPlan(p:ContractSku,cycle=term.value){
  selectCard(p);
  showCurrentDetails.value=false;
  error.value='';
  const team=redirectTeam(p);
  if(!team){
    teamName.value='';void router.push({query:{...route.query,plan:p.code,term:cycle},hash:route.hash});return;
  }
  switchingTeam.value=true;
  try {
    const session=await switchWorkspace(team);
    localStorage.setItem('lynx.token',session.token);
    window.location.assign('/subscription?term='+cycle);
  } catch(failure){ElMessage.error(requestFailure(failure).message);switchingTeam.value=false;}
}
let terminalCheckout=false;
function closeCheckout(){
  terminalCheckout=false;
  checkoutOrder.value=undefined;checkoutCancel.value=false;
  clearQuoteRoute();
}
function clearQuoteRoute(){
  if(route.query.plan)void router.replace({query:{...route.query,plan:undefined,term:undefined},hash:route.hash});
}
function openPending(cancel:boolean){
  if(!pendingOrder.value)return;
  checkoutCancel.value=cancel || !!pendingOrder.value.cancellationRequested;checkoutOrder.value=pendingOrder.value.orderId;
  clearQuoteRoute();
}
const cancellingRecharge=ref<string>();
function rememberOrder(order:OrderView){
  if(order.status!=='PENDING_PAY')return;
  if(order.type!=='POINT_RECHARGE')pendingOrder.value=order;
  else if(order.cancellationRequested)cancellingRecharge.value=order.orderId;
  if(order.cancellationRequested)billRefresh.value++;
}
useCancellationRefresh(()=>canManage.value && !checkoutOrder.value && !selectedPlan.value && pendingOrder.value?.cancellationRequested
  ? pendingOrder.value.orderId : undefined,orderTerminal);
useCancellationRefresh(()=>canManage.value && !rechargeOpen.value ? cancellingRecharge.value : undefined,orderTerminal);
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
  if(cancellingRecharge.value===order.orderId)cancellingRecharge.value=undefined;
  billRefresh.value++;
  if(order.type!=='POINT_RECHARGE'){
    terminalCheckout=!!(checkoutOrder.value||selectedPlan.value);
    try {
      plans.value=await listContractSkus();
      if(order.status==='CLOSED')agreement.value=await getContracts();
    } catch { loadError.value='套餐价格加载失败，请重试'; }
  }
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
  if(terminalCheckout&&plan)return;
  offer.value=undefined;draftOptions.value=undefined;quoting.value=false;error.value='';
  if(!plan||isNewTeam)return;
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
  if(!plan||!newTeamCheckout.value||!name||quoting.value)return;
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
onMounted(()=>{void reload();if(active.value==='points')void readUsage();});
onBeforeUnmount(()=>{teamQuoteRequest?.abort();usageRequest?.abort();});
</script>

<style scoped>
.subscription-page {
  container-type: inline-size;
  --sub-cta: var(--av4-brand);
  --sub-accent: var(--av4-brand);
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
  padding: 27px 28px;
  border: 1px solid var(--sub-line);
  border-radius: 17px;
  background: var(--sub-card);
  box-shadow: none;
}
.subscription-page > .acct-card + .acct-card { margin-top: 23px; }
.subscription-page :is(#subscription-plans, #subscription-benefits, #subscription-billing-rules, #subscription-bills) { scroll-margin-top: 82px; }
.subscription-page :is(button, a, summary, .subscription-table-wrap):focus-visible { outline: 2px solid rgb(var(--c-primary)); outline-offset: 3px; }
.subscription-page :is(.link-act, .obtn) { font-size: 13px; }
.subscription-page .obtn { border-color: var(--sub-card-line); }
.subscription-muted { color: var(--sub-muted); font-size: 12px; line-height: 1.6; }
.subscription-overview__strip { display: flex; align-items: stretch; gap: 0; min-height: 76px; }
.subscription-overview__identity { flex: 1.4; min-width: 0; }
.subscription-overview__identity > .subscription-muted { margin-top: 7px; }
@container (min-width: 921px) {
  .subscription-overview__strip { display: grid; grid-template-columns: 1.4fr 1fr .8fr auto; gap: 24px; align-items: center; }
  .subscription-overview__strip .subscription-overview__metric,
  .subscription-overview__strip .subscription-overview__actions { padding-inline: 25px 0; border-left: 1px solid var(--sub-line); }
  .subscription-overview__actions { max-width: 240px; }
  .subscription-overview__manage { width: 100%; justify-content: flex-end; margin-top: 4px; }
}
.subscription-mark {
  display: grid; place-items: center; flex: none; width: 46px; height: 46px;
  border: 1px solid var(--sub-card-line); border-radius: 13px; background: var(--sub-tint); color: var(--sub-accent);
}
.subscription-mark svg { width: 24px; height: 24px; }
.subscription-mark--small { width: 30px; height: 30px; border-radius: 8px; }
.subscription-mark--small svg { width: 17px; height: 17px; }
.subscription-overview__eyebrow, .subscription-overview__actions, .subscription-links { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; }
.subscription-overview__eyebrow h2, .subscription-overview__metric > p:first-child { color: var(--sub-muted); font-size: 12px; font-weight: 500; }
.subscription-overview__name { margin: 3px 0; font-size: 19px; font-weight: 700; line-height: 1.35; overflow-wrap: anywhere; }
.subscription-overview__name small, .subscription-overview__metric small { font-size: 12px; color: var(--sub-muted); font-weight: 400; }
.subscription-overview__metric { flex: 1; min-width: 0; padding-inline: clamp(12px,1.6cqi,22px); border-left: 1px solid var(--sub-line); }
.subscription-overview__metric strong { font-size: 29px; line-height: 1.42; font-weight: 750; letter-spacing: -.03em; font-variant-numeric: tabular-nums; }
.subscription-overview__actions { flex: none; justify-content: flex-end; align-content: center; gap: 9px; }
.subscription-overview__manage { display: inline-flex; align-items: center; gap: 2px; white-space: nowrap; }
.subscription-status, .subscription-pill {
  display: inline-flex; align-items: center; padding: 2px 7px; border-radius: 5px; white-space: nowrap;
  background: var(--sub-selected); color: var(--sub-accent); font-size: 10px; line-height: 1.5;
}
.subscription-status--active { background: var(--el-color-success-light-9); color: var(--el-color-success-dark-2); }
.subscription-current-details{--sub-muted:var(--el-text-color-secondary);display:flex;flex-wrap:wrap;align-items:center;gap:12px}
.subscription-current-details h3{font-size:18px;margin:0}
.subscription-current-details dl{width:100%}
.subscription-rules, .subscription-recharge { border-top: 1px solid var(--sub-line); margin-top: 14px; padding-top: 12px; }
.subscription-rules, .subscription-recharge { margin-top: 18px; padding-top: 14px; }
.subscription-current-details dl { display: flex; flex-wrap: wrap; gap: 10px 24px; }
.subscription-current-details dt { color: var(--sub-muted); font-size: 12px; }
.subscription-current-details dd { margin: 3px 0 0; font-size: 13px; }
.subscription-current-details > button { margin-top: 12px; }
.subscription-section__head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.subscription-section__head { margin-bottom: 23px; }
.subscription-section__head h2 { font-size: 19px; line-height: 1.65; }
.subscription-section__head p.subscription-muted { font-size: 13px; }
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
.subscription-switch :deep(.el-radio-button__inner) { border: 0; border-radius: 5px; min-width: 52px; padding: 8px 21px; background: transparent; color: var(--sub-muted); font-size: 13px; box-shadow: none !important; transition: none; }
.subscription-switch :deep(.el-radio-button.is-active .el-radio-button__inner) { background: var(--sub-cta); color: var(--el-color-white); }
.subscription-switch--series :deep(.el-radio-button__inner) { min-width: 102px; padding-block: 9px; font-size: 12px; }
.subscription-switch--series :deep(.el-radio-button.is-active .el-radio-button__inner) { background: var(--sub-card); color: var(--sub-text); font-weight: 600; }
.subscription-switch :deep(.el-radio-button__original-radio:focus-visible + .el-radio-button__inner) { outline: 2px solid var(--sub-accent); }
.subscription-catalog-hint { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 4px 14px; margin: 10px 0 31px; }
.subscription-catalog-hint__recommend { color: var(--sub-accent); }
.subscription-catalog { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 16px; }
.subscription-catalog--team { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.subscription-plan {
  box-sizing: border-box; position: relative; display: flex; flex-direction: column; min-width: 0; cursor: pointer;
  padding: 23px 20px 20px;
  border: 1px solid var(--sub-card-line); border-radius: 12px; background: var(--sub-card);
}
@media (hover:hover) {
  .subscription-plan:not(.subscription-plan--selected):hover {
    border-color: color-mix(in srgb, var(--sub-accent) 45%, var(--sub-card-line));
  }
}
.subscription-plan--selected {
  border-color: var(--sub-accent); box-shadow: inset 0 0 0 1px var(--sub-accent);
  background: linear-gradient(180deg,var(--sub-tint),var(--sub-card));
}
.subscription-plan__choice {
  margin: 0; width: 17px; height: 17px; cursor: pointer; accent-color: var(--sub-cta);
}
.subscription-plan__choice:focus-visible { outline: 2px solid var(--sub-accent); outline-offset: 3px; }
.subscription-plan__ribbon { position:absolute;inset-block-start:-10px;inset-inline-start:14px;background:var(--sub-accent);color:var(--el-color-white);border-radius:5px;padding:2px 9px;font-size:10px;font-weight:600;line-height:1.5; }
.subscription-plan__head { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 4px; }
.subscription-plan__head h3 { display: flex; align-items: center; gap: 7px; margin: 0; font-size: 18px; font-weight: 700; }
.subscription-plan__series { padding: 1px 4px; border-radius: 3px; color: var(--sub-muted); background: var(--sub-tint); font-size: 9px; white-space: nowrap; }
.subscription-plan__note { margin-top: 8px; min-height: 40px; }
.subscription-plan__price { margin-top: 21px; }
.subscription-plan__price-line { display: flex; align-items: baseline; flex-wrap: wrap; gap: 2px 4px; min-height: 49px; line-height: 1.4; }
.subscription-plan__price strong { font-size: 33px; font-weight: 650; letter-spacing: -.045em; font-variant-numeric: tabular-nums; white-space: nowrap; }
.subscription-plan__price small, .subscription-plan__points small, .subscription-plan__limits small { color: var(--sub-muted); font-size: 10px; font-weight: 400; white-space: nowrap; }
.subscription-plan__renewal, .subscription-plan__payment { font-size: 11px; line-height: 1.9; }
.subscription-plan__renewal { margin-top: 8px; }
.subscription-plan__payment { margin: 0 0 16px; }
.subscription-button {
  display: inline-flex; align-items: center; justify-content: center; gap: 5px; text-align: center;
  min-height: 34px; padding: 6px 11px; border: 1px solid var(--sub-line); border-radius: 7px;
  background: var(--el-bg-color); color: var(--sub-text); font-size: 13px; font-weight: 600;
}
.subscription-button:not(:disabled):hover { border-color: rgb(var(--c-primary)); color: var(--sub-accent); }
.subscription-button--primary { border-color: var(--sub-cta); background: var(--sub-cta); color: var(--el-color-white); }
.subscription-button--primary:not(:disabled):hover { background: rgb(var(--c-primary-hover)); color: var(--el-color-white); }
.subscription-button:disabled { opacity: .55; cursor: not-allowed; }
.subscription-plan__action { width: 100%; min-height: 40px; font-size: 13px; }
.subscription-plan__benefits { margin-top: 24px; padding-top: 21px; border-top: 1px dashed var(--sub-line); }
.subscription-plan__points strong { font-size: 26px; font-weight: 750; line-height: 1.2; letter-spacing: -.035em; }
.subscription-plan__points { display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:3px 5px; }
.subscription-pill--ratio { gap: 3px; padding: 2px 6px; font-size: 9px; }
.subscription-pill--ratio b { font-size: 15px; letter-spacing: -.045em; }
.subscription-plan__points-tag { font-size: 9px; color: var(--sub-muted); }
.subscription-plan__points-note { margin-top: 5px; font-size: 10px; }
.subscription-plan__scenario { margin-top:auto; min-height: 70px; padding: 11px 10px; border-radius: 7px; background:var(--sub-tint); color:var(--sub-muted); font-size: 10px; line-height: 1.6; }
.subscription-plan__scenario strong { color: var(--sub-accent); font-size: 11px; font-weight: 600; }
.subscription-plan__scenario p { margin-top: 4px; }
.subscription-plan--selected .subscription-plan__scenario { background: var(--sub-selected); }
.subscription-plan__fineprint { margin-top: 10px; color: var(--sub-muted); font-size: 9px; }
.subscription-plan__limits { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); margin: 24px 0 0; }
.subscription-plan__limits > div { display: flex; flex-direction: column-reverse; }
.subscription-plan__limits > div + div { padding-left: 12px; border-left: 1px solid var(--sub-line); }
.subscription-plan__limits dt { font-size: 10px; color: var(--sub-muted); }
.subscription-plan__limits dd { margin: 0; font-size: 19px; font-weight: 700; color: color-mix(in srgb,var(--sub-accent) 53%,var(--sub-text)); }
.subscription-plan__features { display: grid; gap: 4px; margin: 16px 0 14px; color: var(--sub-muted); font-size: 12px; line-height: 1.7; }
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
.subscription-table { width: 100%; min-width: 680px; border-collapse: collapse; table-layout: fixed; font-size: 12px; color: var(--sub-muted); }
.subscription-table :is(th, td) { padding: 15px; text-align: center; }
.subscription-table thead { background: var(--sub-tint); }
.subscription-table tbody tr { border-bottom: 1px solid var(--sub-line); }
.subscription-table th:first-child { width: 25%; text-align: left; }
.subscription-table tbody th { font-weight: 400; }
.subscription-table thead .subscription-table__current { color: var(--sub-accent); }
.subscription-table tbody tr:last-child { border-bottom: 0; }
.subscription-footnote { margin-top: 20px; background: var(--sub-tint); border-radius: 9px; padding: 13px 16px; }
.subscription-faq { font-size: 14px; }
.subscription-faq p { margin-top: 8px; line-height: 1.65; }
.finance-entry { margin: 23px 6px 0; display: flex; flex-wrap: wrap; justify-content: space-between; gap: 12px; }
.subscription-plan__price del { color: var(--sub-muted); font-size: 10px; white-space: nowrap; }
.billing-rules { display:grid; gap:12px; }.billing-rules dt{font-weight:600}.billing-rules dd{margin:4px 0 0;color:var(--av4-muted);font-size:13px}
@media (max-width: 1450px) {
  .subscription-plan { padding-inline: 15px; }
  .subscription-plan__price strong { font-size: 29px; }
  .subscription-plan__points strong { font-size: 23px; }
  .subscription-overview__strip { gap: 16px; }
  .subscription-overview__strip :is(.subscription-overview__metric, .subscription-overview__actions) { padding-left: 18px; }
  .subscription-overview__actions { max-width: 210px; }
}
@container (max-width: 920px) {
  .subscription-overview__strip { flex-wrap: wrap; }
  .subscription-overview__identity { flex-basis: 31%; }
  .subscription-overview__strip .subscription-overview__actions { max-width: none; padding-left: 0; flex: 0 0 100%; justify-content: flex-start; margin-top: 12px; }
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
  .subscription-page > .acct-card { padding: 18px 16px; }
  .subscription-overview__strip .subscription-overview__metric { padding-left: 0; }
  .subscription-switch :deep(.el-radio-button__inner) { padding-inline: 12px; }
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
.billing-tabs,.usage-summary,.usage-summary>div,.billing-tip{display:flex;align-items:center;flex-wrap:wrap;gap:14px}
.billing-tabs{margin-bottom:24px;border-bottom:1px solid var(--sub-line);gap:clamp(12px,4cqi,28px)}
.billing-tabs button{border-bottom:3px solid transparent;font-weight:600;padding:0 0 14px;font-size:clamp(13px,4cqi,15px)}
.billing-tabs button[aria-current],.balance-number{color:var(--sub-accent);border-color:currentColor}
.billing-tip{margin-top:18px;background:var(--av4-soft);padding:12px 16px;border-radius:10px;font-size:13px}
.billing-tip svg{width:16px;height:16px;color:var(--sub-accent)}
.subscription-page > .usage-summary { gap: 10px 22px; padding: 20px 25px; margin-bottom: 20px; }
.usage-summary > div { gap: 9px; color: var(--sub-muted); font-size: 12px; align-items: baseline; }
.usage-summary > div + div:not(.usage-links) { border-left: 1px solid var(--sub-line); padding-left: 20px; }
.usage-summary .usage-links { margin-left: auto; flex-direction: column; text-align: right; gap: 4px; }
.usage-summary strong:not(.balance-number) { color: var(--sub-text); }
.usage-summary strong::after { content:' 积分'; font-size: 12px; font-weight: 400; color: var(--sub-muted); }
@container (max-width: 720px) {
  .usage-summary > div + div:not(.usage-links) { padding-left: 0; border: 0; }
  .usage-summary .usage-links { flex-direction: row; margin-left: 0; gap: 12px; }
}
.usage-summary strong { font-size: 26px; }
@media (max-width:720px) {
  .subscription-page > .acct-card { padding:21px 16px; }
  .subscription-section__head h2 { font-size:17px; }
  .subscription-overview__strip { display:grid; grid-template-columns:minmax(0,1fr); }
  .subscription-overview__strip .subscription-overview__metric { padding:8px 0; border:none; }
  .subscription-selectors { display:flex; flex-direction:column; align-items:center; gap:16px; }
  .subscription-catalog,.subscription-catalog--team { grid-template-columns:minmax(0,1fr); gap:25px; }
  .subscription-plan { padding:22px; }
  .billing-tip { flex-wrap:nowrap; align-items:start; gap:8px; }
  .billing-tip svg { flex:none; }
  .subscription-page .usage-summary { padding:16px; }
}
.subscription-plan__limits dt, .subscription-plan__price small { font-size: 11px; }
.subscription-plan__price strong::first-letter { font-size: 21px; }
.subscription-plan__points-note { font-size: 11px; }
</style>
