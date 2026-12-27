<template>
  <div v-loading="loading" class="monitor-details">
    <header>
      <div class="heading">
        <h2>盯盘优化详情</h2>
        <span class="badge" :class="focus?.monitoring ? 'success' : state.tone">● {{ focus?.monitoring ? '盯盘中' : state.label }}</span>
        <small v-if="data" class="started-at">
          <time v-if="data.firstEnabledAt" :datetime="data.firstEnabledAt">首次开启 {{ checkTime(data.firstEnabledAt) }} · </time>
          更新于 {{ checkTime(data.generatedAt) }}
        </small>
        <button class="close" aria-label="关闭盯盘详情" @click="emit('close')">×</button>
      </div>
      <div class="plan" :class="{ 'plan-recovery': recoveryBlocked }">
        <div><RouterLink v-if="dataLink" :title="planName" class="plan-name-link" :to="dataLink" target="_blank" rel="noopener">{{ planName }} ↗</RouterLink><strong v-else>{{ planName }}</strong><small>{{ data?.accountName || account?.accountName || data?.view.accountId || '—' }}<template v-if="plan?.qcPlanId || data?.view.result?.plan_id"> · 计划ID：{{ plan?.qcPlanId || data?.view.result?.plan_id }}</template></small></div>
        <div class="plan-links">
          <span class="badge" :class="verifiedDelivery === 'DELIVERING' ? 'success' : 'muted'">广告：{{ planEnded ? planDisplay.label : verifiedDelivery ? monitoringPlanLabel(planDisplay, data?.view.result) : '状态待核实' }}</span>
          <RouterLink v-if="dataLink" :to="dataLink" target="_blank" rel="noopener">查看投放数据 ↗</RouterLink>
        </div>
      </div>
      <div v-if="transferReview" class="transfer-guide" role="status"><span>投放方式变更，经营规则待核对，旧授权已冻结。{{ basicChecked ? '基础检查继续。' : '基础检查以实际可用数据为准。' }}</span><button type="button" @click="tab = 'current'">查看待办 ›</button></div>
      <div v-if="focus && (focus.description || limits.length)" class="focus" role="status">
        <div class="focus-title"><el-icon><InfoFilled /></el-icon>{{ focus.headline }}</div>
        <p v-if="focus.description">{{ focus.description }}</p>
        <div v-if="limits.length" class="limit"><el-icon><Warning /></el-icon>{{ limits[0] }}
          <button v-if="!detail" class="text-link" @click="openDetail('limits')">{{ limits.length > 1 ? '查看全部（' + limits.length + '）' : '查看受限说明' }}</button>
        </div>
      </div>
      <nav aria-label="盯盘详情"><button :class="{ active: tab === 'overview' }" :aria-pressed="tab==='overview'" @click="tab = 'overview'">盯盘成效</button><button :class="{ active: tab === 'current' }" :aria-pressed="tab==='current'" @click="tab = 'current'">当前处理<template v-if="data">（{{ todoUnavailable ? '—' : todoCount }}）</template></button><button :class="{ active: tab === 'history' }" :aria-pressed="tab==='history'" @click="tab = 'history'">工作记录</button></nav>
    </header>
    <main ref="scrollArea">
      <el-alert v-if="error && !recoveryBlocked" :title="error" type="error" :closable="false" show-icon /><el-button v-if="error && !recoveryBlocked" link type="primary" @click="load">重试</el-button>
      <small v-if="failedAt">上次成功获取：{{ checkTime(failedAt) }}。当前规则暂无法读取。</small>
      <div v-if="data?.operations?.disabledReason" class="summary">{{ data.operations.disabledReason }}</div>
      <template v-if="data && focus">
        <div v-if="data.unreadable?.length" class="status-notice warning" role="status">
          {{ data.unreadable.join('、') }}暂无法读取
          <small v-if="lastReliable">上次完整读取 {{ checkTime(lastReliable) }}</small>
          <button class="text-link" @click="load">重试</button>
        </div>
        <template v-if="detail">
          <div class="section-heading">
            <h3>{{ detailTitles[detail] }}</h3>
            <button class="text-link" @click="back">‹ 返回</button>
          </div>
          <section v-if="detail === 'limits'">
            <p v-for="item in limits" :key="item">{{ item }}</p>
            <small>最近检查 {{ time(data.view.lastCheck) }} · 最近成功 {{ time(data.view.lastSuccess) }}</small>
          </section>
          <section v-else-if="detail === 'duration'">
            <p>投放中，连续核实当日消耗就计时，无需等 ROI 数据齐全。暂停、检查中断或间隔超过 90 秒不计时。</p>
            <p>完整评估只统计消耗、成交和增长判断所需数据都齐全的时段，已包含在盯盘时长内。</p>
            <div v-for="day in data.durationDays" :key="day.day" class="state-row">
              <strong>{{ day.day }}</strong>
              <span>盯盘 {{ monitoringDuration(day.monitoredSeconds ?? day.seconds) }} · 其中完整评估 {{ monitoringDuration(day.seconds) }}</span>
              <span v-if="day.lastObservedAt">最后观测 {{ checkTime(day.lastObservedAt) }}</span>
            </div>
            <p v-if="!data.durationDays?.length">暂无已核实的时长记录。</p>
          </section>
          <section v-else-if="detail === 'checks'">
            <p>{{ today ? '今日' : '近7天' }}已核实 {{ data.recentChecks?.count ?? '—' }} 次计划检查，未确认的检查不计入。</p>
            <PlanMonitoringCoverage :checks="data.coverage || []" />
            <p v-if="data.view.policy.rules">当前检查：提醒 {{ money(data.view.policy.rules.spendReminder) }} · 保护 {{ money(data.view.policy.rules.spendProtection) }} · 目标净成交ROI ≥ {{ number(data.view.policy.rules.roiFloor) }}</p>
            <p>成交与退款以平台实际回传为准，读取成功不代表已完成回传。</p>
            <button type="button" class="text-link" @click="showHistory('PATROL')">查看巡检记录 ›</button>
          </section>
          <small v-else>{{ today ? '今日' : '自开启以来' }} · 截至 {{ time(data.generatedAt) }}</small>
        </template>
        <div v-if="!detail && tab !== 'overview'" class="stats-strip">
          <span><el-icon><Clock /></el-icon>盯盘时长 <b>{{ monitoringDuration(data.monitoredSeconds ?? data.effectiveSeconds) }}</b></span>
          <span><el-icon><Document /></el-icon>优化点 <b>{{ data.summary?.found ?? '—' }} 项</b></span>
          <span><el-icon><CircleCheck /></el-icon>已完成 <b>{{ data.summary?.completed ?? '—' }} 项</b></span>
          <button type="button" @click="tab = 'overview'">查看成效 ›</button>
        </div>
        <template v-if="!detail && tab === 'overview'">
          <template v-if="paused">
            <div v-if="!recoveryBlocked && planDisplay.group === 'DELIVERING'" class="status-notice warning">广告仍在投放，消耗保护当前不生效。</div>
            <div v-if="data.pause?.pausedAt" class="summary">暂停时间 {{ time(data.pause.pausedAt) }}</div>
          </template>
          <div class="section-heading">
            <h3>{{ paused ? (data.pause?.snapshot ? '暂停前累计成效' : '累计盯盘成效') : '盯盘工作与成效' }}</h3>
            <div class="range"><button :class="{ active: !today }" @click="today = false">自开启以来</button><button :class="{ active: today }" @click="today = true">今日</button></div>
          </div>
          <div class="metrics"><article><el-icon><Clock /></el-icon><small>{{ today ? '今日' : '累计' }}盯盘时长</small><strong>{{ monitoringDuration(data.monitoredSeconds ?? data.effectiveSeconds) }}</strong><button class="text-link" @click="openDetail('duration')">查看时长 ›</button></article><article><el-icon><Document /></el-icon><small>发现优化点</small><strong>{{ data.summary?.found ?? '—' }}<em>项</em></strong><button v-if="data.summary?.found" type="button" class="text-link" @click="openDetail('FOUND')">查看事件 ›</button></article><article><el-icon><CircleCheck /></el-icon><small>已完成处理</small><strong>{{ data.summary?.completed ?? '—' }}<em>项</em></strong><button v-if="data.summary?.completed" type="button" class="text-link" @click="openDetail('COMPLETED')">查看已核实 ›</button></article></div>
          <small>{{ today ? '今日' : '历史累计' }}时长<template v-if="focus.frozenDuration">；{{ focus.paused ? '广告已暂停，时长保留，恢复投放后继续累计' : `当前${state.label === '盯盘中' ? '部分检查受限' : state.label}，暂不增加` }}</template>。巡检不计入优化成果。统计截至 {{ checkTime(data.generatedAt) }}。</small>
          <section class="work-evidence">
            <div class="section-heading">
              <h3>{{ focus.active ? '小灵当前在盯什么' : '分项检查状态' }}</h3>
              <button v-if="rows.length" type="button" class="text-link" @click="openDetail('checks')">查看检查详情 ›</button>
            </div>
            <div v-if="rows.length" class="checks">
              <div v-for="row in rows" :key="row.name">
                <strong>{{ row.name }}</strong><span class="badge" :class="row.tone">{{ row.label }}</span><span>{{ row.result }}</span>
              </div>
            </div>
            <p v-else>暂无可核实的分项检查记录。</p>
          </section>
          <template v-if="paused">
            <section v-if="data.pending.length || followingReviews">
              <h3>暂停后仍在跟进</h3>
              <div v-if="data.pending.length" class="state-row"><strong>已提交操作的结果核实</strong><span>{{ data.pending.length }}项待核实</span></div>
              <div v-if="followingReviews" class="state-row"><strong>历史任务效果复评</strong><span>继续跟进</span></div>
              <button class="panel-link" @click="tab = 'current'">查看当前处理 ›</button>
            </section>
            <section v-if="!recoveryBlocked && runningTasks.length">
              <h3>进行中的独立调控任务</h3>
              <div v-for="task in runningTasks" :key="`${task.kind}:${task.id}`" class="state-row">
                <strong>{{ task.name || task.kind }}</strong>
                <el-button link type="primary" @click="emit('data', 'controls')">查看任务 ›</el-button>
              </div>
            </section>
            <small v-if="data.pause?.snapshot?.dailySpend != null">
              暂停前最近记录的当日消耗 {{ money(data.pause.snapshot.dailySpend) }}
              <template v-if="data.pause.snapshot.dataAt"> · 数据截至 {{ time(data.pause.snapshot.dataAt) }}</template>
            </small>
          </template>
          <template v-else>
            <div class="pair">
              <section><h3>消耗保护</h3><strong class="large">{{ data.summary?.protectedCount ?? '—' }}<em>次</em></strong>
                <button v-if="data.summary?.protectedCount" class="text-link" @click="openDetail('PROTECTION')">查看已核实的保护暂停 ›</button>
                <p v-else-if="data.summary">所选时段暂无已核实的保护暂停</p>
              </section>
              <section><h3>优化后表现</h3>
                <p v-if="latestEffect">净成交ROI {{ number(latestEffect.before_roi) }} → {{ number(latestEffect.after_roi) }}</p>
                <p v-else>{{ data.unreadable?.includes('优化后表现') ? '复评数据暂不可用' : followingReviews ? '优化后效果观察中' : data.reviews?.length ? data.reviews[0]?.result?.reason || '缺少可比较的投放数据' : '暂无可复评的优化动作' }}</p>
                <small v-if="latestEffect">结果变化不等于全部由小灵带来。</small>
                <button v-if="data.reviews?.length" class="text-link" @click="tab = 'current'">查看复评依据 ›</button>
              </section>
            </div>
            <button v-if="todoCount" class="panel-link" @click="tab = 'current'">{{ todoCount }} 项需要您处理 ›</button>
          </template>
        </template>
        <PlanOptimizationAuthorizationRecovery v-else-if="!detail && tab === 'current' && recoveryBlocked"
          :authorization-url="authorizationUrl" :can-check="canCheckRecovery" :checking="canCheckRecovery && (recoveryChecking || tasksLoading)"
          :error="recoveryError" @authorize="openAuthorization" @check="checkRecovery" />
        <template v-else-if="!detail && tab === 'current'">
          <section v-if="!planEnded && !transferInactive" class="work-box">
            <h3>需要您处理 <span>{{ todoUnavailable ? '—' : todoCount }} 项</span></h3>
            <p v-if="todoUnavailable">待办信息暂不完整，请重试。</p>
            <div v-else-if="!todoCount" class="zero-todo">
              <el-icon><Check /></el-icon>
              <strong>{{ data.operations?.manage ? '当前无需处理' : '当前为只读访问' }}</strong>
              <p>{{ focus.paused ? '广告已暂停，拾个向不会自动恢复广告。' : focus.waiting ? '计划尚未投放，拾个向不会自动启动广告。' : data.pending.length ? '已提交操作正在核实，无需重复提交。' : '暂无需要您确认的操作。' }}</p>
              <RouterLink v-if="focus.waiting && plan?.canEdit && data.operations?.manage" class="settings-link" :to="{path: '/campaigns/' + planId + '/edit', query: {step:'2'}}">查看投放设置 ↗</RouterLink>
            </div>
            <ul v-else class="todos">
              <li v-for="item in todos" :key="item.id">
                <strong>{{ item.label }}</strong> · {{ planName }}
                <small>{{ todoEvidence(item.id) }}</small>
                <button v-if="item.id === 'rules' && data.operations?.configure" class="text-link" @click="emit('edit')">核对规则 ›</button>
                <button v-else-if="item.id === 'authorization'" class="text-link" @click="router.push(authorizationUrl)">前往授权 ›</button>
                <button v-else class="text-link" @click="locateAction(item.id)">查看处理依据 ›</button>
              </li>
            </ul>
          </section>
          <section v-if="transferReview" class="transfer-todo">
            <h3>待你处理 · 核对变更后的盯盘规则</h3>
            <p v-if="data.transferReview">{{ time(data.transferReview.changedAt) }} · {{ modeLabel(data.transferReview.sourceMode) }} → {{ modeLabel(data.transferReview.targetMode) }}。</p>
            <p v-else>请按当前投放方式（{{ modeLabel(data.view.bidType) }}）核对；未记录原投放方式。</p>
            <p>旧自动保护暂不执行；核对不会恢复广告{{ paused ? '，也不会解除原盯盘暂停' : '' }}。</p>
            <div class="actions"><el-button v-if="data.operations?.configure" :disabled="state.label === '服务已停止'" size="small" type="primary" @click="emit('edit')">{{ paused ? '核对规则并保存' : '核对规则并继续' }}</el-button><button type="button" class="text-link" @click="showHistory('RULES')">查看变更记录 ›</button></div>
          </section>
          <section v-if="transferReview && data.coverage?.length"><h3>{{ basicChecked ? '小灵仍在做基础检查' : '基础检查状态' }}</h3><PlanMonitoringCoverage :checks="data.coverage.slice(0, 3)" /></section>
          <template v-if="restartAt">
            <div class="status-notice success restart-notice" role="status">
              <strong>✓ 盯盘优化已恢复 · {{ restartTime(restartAt) }}</strong>
              <small>{{ data.view.result?.complete && !data.pending.length ? '已按最新数据重新开始判断。' : '正在核对最新投放数据和待确认结果。' }}</small>
            </div>
            <section>
              <h3>当前运行情况</h3>
              <div class="state-row"><strong>目标ROI保护</strong><span>根据最新可用数据继续判断</span></div>
              <div class="state-row">
                <strong>消耗保护</strong>
                <span>{{ money(data.view.result?.daily_spend) }} / {{ money(data.view.policy.rules?.spendProtection) }}
                  <span class="badge" :class="data.view.result?.complete && !data.pending.length ? 'success' : 'muted'">{{ data.pending.length ? '核实中' : data.view.result?.complete ? '生效中' : '等待数据' }}</span>
                </span>
              </div>
              <div class="state-row"><strong>增长机会洞察</strong><span>重新评估，新增投入仍逐次确认</span></div>
            </section>
            <div class="status-notice restart-usage">
              <strong>消耗与额度继续累计</strong>
              <small>暂停期间不计入盯盘时长，当天已发生的消耗和已用追加额度继续累计。</small>
            </div>
            <section><h3>旧建议已失效，不补执行</h3><small>根据恢复后的数据重新生成建议。</small></section>
            <section>
              <h3>{{ data.view.result?.actual_net_roi == null ? '正在重新分析' : '最新分析' }}</h3>
              <div class="state-row"><strong>最新成交数据</strong><span>{{ data.view.result?.actual_net_roi == null ? '等待有效成交数据' : `成熟窗口净成交ROI ${number(data.view.result.actual_net_roi)}` }}</span></div>
              <div class="state-row"><strong>新的增长建议</strong><span>{{ growth.length ? `${growth.length}项待核对` : '暂无可执行建议' }}</span></div>
            </section>
            <section v-if="data.pending.length || followingReviews"><h3>仍在跟进</h3><small>继续核实已提交的操作和复评历史任务。已核实的结果才计入成效。</small></section>
          </template>
          <section v-if="state.label === '授权失效'"><h3>请重新授权，恢复检查能力</h3><p>无法获取新的投放状态，也不能确认广告已停止消耗。</p><el-button type="primary" @click="router.push('/accounts')">前往账户管理</el-button><div class="summary">最近成功检查：{{ time(data.view.lastSuccess) }}<br>最近可见消耗：{{ money(data.view.result?.daily_spend) }}（历史数据）</div></section>
          <section v-if="data.pending.length"><h3>小灵正在核对操作结果</h3><article v-for="event in data.pending" :key="event.id" :data-event="event.id" class="verification"><strong>{{ event.title }}</strong><span class="badge warning">{{ event.status === 'UNKNOWN' ? '结果待人工核查' : '核实中' }}</span><p>{{ event.error || '已提交请求，平台状态回读尚未确认。' }}</p><div class="steps"><span>{{ event.proposal?.kind === 'PAUSE' ? '暂停条件核对' : '方案核对' }}</span><span>{{ event.dispatchedAt ? '请求已提交' : '核对提交状态' }}</span><span>平台结果核实中</span></div><small>{{ checkTime(event.dispatchedAt || event.createdAt) }} · 结果未明前不会重复提交。独立调控任务另行核对。</small><el-button v-if="data.operations?.manage" link type="primary" :loading="checking === event.id" @click="recheck(event)">查看最新状态</el-button></article></section>
          <section v-if="!planEnded && !transferInactive" class="work-box">
            <h3>{{ focus.active ? '小灵正在跟进' : '检查与核实状态' }}</h3>
            <small>{{ planName }} · 最近检查 {{ checkTime(data.view.lastCheck) }}</small>
            <div v-if="focus.follow" class="follow-row"><el-icon><Setting /></el-icon><strong>基础检查</strong><span>{{ focus.follow }}</span></div>
            <div class="follow-row"><el-icon><Files /></el-icon><strong>操作核实</strong><span>{{ data.unreadable?.includes('操作核实') ? '核实状态暂不可用' : data.pending.length ? data.pending.length + ' 项已提交操作待核实，不会重复提交' : '暂无待核实的已提交操作' }}</span></div>
            <div v-if="followingReviews" class="follow-row"><el-icon><DataAnalysis /></el-icon><strong>效果复评</strong><span>跟进历史任务，等待可比较的投放数据</span></div>
          </section>
          <section v-if="focus.conditions.length" class="work-box">
            <h3>等待条件满足</h3>
            <small>{{ planName }} · 更新于 {{ checkTime(data.generatedAt) }}</small>
            <div v-for="item in focus.conditions" :key="item.title" class="follow-row">
              <el-icon><component :is="item.title.startsWith('广告') ? VideoPlay : item.title.includes('消耗') ? Histogram : Coin" /></el-icon>
              <strong>{{ item.title }}</strong><span>{{ item.description }}</span>
            </div>
            <small>等待事项不计入需要您处理的数量。</small>
          </section>
          <section v-if="tasks.length || taskError"><h3>{{ planDisplay.group === 'PAUSED' ? '独立任务仍有风险需要核对' : '独立调控任务' }}</h3><p v-if="taskError">{{ taskError }}</p><article v-for="task in tasks" :key="`${task.kind}:${task.id}`" class="task"><strong>{{ task.name || task.kind }} · {{ task.id }}</strong><span class="badge warning">{{ task.task_status === 'PROCESSING' ? '仍在运行' : '状态需核对' }}</span><div class="summary">任务预算 {{ money(task.budget) }} · 已消耗 {{ money(task.metrics?.cost) }}</div><button class="panel-link" @click="emit('data', 'controls')">查看任务并确认处理 ›</button></article><small>本计划的自动暂停授权不包含独立任务终止；计划整体报表中的消耗不再与任务消耗相加。</small></section>
          <template v-if="canShowCurrent">
            <div v-if="!restartAt" class="metrics current-metrics"><article><small>今日消耗</small><strong>{{ money(data.view.result?.daily_spend) }}</strong></article><article><small>成熟窗口净成交ROI</small><strong>{{ number(data.view.result?.actual_net_roi) }}</strong></article><article><small>最近检查</small><strong>{{ time(data.view.lastCheck, true) }}</strong></article></div>
            <section v-if="watching"><h3>{{ watching.title }}</h3><p>{{ watching.evidence }}</p></section>
            <h3 v-if="risks.length">先看原因，再决定怎样调整</h3>
            <section v-for="(item, index) in risks" :key="index" :data-event="eventFor(item)?.id" class="risk"><h3>{{ item.title }}</h3><p>{{ item.evidence }}</p><template v-if="item.type === 'ROI_PROTECTION'"><div class="metrics"><article><small>成熟窗口ROI</small><strong>{{ number(data.view.result?.actual_net_roi) }}</strong></article><article><small>你的要求</small><strong>{{ number(data.view.policy.rules?.roiFloor) }}</strong></article><article><small>窗口消耗</small><strong>{{ money(data.view.result?.mature_spend) }}</strong></article></div><div v-if="data.view.result?.roi_windows?.length" class="windows"><div v-for="window in data.view.result.roi_windows" :key="window.window_end"><small>{{ time(window.window_start, true) }}—{{ time(window.window_end, true) }}</small><strong>ROI {{ windowRoi(window) }}</strong></div></div><p>根据真实的连续完整小时与成交回补判断；原因仍需结合商品、素材和流量数据核对。</p></template><div v-if="data.operations?.decide" class="actions"><el-button v-if="item.action && eventFor(item)?.status === 'RECOMMENDED'" type="primary" :loading="deciding === eventFor(item)?.id" @click="preview(item)">查看并确认{{ item.action.kind === 'PAUSE' ? '暂停' : '预算调整' }}</el-button><el-button v-else type="primary" :loading="!!deciding" @click="handoff(item)">{{ item.workflow === 'materials' ? '调整对应素材' : '核对计划并处理' }}</el-button></div></section>
            <section v-if="growth.length"><h3>增长机会</h3><article v-for="(item, index) in growth" :key="index" :data-event="eventFor(item)?.id"><strong>{{ item.title }}</strong><p>{{ item.evidence }}</p><div class="summary">单次建议上限 {{ money(data.view.policy.rules?.maxAddition) }} · 每日累计建议上限 {{ money(data.view.policy.rules?.dailyAddition) }}</div><el-button v-if="data.operations?.decide" type="primary" :loading="!!deciding" @click="item.action ? preview(item) : handoff(item)">{{ item.action ? '查看预算调整方案' : '查看素材调整方案' }}</el-button></article></section>
          </template>
          <section v-else-if="!transferReview && !restartAt && !paused && !planEnded && state.label !== '授权失效' && planDisplay.group !== 'PAUSED' && !data.pending.length"><h3>仅暂停受影响的判断</h3><p>{{ data.view.error || '等待最新可用数据；历史数值不能代表当前投放状态。' }}</p><el-button @click="load">刷新状态</el-button></section>
          <section v-if="completed.length" class="verified-actions" tabindex="-1" aria-label="已完成的处理过程"><h3>已完成的处理过程</h3>
            <div v-for="event in completed" :key="event.id" class="completed-row action-proof">
              <strong>{{ event.title }} <span class="badge success">已核实</span></strong>
              <small>发现 {{ time(event.createdAt) }}<template v-if="event.dispatchedAt"> · 提交 {{ time(event.dispatchedAt, true) }}</template> · 平台结果核实 {{ time(event.finishedAt, true) }}</small>
              <p v-if="event.evidence">{{ event.evidence }}</p>
            </div>
          </section>
          <PlanOptimizationReviews :reviews="data.reviews || []" />
        </template>
        <template v-else-if="metric || !detail">
          <div v-if="!metric" class="history-filters"><button v-for="item in categories" :key="item.value" :class="{ active: category === item.value }" :aria-pressed="category === item.value" @click="category = item.value">{{ item.label }}</button><el-select v-model="days" aria-label="工作记录时间范围"><el-option :value="7" label="最近7天" /><el-option :value="30" label="最近30天" /><el-option :value="180" label="最近180天" /></el-select></div>
          <div class="work-timeline" :aria-busy="refreshing">
            <div v-for="group in historyGroups" :key="group.day">
              <h3>{{ group.label }}</h3>
              <ol>
                <li v-for="{ event, title, tag, description, subtitle } in group.records" :key="event.id">
                  <div class="work-heading">
                    <time :datetime="timelineTime(event)">{{ time(timelineTime(event), true) }}<template v-if="event.kind === 'PATROL' && event.finishedAt && time(event.createdAt,true) !== time(event.finishedAt,true)">–{{ time(event.finishedAt, true) }}</template></time>
                    <strong>{{ title }}</strong>
                    <span v-if="tag" class="badge" :class="tag === '发现异常' ? 'warning' : 'muted'">{{ tag }}</span>
                  </div>
                  <p v-if="description">{{ description }}</p>
                  <details>
                    <summary><span v-if="subtitle">{{ subtitle }}</span><span class="work-detail-link">查看详情</span></summary>
                    <div class="work-detail">
                      <p v-if="event.error && event.error !== description">{{ event.error }}</p>
                      <p v-if="event.report?.rules">{{ ruleChangeText(event) }}</p>
                      <p v-if="event.kind === 'RULES_CHANGE' && event.report?.rules && isSave(event)">
                        保存于 {{ time(event.createdAt) }} · {{ event.report.enabled ? '配置生效于 ' + time(event.createdAt) : '当时未生效' }} · {{ event.report.operator || '未记录操作者' }}
                      </p>
                      <p v-if="event.proposal">方案：{{ event.proposal.kind === 'PAUSE' ? '暂停主计划' : event.title }}
                        <template v-if="event.proposal.expected != null"> · {{ event.proposal.expected }} → {{ event.proposal.target }}</template>
                      </p>
                      <p v-if="event.report?.confirmed_at">逐次确认 {{ time(event.report.confirmed_at) }}</p>
                      <p v-if="event.report?.activated_revision">启用规则 V{{ event.report.activated_revision }} · 保存于 {{ time(event.report.saved_at) }} · 生效于 {{ time(event.createdAt) }}</p>
                      <p v-if="event.proposal && event.report?.complete && event.report.daily_spend != null">
                        当时消耗 {{ money(event.report.daily_spend) }} · 报表读取 {{ time(event.report.fetched_at) }}
                      </p>
                      <p v-if="event.dispatchedAt">请求提交 {{ time(event.dispatchedAt) }} · 结果核实 {{ time(event.finishedAt) }}</p>
                      <p v-if="event.report?.pause_snapshot?.dailySpend != null">
                        暂停时最近记录的消耗 {{ money(event.report.pause_snapshot.dailySpend) }}<template v-if="event.report.pause_snapshot.dataAt"> · 数据截至 {{ restartTime(event.report.pause_snapshot.dataAt) }}</template>
                      </p>
                      <p v-if="event.report?.activity === 'RESUME_CHECK' && event.report.plan_status">广告计划状态 {{ planStatusDisplay(event.report.plan_status).label }}</p>
                      <p v-if="event.report?.activity === 'TRANSFER_REVIEW_CONFIRMED' && event.report.verification">核对时计划状态 {{ planStatusDisplay(event.report.verification.plan_status).label }} · 当日消耗 {{ money(event.report.verification.daily_spend) }} · 数据截至 {{ time(event.report.verification.fetched_at) }}</p>
                      <p v-if="event.report?.activity === 'ADVICE_EXPIRED'">失效的建议不可继续执行。</p>
                      <p v-if="event.report?.paused_at">暂停时段 {{ restartTime(event.report.paused_at) }} 至 {{ restartTime(event.createdAt) }}</p>
                      <template v-if="event.kind === 'PATROL'">
                        <p v-if="event.report?.fetched_at">报表读取于 {{ checkTime(event.report.fetched_at) }}<template v-if="event.report.source_as_of"> · 数据截至 {{ checkTime(event.report.source_as_of) }}</template><template v-if="event.report.daily_net_revenue != null"> · 当日净成交 {{ money(event.report.daily_net_revenue) }}</template></p>
                        <PlanMonitoringCoverage v-if="event.report?.patrol?.length" :checks="event.report.patrol" />
                        <p v-else>该时段未留存分项检查明细。</p>
                      </template>
                      <p v-if="event.kind !== 'RULES_CHANGE' && event.kind !== 'PATROL' && event.kind !== 'EXTERNAL'">当前结果 {{ event.status === 'SUCCEEDED' ? '已回查确认生效' : event.status === 'RECOMMENDED' ? (event.kind === 'RULE_DELIVERY_OBSERVING' ? '继续观察' : '已记录建议，尚无已执行结果') : eventStatus(event.status) }}</p>
                      <el-button v-if="data.operations?.manage && ['EXECUTING','VERIFY_PENDING','UNKNOWN'].includes(event.status)" link type="primary" :loading="checking === event.id" @click="recheck(event)">只读回查结果</el-button>
                    </div>
                  </details>
                </li>
              </ol>
            </div>
          </div>
          <el-empty v-if="!data.unreadable?.includes('工作记录') && !data.history.records.length" description="所选时段暂无记录" :image-size="50" /><el-pagination v-if="data.history.total > 20" small layout="prev, pager, next" :total="data.history.total" :page-size="20" v-model:current-page="visiblePage" />
          <small v-if="data.history.records.length" class="work-footnote">暂停、恢复和修改规则不计入已完成任务。暂停时段不计入盯盘时长。</small>
        </template>
        <template v-if="!detail && data.view.policy.rules">
          <PlanMonitoringRuleSummary :rules="data.view.policy.rules"
            :title="ruleSummaryTitle" :version="planEnded || transferInactive ? data.revisions?.active?.number : undefined"
            :note="ruleSummaryNote || (data.view.policy.enabled ? '已开启' : '未开启')"
            :description="focus.ruleNote || focus.description || limits[0]" />
          <small v-if="data.revisions?.active && (planEnded || transferInactive)">
            保存于 {{ time(data.revisions.active.savedAt) }} · 当时生效 {{ time(data.revisions.active.effectiveAt || undefined) }}
          </small>
          <PlanMonitoringRuleSummary v-if="data.view.pendingRules" :rules="data.view.pendingRules"
            title="待生效修改" :version="data.revisions?.pending?.number" note="当前未生效，须重新预检并确认"
            :description="ruleDifferences(data.view.policy.rules, data.view.pendingRules).join('；') || '配置值相同，仍需核对生效条件'" />
          <el-button v-if="data.view.pendingRules && data.operations?.configure && !transferReview && !transferInactive && !planEnded"
            link type="primary" :disabled="refreshing || closing || resuming" :loading="discarding" @click="discardPending">
            放弃待生效修改
          </el-button>
        </template>
        <section v-else-if="!detail"><h3>当前规则</h3><p>尚未设置盯盘规则。</p></section>
      </template>
    </main>
    <el-dialog :model-value="!!decision" title="确认盯盘处理方案" width="min(480px, 90vw)" append-to-body :close-on-click-modal="false" :show-close="!confirming" @close="!confirming && (decision = undefined)">
      <template v-if="decision"><p>{{ decision.title }}</p><div class="summary">{{ decision.preview.action.kind === 'PAUSE' ? '暂停当前主计划' : `日预算：${money(decision.preview.action.expected)} → ${money(decision.preview.action.target)}` }}</div><p v-if="decision.preview.action.kind === 'BUDGET'">本次新增 {{ money(decision.preview.addition) }} · 今日已承诺 {{ money(decision.preview.committed) }}</p><p v-else>独立调控任务需单独确认处理。</p><el-alert v-if="decisionError" type="error" :title="decisionError" :closable="false" /></template>
      <template #footer><el-button :disabled="confirming" @click="decision = undefined">取消</el-button><el-button type="primary" :loading="confirming" :disabled="!!decisionError || !data?.operations?.decide" @click="confirmDecision">确认执行</el-button></template>
    </el-dialog>
    <PlanOptimizationPauseDialog v-model="pauseConfirmOpen" :busy="closing" :error="pauseError" :tasks="tasks" :tasks-loading="tasksLoading" :tasks-unavailable="!!taskError" @confirm="pauseOptimization" @tasks="showControlTasks" />
    <PlanOptimizationResumeDialog v-model="resumeOpen" :plan-id="planId" :preview="resumePreview" :loading="resumeLoading"
      :busy="resuming" :error="resumeError" :running-task-count="runningTasks.length"
      @confirm="resumeOptimization" @refresh="loadResumePreview" @edit="emit('edit')" @tasks="emit('data', 'controls')" />
    <footer v-if="data && data.operations?.manage && (!planEnded || data.pending.length)">
      <el-button v-if="!planEnded && !transferInactive && data.operations.pause" :loading="closing" @click="openPauseConfirmation">暂停盯盘优化</el-button>
      <small v-if="recoveryBlocked">{{ canCheckRecovery ? '请完成数据核对' : '请先重新授权并完成数据核对' }}</small><small v-else-if="data.view.policy.enabled && !transferInactive">暂停后经营规则不再生效，广告状态不变</small>
      <div class="footer-actions">
        <el-button v-if="data.pending.length && !paused" :loading="refreshing" @click="load">查看最新状态</el-button>
        <el-button v-if="!planEnded && !transferInactive && (data.operations.configure || data.view.policy.rules)" :type="paused && !transferReview ? 'default' : 'primary'" :disabled="!data.operations.configure || closing || resuming || recoveryChecking || state.label === '服务已停止'" @click="emit('edit')">
          {{ reviewingConfig ? '核对配置' : data.view.policy.enabled || paused ? '修改规则' : '设置并开启' }}
        </el-button>
        <el-button v-if="canResume" type="primary" :disabled="!data.operations.configure || closing || recoveryBlocked || refreshing || !!data.pending.length || !!todoUnavailable" @click="openResumeConfirmation">{{ paused ? '恢复盯盘优化' : '核对并生效' }}</el-button>
      </div>
    </footer>
  </div>
</template>
<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Clock, CircleCheck, Document, InfoFilled, Warning, Check, Setting, Files, DataAnalysis, VideoPlay, Histogram, Coin } from '@element-plus/icons-vue';
import { ruleDifferences, checkRows, checkTime, monitoringFocus, monitoringPlanLabel, monitoringTodos, patrolSummary } from '@/features/delivery/monitoringPresentation';
import PlanOptimizationReviews from './PlanOptimizationReviews.vue';
import PlanMonitoringCoverage from './PlanMonitoringCoverage.vue';
import PlanMonitoringRuleSummary from './PlanMonitoringRuleSummary.vue';
import PlanOptimizationPauseDialog from './PlanOptimizationPauseDialog.vue';
import PlanOptimizationResumeDialog from './PlanOptimizationResumeDialog.vue';
import PlanOptimizationAuthorizationRecovery from './PlanOptimizationAuthorizationRecovery.vue';
import { requestFailure } from '@/api/apiErrors';
import { previewOptimizationDecision, confirmOptimizationDecision, startOptimizationReview, type DecisionPreview, type MonitoringRecommendation, getOptimizationDetails, recheckOptimization, pauseOptimizationRules, discardPendingOptimizationRules, type OptimizationDetails, type OptimizationEvent, getOptimizationResumePreview, confirmOptimizationResume, type OptimizationResumePreview } from '@/features/delivery/optimizationApi';
import { isOptimizationPlanEnded, isPausedPlanResume, monitoringDuration, optimizationDetailState } from '@/features/delivery/optimizationDetails';
import { isOptimizationConfigHold } from '@/features/delivery/optimizationRules';
import { planStatusDisplay } from '@/features/delivery/planStatus';
import { listControlTasks, type ControlTask, type PlanListVo } from '@/features/delivery/deliveryApi';
import type { AccountVo } from '@/features/identity/oauthApi';
const props = defineProps<{ editing?: boolean; planId: string; plan?: PlanListVo; account?: AccountVo; startInHistory?: boolean | 'KEY'; startInCurrent?: boolean; historyDays?: number }>();
const emit = defineEmits<{ edit: []; close: []; saved: []; data: [tab: string] }>();
const authorizationRecovery = defineModel<'recheck' | 'reauthorize' | 'opened'>('authorizationRecovery');
const router = useRouter(), tab = ref(props.startInHistory ? 'history' : props.startInCurrent ? 'current' : 'overview'), today = ref(false), category = ref(props.startInHistory === 'KEY' ? 'KEY' : 'ALL'), days = ref(props.historyDays ?? 7), page = ref(1);
const lastReliable = ref<string>();
const todoUnavailable = computed(() => data.value?.unreadable?.some(s => ['待办建议','操作核实'].includes(s)));
const categories = [{ value: 'ALL', label: '全部' }, { value: 'KEY', label: '关键事件' }, { value: 'PATROL', label: '巡检摘要' }, { value: 'RULES', label: '规则变更' }];
const followingReviewStatuses = ['TRACKING', 'OBSERVING', 'WAITING_DATA'];
const data = ref<OptimizationDetails>(), loading = ref(true), refreshing = ref(false), closing = ref(false), checking = ref(''), error = ref(''), taskError = ref('');
const resumeOpen = ref(false), resumeLoading = ref(false), resuming = ref(false), resumeError = ref('');
const resumePreview = ref<OptimizationResumePreview>();
const recoveryChecking = ref(false), recoveryError = ref('');
const authorizationUrl = router.resolve({ path: '/accounts', query: { tab: 'oauth', modal: 'add' } }).href;
const tasks = ref<(ControlTask & { kind: string })[]>([]), scrollArea = ref<HTMLElement>();
const tasksLoading = ref(false), pauseConfirmOpen = ref(false), pauseError = ref('');
const deciding = ref(''), confirming = ref(false), decisionError = ref('');
const decision = ref<{ title: string; preview: DecisionPreview }>();
const latestEffect = computed(() => data.value?.reviews?.find(r => r.status === 'COMPARED')?.result);
let revision = 0, disposed = false, timer: ReturnType<typeof setTimeout> | undefined;
const localPlanDisplay = computed(() => planStatusDisplay(data.value?.view.planStatus || props.plan?.status, data.value?.view.qcStatus ?? props.plan?.qcStatus));
const planEnded = computed(() => isOptimizationPlanEnded(localPlanDisplay.value.group)
  || data.value?.view.holdReason === 'PLAN_ENDED' || data.value?.view.planStatus === 'FINISHED' || props.plan?.status === 'FINISHED');
const paused = computed(() => !!data.value?.view.policy.rules && !data.value.view.policy.enabled);
const transferReview = computed(() => !planEnded.value && data.value?.view.holdReason === 'TRANSFER_REVIEW');
const transferInactive = computed(() => data.value?.view.holdReason === 'TRANSFER_INACTIVE');
const planName = computed(() => data.value?.view.planName || props.plan?.name || '当前投放计划');
const dayKey = (date: Date) => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).format(date);
const dataLink = computed(() => {
  if (!data.value || !data.value.view.accountId || data.value.view.unavailableReason === '草稿尚未发布') return;
  const cutoff = new Date(data.value.generatedAt || Date.now());
  const end = dayKey(cutoff);
  const earliest = dayKey(new Date(cutoff.getTime() - 179 * 86400000));
  const first = data.value.firstEnabledAt ? dayKey(new Date(data.value.firstEnabledAt)) : end;
  const start = today.value ? end : first < earliest ? earliest : first;
  return { path: '/campaigns', query: { ...router.currentRoute.value.query, accountId: data.value.view.accountId,
    plan: props.planId, tab: 'data', planStart: start, planEnd: end } };
});
const basicChecked = computed(() => data.value?.coverage?.some(check => check.code === 'DELIVERY' && check.lastSuccessAt && check.status !== 'STOPPED'));
const ruleSummaryTitle = computed(() => planEnded.value || transferInactive.value ? '历史规则' : transferReview.value ? '待核对规则' : paused.value || data.value?.view.holdReason ? '已保存规则' : '当前规则');
const ruleSummaryNote = computed(() => planEnded.value || transferInactive.value ? '历史只读' :
  transferReview.value ? '待核对' : paused.value ? '已暂停' : data.value?.view.holdReason ? state.value.label : '');
const reviewingConfig = computed(() => !!data.value?.view.policy.rules && data.value.view.policy.enabled && isOptimizationConfigHold(data.value.view.holdReason));
const canResume = computed(() => !planEnded.value && !transferReview.value && !transferInactive.value && (paused.value || !!data.value?.view.pendingRules ||
  ['AUTHORIZATION_REQUIRED', 'SERVICE_EXPIRED', 'WRITE_REVIEW_REQUIRED', 'REVISION_REQUIRED'].includes(data.value?.view.holdReason || '')));
const accountStatus = computed(() => data.value?.accountStatus || props.account?.status);
const recoveryBlocked = computed(() => canResume.value && !!authorizationRecovery.value);
const canCheckRecovery = computed(() => accountStatus.value === 'ACTIVE' && authorizationRecovery.value !== 'reauthorize');
const verifiedDelivery = computed(() => {
  const view = data.value?.view;
  if (!view?.policy.rules || view.stale || view.error || error.value
      || planEnded.value || accountStatus.value !== 'ACTIVE') return;
  const status = view.result?.plan_status;
  if (status && status !== 'UNKNOWN') return status;
});
const planDisplay = computed(() => verifiedDelivery.value
  ? planStatusDisplay(verifiedDelivery.value, data.value?.view.result?.platform_status) : localPlanDisplay.value);
const restartAt = computed(() => !paused.value && verifiedDelivery.value === 'DELIVERING' && !data.value?.view.holdReason && data.value?.view.result?.state !== 'NO_DELIVERY'
  ? data.value?.view.result?.optimization_restarted_at : undefined);
const runningTasks = computed(() => tasks.value.filter(task => task.task_status === 'PROCESSING'));
const followingReviews = computed(() => data.value?.reviews?.some(review => followingReviewStatuses.includes(review.status)));
const state = computed(() => {
  if (error.value && !recoveryBlocked.value) {
    return { label: '等待数据', tone: 'muted', reason: '暂时无法核实最新状态，历史结果不作为实时判断。' };
  }
  if (!data.value) return { label: '加载中', tone: 'muted', reason: '' };
  const status = planEnded.value ? 'FINISHED' : verifiedDelivery.value ? planDisplay.value.group : undefined;
  return optimizationDetailState(data.value, status, accountStatus.value, runningTasks.value.length);
});
const failedAt = ref<string>();
const detailTitles = { limits: '当前限制', duration: '盯盘时长', checks: '检查详情', FOUND: '发现优化点', COMPLETED: '已核实处理', PROTECTION: '消耗保护记录' };
type Detail = keyof typeof detailTitles;
const detail = ref<Detail>();
const metric = computed(() => detail.value && ['FOUND','COMPLETED','PROTECTION'].includes(detail.value) ? detail.value : undefined);
const metricPage = ref(1);
const visiblePage = computed({
  get: () => metric.value ? metricPage.value : page.value,
  set: value => { if (metric.value) metricPage.value = value; else page.value = value; },
});
const positions = new Map<string, number>();
function openDetail(value: Detail) {
  positions.set(tab.value, scrollArea.value?.scrollTop || 0);
  metricPage.value = 1;
  detail.value = value;
  scrollArea.value?.scrollTo({ top: 0 });
}
async function back() {
  detail.value = undefined;
  await nextTick();
  scrollArea.value?.scrollTo({ top: positions.get(tab.value) || 0 });
}
const limits = computed(() => {
  const list = data.value?.limitations || [];
  const remaining = runningTasks.value.length && planDisplay.value.group === 'PAUSED'
    ? ['主计划已暂停，仍有 ' + runningTasks.value.length + ' 项独立任务运行，可能继续消耗'] : [];
  return [...new Set([...remaining, ...list, taskError.value, focus.value?.warning || '']
    .filter(item => item && item !== focus.value?.description))];
});
function todoEvidence(id: string) {
  const event = [...(data.value?.pending || []), ...(data.value?.actions || [])].find(item => item.id === id);
  if (event) return checkTime(event.createdAt) + ' · ' + (event.status === 'UNKNOWN' ? '回执不明，先核查，勿重复提交' : event.evidence);
  if (id === 'authorization') return '授权待核实，无法确认广告是否继续消耗';
  return '待核对 · ' + checkTime(data.value?.revisions?.pending?.savedAt || data.value?.transferReview?.changedAt) + ' · 未确认的修改不会执行';
}
function locateAction(id: string) {
  scrollArea.value?.querySelector<HTMLElement>('[data-event="' + CSS.escape(id) + '"]')?.scrollIntoView({block: 'center'});
}
const isSave = (event: OptimizationEvent) => ['ENABLE','EDIT','EDIT_PENDING','TRANSFER_REVIEW_CONFIRMED'].includes(event.report?.activity || '');
const focus = computed(() => data.value && monitoringFocus(data.value, planDisplay.value, state.value, !!verifiedDelivery.value));
const rows = computed(() => checkRows(data.value?.coverage || [], data.value?.view.result, focus.value?.waiting, taskError.value));
const canShowCurrent = computed(() => !!data.value && !planEnded.value && !error.value && !data.value.pending.length && data.value.view.policy.enabled && !data.value.view.error && !data.value.view.stale && !data.value.view.holdReason && planDisplay.value.group === 'DELIVERING' && state.value.label !== '授权失效');
const recommendations = computed(() => canShowCurrent.value ? data.value?.view.result?.recommendations || [] : []);
const todos = computed(() => {
  if (planEnded.value || transferInactive.value || !data.value) return [];
  return monitoringTodos(data.value, transferReview.value || reviewingConfig.value,
    recoveryBlocked.value || ['授权失效', '待核对授权'].includes(state.value.label), data.value.operations?.decide ? recommendations.value : [], eventFor);
});
const todoCount = computed(() => todos.value.length);
const watching = computed(() => recommendations.value.find(item => item.type === 'DELIVERY_OBSERVING'));
const risks = computed(() => recommendations.value.filter(r => !r.type.includes('GROWTH') && r.type !== 'DELIVERY_OBSERVING')), growth = computed(() => recommendations.value.filter(r => r.type.includes('GROWTH')));
const completed = computed(() => data.value?.verifiedActions || []);
const number = (value: unknown) => value == null || value === '' || !Number.isFinite(Number(value)) ? '—' : Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 });
const money = (value: unknown) => number(value) === '—' ? '—' : `¥${number(value)}`;
const modeLabel = (mode?: string | null) => mode === 'CUSTOM' ? '控成本投放' : mode === 'CONSERVATIVE' ? '放量投放' : '未核实';
const time = (value?: string | null, short = false) => value ? new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false, ...(short ? { hour: '2-digit', minute: '2-digit' } : {}) }) : '—';
const shanghaiDay = (value: Date) => value.toLocaleDateString('zh-CN', { timeZone: 'Asia/Shanghai' });
const restartTime = (value: string) => shanghaiDay(new Date(value)) === shanghaiDay(new Date())
  ? `今天 ${time(value, true)}` : time(value);
const eventStatus = (status: string) => ({ SETTLING: '已停止发布，等待生成结果', SUCCEEDED: '已生效', RECOMMENDED: '待确认', READY: '待执行检查', EXECUTING: '已提交', VERIFY_PENDING: '核实中', UNKNOWN: '待人工核查', SKIPPED: '未执行', ACKNOWLEDGED: '已人工核查', RESOLVED: '建议已失效' }[status] || status);
function windowRoi(window: { metrics: { spend: string | null; net_revenue: string | null } }) { return window.metrics.spend != null && window.metrics.net_revenue != null && Number(window.metrics.spend) > 0 ? number(Number(window.metrics.net_revenue) / Number(window.metrics.spend)) : '—'; }
function ruleChangeText(event: OptimizationEvent) {
  const rules = event.report.rules;
  if (!rules) return '';
  return `ROI 不低于 ${number(rules.roiFloor)} · ${money(rules.spendReminder)}提醒 / ${money(rules.spendProtection)}保护 · ${rules.protectionAction === 'AUTO_PAUSE' ? '授权本计划自动暂停' : '逐次确认暂停'} · 跑飞拦截 ${rules.runawayMinutes}分钟 / ${money(rules.runawaySpend)} · ${rules.runawayAction === 'AUTO_PAUSE' ? '核实后自动暂停本计划' : '逐次确认暂停'} · 追加上限 ${money(rules.maxAddition)} / 日累计 ${money(rules.dailyAddition)}`;
}
function historyItem(event: OptimizationEvent) {
  const report = event.report;
  const rules = report?.rules;
  const tag = event.kind === 'RULE_DELIVERY_OBSERVING' && event.status === 'RECOMMENDED' ? '继续观察' : eventStatus(event.status);
  const entry = { event, title: event.title, tag, description: event.evidence || '', subtitle: '' };
  if (event.kind === 'PATROL') return patrolSummary(event);
  if (event.kind === 'EXTERNAL') return { ...entry, tag: '外部操作', subtitle: '人工操作 · 非小灵执行' };
  if (event.kind !== 'RULES_CHANGE') return entry;
  entry.tag = report?.operator || '';
  const config = isSave(event) ? '规则 V' + event.version : '盯盘规则';
  switch (report?.activity) {
    case 'DISCARD_PENDING':
      return { ...entry, title: '已放弃待生效修改', subtitle: '原有暂停和执行限制保持不变' };
    case 'EDIT_PENDING':
      return { ...entry, title: '已保存待生效修改', subtitle: [config, '保存时未生效', ...ruleDifferences(report.previous_rules, rules)].join(' · ') };
    case 'TRANSFER_REVIEW_REQUIRED':
      return { ...entry, tag: '规则待核对', subtitle: `${modeLabel(report.source_mode)} → ${modeLabel(report.target_mode)} · ${config}` };
    case 'TRANSFER_REVIEW_CONFIRMED':
      return { ...entry, subtitle: `${config} · ${report.enabled ? '规则已确认' : '仍暂停盯盘'}` };
    case 'RESUME':
      return { ...entry, title: '恢复盯盘优化', tag: entry.tag ? `${entry.tag}确认` : '',
        description: report.resume_outcome === 'LIMIT_PAUSE' ? '规则已开启，已确认按消耗保护规则处理本计划。'
          : '规则已开启，广告投放状态未改变。',
        subtitle: config };
    case 'RESUME_CHECK':
      return { ...entry, description: `当日已消耗 ${money(report.daily_spend)}，保护金额 ${money(rules?.spendProtection)}，已用追加额度 ${money(report.daily_committed_addition)}。`,
        subtitle: report.fetched_at ? `报表读取于 ${restartTime(report.fetched_at)} · 核对通过` : '核对通过' };
    case 'EDIT': {
      const changes = ruleDifferences(report.previous_rules, rules);
      return { ...entry, title: '修改规则', description: `已保存${config}${report.enabled === false ? '，仍保持暂停' : ''}。`,
        subtitle: changes.join(' · ') };
    }
    case 'PAUSE':
      return { ...entry, title: '暂停盯盘优化', description: report.pending_count
        ? `自动保护已暂停。${report.pending_count} 项已提交操作继续核实。` : '自动保护已暂停。',
        subtitle: '规则与授权范围已保留' };
    case 'ADVICE_EXPIRED':
      return { ...entry, subtitle: '未执行，未计入已完成任务' };
    default:
      return { ...entry, subtitle: config };
  }
}
function timelineTime(event: OptimizationEvent) {
  return (metric.value === 'COMPLETED' || metric.value === 'PROTECTION') && event.finishedAt
    ? event.finishedAt : event.createdAt;
}
const historyGroups = computed(() => {
  const groups = new Map<string, { day: string; label: string; records: ReturnType<typeof historyItem>[] }>();
  const todayInShanghai = shanghaiDay(new Date());
  for (const event of data.value?.history.records || []) {
    const date = new Date(timelineTime(event));
    const day = shanghaiDay(date);
    let group = groups.get(day);
    if (!group) {
      const label = date.toLocaleDateString('zh-CN', { timeZone: 'Asia/Shanghai', month: 'long', day: 'numeric' });
      group = { day, label: day === todayInShanghai ? `今天 · ${label}` : label, records: [] };
      groups.set(day, group);
    }
    group.records.push(historyItem(event));
  }
  return [...groups.values()];
});
function showHistory(value: string) { category.value = value; tab.value = 'history'; }
function eventFor(item: MonitoringRecommendation) { return data.value?.actions?.find(e => e.title === item.title && (item.action ? JSON.stringify(e.proposal) === JSON.stringify(item.action) : !e.proposal)); }
async function preview(item: MonitoringRecommendation) {
  const event = eventFor(item); if (!event || deciding.value) return;
  deciding.value = event.id; decisionError.value = '';
  try { decision.value = { title: item.title, preview: await previewOptimizationDecision(props.planId, event.id) }; }
  catch (err: any) { error.value = err?.message || '方案已变化，请刷新后核对'; }
  finally { deciding.value = ''; }
}
async function confirmDecision() {
  if (!decision.value || confirming.value) return;
  confirming.value = true;
  try { const p = decision.value.preview; await confirmOptimizationDecision(props.planId, p.eventId, p.version, p.hash); decision.value = undefined; await load(); emit('saved'); }
  catch (err: any) { decisionError.value = err?.message || '暂未核实结果，请刷新后查看'; await load(); }
  finally { confirming.value = false; }
}
async function handoff(item: MonitoringRecommendation) {
  if (deciding.value) return;
  const workflow = item.workflow || 'data';
  const event = item.requires_confirmation !== false && data.value?.view.result?.strategy_approved === true ? eventFor(item) : undefined;
  if (!event && workflow !== 'materials') { emit('data', 'data'); return; }
  deciding.value = event?.id || workflow;
  try {
    const review = event ? await startOptimizationReview(props.planId, event.id, workflow) : undefined;
    await router.push({
      path: `/campaigns/${props.planId}/edit`,
      query: {
        step: workflow === 'materials' ? '3' : workflow === 'budget' ? '2' : '1',
        monitoringReview: review?.id,
      },
    });
  }
  catch (err: any) { error.value = err?.message || '建议已变化，请刷新后核对'; }
  finally { deciding.value = ''; }
}
async function load() {
  const current = ++revision; refreshing.value = true;
  const id = props.planId;
  const query = { today: today.value, category: metric.value || category.value,
    days: metric.value ? (today.value ? 1 : 180) : days.value, pageNum: visiblePage.value, pageSize: 20 };
  try {
    const value = await getOptimizationDetails(id, query);
    if (disposed || current !== revision || props.editing || props.planId !== id) return;
    if (value.planId && value.planId !== id || value.view.version < (data.value?.view.version || 0) ||
        value.tenantId && data.value?.tenantId && value.tenantId !== data.value.tenantId ||
        props.plan?.accountId && value.view.accountId !== props.plan.accountId)
      throw new Error('计划或规则版本已变化，请重试');
    if (data.value && !props.editing && value.view.version !== data.value.view.version)
      ElMessage.info('规则或授权状态已变化，已更新盯盘详情');
    if (!value.unreadable?.length) lastReliable.value = value.generatedAt;
    data.value = value;
    failedAt.value = undefined;
    error.value = '';
  }
  catch (err) {
    if (!disposed && current === revision) {
      const failure = requestFailure(err);
      failedAt.value = data.value?.generatedAt || failedAt.value;
      data.value = undefined;
      tasks.value = [];
      decision.value = undefined;
      pauseConfirmOpen.value = resumeOpen.value = false;
      if ([401, 403, 1405].includes(failure.code || 0)) { failedAt.value = undefined; lastReliable.value = undefined; }
      error.value = failure.message;
    }
  }
  finally { if (!disposed && current === revision) { loading.value = false; refreshing.value = false; } }
}
function requireAuthorizationRecovery(rejected = false) {
  if (disposed || !canResume.value) return;
  if (!authorizationRecovery.value || rejected) tab.value = 'current';
  if (rejected) authorizationRecovery.value = 'reauthorize';
  else authorizationRecovery.value ??= 'recheck';
  resumeOpen.value = false;
  resumePreview.value = undefined;
}
function handleAuthorizationFailure(cause: unknown) {
  const failure = requestFailure(cause);
  if (!canResume.value || (failure.kind !== 'AUTHORIZATION' && ![1201, 1205].includes(failure.code ?? 0))) return false;
  requireAuthorizationRecovery(true);
  return true;
}
function openAuthorization() {
  authorizationRecovery.value = 'opened';
  recoveryError.value = '';
}
function refreshAuthorizationStatus() {
  if (recoveryBlocked.value && !recoveryChecking.value && !refreshing.value) void load();
}
async function checkRecovery() {
  if (!recoveryBlocked.value || !canCheckRecovery.value || recoveryChecking.value || tasksLoading.value) return;
  recoveryChecking.value = true;
  recoveryError.value = '';
  try {
    const preview = await getOptimizationResumePreview(props.planId);
    if (disposed || !recoveryBlocked.value || !canCheckRecovery.value) return;
    const tasksVerified = await loadTasks(true);
    if (disposed || !recoveryBlocked.value || !canCheckRecovery.value) return;
    if (!tasksVerified) {
      recoveryError.value = '暂时无法核对在途任务，请重新检查。';
      return;
    }
    authorizationRecovery.value = undefined;
    resumePreview.value = preview;
    resumeError.value = '';
    resumeOpen.value = true;
  } catch (cause) {
    if (!disposed && !handleAuthorizationFailure(cause)) recoveryError.value = '暂时无法核对计划状态和当天消耗，请重新检查。';
  } finally {
    recoveryChecking.value = false;
    if (!canCheckRecovery.value) refreshAuthorizationStatus();
  }
}
async function loadTasks(forRecovery = false): Promise<boolean> {
  if (!data.value || planEnded.value || state.value.label === '服务已停止' || accountStatus.value !== 'ACTIVE') {
    tasks.value = [];
    taskError.value = '';
    return false;
  }
  if (tasksLoading.value || recoveryBlocked.value && !forRecovery) return false;
  if ((data.value?.view.qcStatus ?? props.plan?.qcStatus) === 'TRANSFER_ARCHIVED') { tasks.value = []; taskError.value = ''; return true; }
  if (props.plan?.smartBidType !== 'SMART_BID_CUSTOM' && data.value?.view.bidType !== 'CUSTOM') return true;
  tasksLoading.value = true;
  const kinds = ['一键起量', '素材追投'];
  const values = await Promise.allSettled(kinds.map(async kind => (await listControlTasks(props.planId, kind)).map(task => ({ ...task, kind }))));
  tasksLoading.value = false;
  if (!data.value || disposed || recoveryBlocked.value && !forRecovery) return false;
  if (values.some(value => value.status === 'rejected' && handleAuthorizationFailure(value.reason))) {
    refreshAuthorizationStatus();
    return false;
  }
  tasks.value = values.flatMap(value => value.status === 'fulfilled' ? value.value : []).filter(task => !['FROZEN', 'OFFLINE_TIME', 'OFFLINE_BUDGET', 'DELETED'].includes(task.task_status || ''));
  const failed = kinds.filter((_, i) => values[i].status === 'rejected');
  taskError.value = failed.length ? failed.join('、') + '任务查询失败，请到调控工具查看是否仍在消耗。' : '';
  return !taskError.value;
}
function openPauseConfirmation() {
  if (planEnded.value || !data.value?.view.policy.enabled || closing.value) return;
  pauseError.value = ''; pauseConfirmOpen.value = true;
  void loadTasks();
}
function showControlTasks() { if (closing.value) return; pauseConfirmOpen.value = false; emit('data', 'controls'); }
const discarding = ref(false);
async function discardPending() {
  const current = data.value;
  if (discarding.value || !current?.operations?.configure || !current.view.pendingRules) return;
  const plan = props.planId, version = current.view.version;
  discarding.value = true;
  try {
    await ElMessageBox.confirm('只放弃尚未生效的修改。已暂停的规则不会恢复，已撤销的自动执行授权不会重新生效。', '放弃待生效修改？',
      { confirmButtonText: '确认放弃', cancelButtonText: '取消' });
    if (disposed || props.planId !== plan || !data.value?.operations?.configure) return;
    if (data.value.view.version !== version) return ElMessage.warning('规则已变化，请重新核对');
    await discardPendingOptimizationRules(plan, version);
    if (disposed || props.planId !== plan) return;
    emit('saved');
    await load();
    ElMessage.success('已放弃待生效修改，原有暂停和执行限制保持不变');
  } catch (cause) {
    if (cause === 'cancel' || cause === 'close' || disposed || props.planId !== plan) return;
    const failure = requestFailure(cause, { method: 'POST' });
    if (failure.kind === 'CANCELLED' || failure.kind === 'LOGIN') return;
    failure.notifyOnce(ElMessage.error);
    await load();
  } finally {
    discarding.value = false;
  }
}
async function pauseOptimization() {
  if (planEnded.value || !data.value?.view.policy.enabled || closing.value) return;
  closing.value = true;
  pauseError.value = '';
  try {
    const { view } = data.value;
    const saved = await pauseOptimizationRules(props.planId, view.version);
    if (disposed) return;
    data.value = { ...data.value, view: saved, actions: [] };
    pauseConfirmOpen.value = false;
    tab.value = 'overview';
    emit('saved');
    await load();
    ElMessage.success({ message: '盯盘优化已暂停', duration: 3000 });
  } catch (err: any) {
    pauseError.value = err?.response?.data?.message || err?.message || '暂停失败，请重试';
  } finally {
    closing.value = false;
  }
}
function openResumeConfirmation() {
  if (!canResume.value || recoveryBlocked.value || resumeOpen.value) return;
  resumeOpen.value = true;
  void loadResumePreview();
  void loadTasks();
}
async function loadResumePreview() {
  if (resumeLoading.value || resuming.value || recoveryBlocked.value) return;
  resumeLoading.value = true;
  resumeError.value = '';
  resumePreview.value = undefined;
  try {
    const preview = await getOptimizationResumePreview(props.planId);
    if (!disposed && resumeOpen.value) resumePreview.value = preview;
  } catch (cause) {
    if (handleAuthorizationFailure(cause)) refreshAuthorizationStatus();
    else resumeError.value = requestFailure(cause).message;
  } finally {
    resumeLoading.value = false;
  }
}
async function resumeOptimization() {
  const preview = resumePreview.value;
  if (!preview || !canResume.value || recoveryBlocked.value || resuming.value || resumeError.value) return;
  resuming.value = true;
  try {
    const result = await confirmOptimizationResume(props.planId, preview);
    if (disposed) return;
    resumeOpen.value = false;
    if (isPausedPlanResume(preview)) tab.value = 'current';
    emit('saved');
    await load();
    if (data.value?.view.holdReason === 'WRITE_REVIEW_REQUIRED') ElMessage.warning('平台拒绝写入，自动执行已暂停，请检查广告账户写权限');
    else if (preview.outcome !== 'LIMIT_PAUSE') ElMessage.success('盯盘优化已恢复');
    else if (result.pauseStatus === 'SUCCEEDED') ElMessage.success('盯盘优化已恢复，广告计划已暂停');
    else if (result.pauseStatus === 'SKIPPED') ElMessage.warning('盯盘优化已恢复，本次暂停未执行');
    else ElMessage.info('盯盘优化已恢复，暂停结果待核实');
  } catch (cause) {
    if (disposed) return;
    if (!handleAuthorizationFailure(cause)) resumeError.value = requestFailure(cause, { method: 'POST' }).message;
    await load();
    if (!canResume.value) resumeOpen.value = false;
  } finally {
    resuming.value = false;
  }
}
async function recheck(event: OptimizationEvent) { if (checking.value) return; checking.value = event.id; try { await recheckOptimization(event.id); await load(); emit('saved'); } catch (err: any) { error.value = err?.response?.data?.message || err?.message || '暂时无法核实，请稍后重试'; } finally { checking.value = ''; } }
watch([category, days], () => { page.value = 1; });
watch([today, category, days, visiblePage, metric], () => {
  loading.value = true;
  void load();
});
watch(tab, async (value, previous) => {
  if (!detail.value) positions.set(previous, scrollArea.value?.scrollTop || 0);
  detail.value = undefined;
  await nextTick();
  scrollArea.value?.scrollTo({ top: positions.get(value) || 0 });
});
watch(() => props.editing, editing => {
  if (editing) { revision++; refreshing.value = false; }
  else { loading.value = true; void load(); }
});
watch([canResume, accountStatus], ([recoverable, status]) => {
  if (recoverable && status && status !== 'ACTIVE') requireAuthorizationRecovery();
}, { flush: 'sync' });
watch(recoveryBlocked, blocked => { if (blocked) tab.value = 'current'; });
async function poll() { if (disposed) return; if (!props.editing && !refreshing.value && !closing.value && !resuming.value && !confirming.value) { await load(); await loadTasks(); } if (!disposed) timer = setTimeout(poll, 30000); }
onMounted(async () => {
  window.addEventListener('focus', refreshAuthorizationStatus);
  await load();
  if (disposed) return;
  void loadTasks();
  timer = setTimeout(poll, 30000);
});
onBeforeUnmount(() => {
  disposed = true;
  revision++;
  window.removeEventListener('focus', refreshAuthorizationStatus);
  if (timer) clearTimeout(timer);
});
</script>
<style scoped>
.monitor-details .plan{display:flex;justify-content:space-between;align-items:center;gap:8px;padding-right:12px}
.plan-links{display:flex;flex-wrap:wrap;justify-content:flex-end;align-items:center;gap:5px 10px;flex-shrink:0}
.plan-links a,.text-link{color:var(--el-color-primary);font-size:12px;text-decoration:none}
.plan-name-link{text-decoration:none}
.text-link{background:none;border:0;padding:3px 0;cursor:pointer;white-space:nowrap}
.text-link:hover,.plan-links a:hover{text-decoration:underline}
.monitor-details .transfer-todo{background:var(--el-fill-color-light)}
.transfer-todo .actions{margin-top:6px}
.monitor-details .action-proof{display:block}
.action-proof small{margin-top:3px}
@media(max-width:550px){.monitor-details .plan{align-items:flex-start;flex-direction:column}.plan-links{justify-content:flex-start}.heading{flex-wrap:wrap}}
.status-notice.restart-notice { border: 1px solid #caeadb; background: #edf9f3; color: #087b56; }
.restart-usage { border: 1px solid #e8e3fc; background: #f5f2ff; }
.restart-notice small, .restart-usage small { margin-top: 4px; }
.monitor-details .history-filters > button { border-color: #e1e4f1; border-radius: 7px; background: #fff; }
.monitor-details .history-filters > button.active { border-color: #ddd5ff; background: #f2efff; }
.work-timeline h3 { margin: 20px 0 14px; }
.work-timeline ol { list-style: none; margin: 0 4px; padding: 0; border-left: 1px solid #e4e1fd; }
.work-timeline li { position: relative; padding: 0 0 16px 19px; }
.work-timeline li::before { content: ''; position: absolute; left: -4px; top: 7px; width: 7px; height: 7px; border-radius: 50%; background: #8a73ff; }
.work-heading { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 13px; }
.work-heading time { color: #687298; font-size: 12px; }
.work-heading .badge { border-radius: 4px; }
.work-timeline p { margin: 4px 0; }
.work-timeline summary { display: flex; gap: 8px; flex-wrap: wrap; list-style: none; font-size: 12px; color: #7f86a9; cursor: pointer; }
.work-timeline summary::-webkit-details-marker { display: none; }
.work-detail-link { color: #5947ff; }
.work-detail { padding: 4px 10px; margin-top: 6px; background: #f7f7fc; border-radius: 6px; }
.work-footnote { border-top: 1px solid #e5e7f5; padding-top: 10px; margin-top: 4px; }
.plan.plan-recovery { display: flex; align-items: center; justify-content: space-between; gap: 6px 12px; flex-wrap: wrap; padding-right: 14px; }
.started-at { color: #6d7599; font-size: 12px; white-space: nowrap; }
@media (max-width: 480px) {
  .heading { flex-wrap: wrap; }
  .started-at { order: 1; flex-basis: 100%; }
}
.monitor-details{height:100%;display:flex;flex-direction:column;color:#202444;background:#fff}
header{flex:none;padding:18px 22px 0}
.heading{display:flex;align-items:center;gap:12px}
h2{font-size:18px;margin:0}
.badge{border-radius:16px;padding:4px 10px;font-size:11px;white-space:nowrap;display:inline-block}
.success{color:#15996a;background:#dff8eb}
.warning{color:#d4801a;background:#fff0db}
.muted{color:#8086aa;background:#eeeff8}
.close{margin-left:auto;border:0;background:none;color:#71789c;font-size:27px;cursor:pointer}
.plan{position:relative;background:linear-gradient(110deg,#f7f5ff,#f1f6ff);border:1px solid #e1e5f7;border-radius:6px;padding:12px 14px 12px 14px;margin:12px 0}
.plan strong{font-size:14px;overflow-wrap:anywhere}
small{display:block;color:#626b92;font-size:13px;line-height:1.7}
.plan small{margin-top:4px}
nav{display:flex;border-bottom:1px solid #dde2f6}
nav button{flex:1;white-space:nowrap;border:0;border-bottom:2px solid transparent;background:white;padding:15px 4px 12px;font-size:14px;color:#454e80;font-weight:600;cursor:pointer}
nav button.active{border-bottom-color:#5947ff;color:#5947ff}
main{flex:1;min-height:0;overflow:auto;padding:16px 22px 28px}
h3{font-size:16px;margin:4px 0 14px}
.section-heading{display:flex;justify-content:space-between;align-items:center;gap:12px}
.range{display:flex;background:#efefff;border-radius:6px;padding:3px}
.range button{border:0;background:none;padding:7px 12px;color:#737da9;border-radius:5px;cursor:pointer}
.range button.active{background:#5847ff;color:#fff}
.metrics{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px;margin:10px 0}
.metrics article{position:relative;border:1px solid #e3e7f8;border-radius:8px;padding:12px 14px;background:linear-gradient(120deg,#f5f4ff,#fff)}
.metrics .el-icon{font-size:22px;background:#eeebff;color:#654eff;padding:7px;border-radius:8px;margin-bottom:8px}
.metrics strong{display:block;font-size:22px;line-height:1.6}
.metrics em,.large em{font-size:13px;font-style:normal;margin-left:4px}
.pair{display:grid;grid-template-columns:1fr 1fr;gap:12px}
section{border:1px solid #e1e5f5;border-radius:8px;padding:16px;margin:12px 0}
.pair section{margin:0}
.large{font-size:23px}
.panel-link{display:block;border:0;background:#f4f3ff;color:#5947ff;padding:10px;width:100%;border-radius:5px;margin-top:12px;cursor:pointer;font-size:12px}
p{color:#535c84;font-size:13px;line-height:1.9;margin:8px 0}
.completed-row{display:flex;align-items:center;gap:10px;font-size:12px;padding:9px 0;border-bottom:1px solid #f0f1fa}
.completed-row .el-icon{color:#17aa70}
.completed-row small{margin-left:auto;font-size:11px}
.stats-strip,.summary{padding:12px;background:linear-gradient(120deg,#f3f2ff,#f1f6ff);border-radius:6px;font-size:12px;line-height:1.8;margin:10px 0;color:#55618c}
.stats-strip button{border:0;background:none;color:#5947ff;cursor:pointer}
.status-notice{padding:13px;border-radius:6px;font-size:13px;margin:12px 0}
.state-row{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 0;border-bottom:1px solid #eef0fa;font-size:12px}
.verification{margin-top:16px}
.verification>.badge,.task>.badge{margin-left:10px}
.steps{display:flex;gap:12px;padding:20px 0;font-size:12px;justify-content:space-between}
.steps span{flex:1;border-top:2px solid #c7bfff;padding-top:12px}
.steps span:last-child{border-top-style:dashed}
.task{padding:14px;border:1px solid #e4e8f6;border-radius:6px;font-size:13px;margin:10px 0}
.risk{background:#fffcf8}
.actions{display:flex;gap:18px;align-items:center}
.actions a{font-size:12px;color:#5947ff;text-decoration:none}
.windows{display:flex;background:#f3f5ff;border-radius:6px;padding:12px;gap:14px}
.windows>div{flex:1}
.windows strong{display:block;margin-top:5px;font-size:14px}
.history-filters{display:flex;gap:8px;margin:16px 0;flex-wrap:wrap}
.history-filters>button{border:1px solid transparent;background:#f1f3fc;border-radius:18px;padding:8px 14px;color:#66749a;cursor:pointer;font-size:12px}
.history-filters>button.active{border-color:#8c7aff;color:#5847ff;background:#f4f0ff}
.history-filters .el-select{width:110px;margin-left:auto}
footer{flex:none;display:flex;align-items:center;gap:12px;border-top:1px solid #e5e7f5;padding:12px 22px}
footer>.el-button{font-size:12px}
footer small{font-size:12px}
.footer-actions{margin-left:auto;display:flex;gap:10px}
.footer-actions :deep(.el-button+.el-button){margin-left:0}
@media(max-width:600px){header{padding:14px 14px 0}
main{padding:14px}
nav button{font-size:12px}
.heading{gap:8px}
.heading h2{font-size:16px}
.pair{grid-template-columns:1fr}
.metrics strong{font-size:17px}
.metrics article{padding:12px 8px}
.metrics small{font-size:10px}
.plan strong{font-size:12px}
footer{padding:12px 14px;flex-wrap:wrap}
footer small{display:none}
.windows{flex-wrap:wrap}
.actions{flex-wrap:wrap}}
.plan-name-link{font:inherit;font-size:14px;font-weight:700;text-align:left;color:#5546ef;background:none;border:0;padding:0;cursor:pointer;overflow-wrap:anywhere}
.plan-name-link:hover{text-decoration:underline}
.transfer-guide{display:flex;justify-content:space-between;align-items:center;gap:8px;padding:6px 9px;border-radius:6px;background:#fff4e4;color:#88510c;font-size:12px;line-height:1.4}
.transfer-guide button{border:0;background:none;padding:4px;color:#5546ef;font:inherit;font-weight:600;white-space:nowrap;cursor:pointer}
.monitor-details header{padding-top:12px}
.monitor-details main{padding-block:10px 16px}
.monitor-details nav button{min-height:40px;padding-block:7px}
.monitor-details .plan{padding-block:8px;margin-block:8px}
.monitor-details section{padding:11px 13px;margin-block:8px}
.monitor-details .pair section{margin:0}
.monitor-details h3{margin-block:0 6px}
.monitor-details p,.monitor-details small{line-height:1.5}
.monitor-details p{margin-block:4px 6px}
.monitor-details .metrics{margin-block:8px}
.monitor-details .metrics article{padding-block:9px}
.monitor-details .metrics .el-icon{margin-bottom:3px}
.monitor-details .metrics strong{line-height:1.35}
.monitor-details .state-row,.monitor-details .completed-row{padding-block:6px}
.monitor-details .panel-link{padding-block:6px;margin-top:6px}
.monitor-details .stats-strip,.monitor-details .summary,.monitor-details .status-notice{padding-block:7px;margin-block:6px}
.monitor-details footer{padding-block:8px}
@media(max-width:600px){.plan-name-link{font-size:12px}
.monitor-details section{padding-inline:10px}}
.heading h2{font-size:20px;white-space:nowrap}
.heading .badge{font-weight:600;font-size:12px}
.badge.accent,.PARTIAL{color:#5241db;background:#ebe7ff}
.WAITING,.STOPPED{color:#60678d;background:#eef0f8}
.ISSUE,.LIMITED{color:#a64f09;background:#fff0df}
.CHECKED{color:#087b56;background:#dff8eb}
.plan>div:first-child{min-width:0}
.plan-name-link,.plan strong{font-size:15px}
.plan-links a,.text-link,.stats-strip button{font-size:13px;font-weight:600}
.plan-links .badge{font-size:12px}
.focus,.work-box,.pair section,.stats-strip{background:linear-gradient(110deg,#f7f6ff,#f0f2ff);border:1px solid #dedfff;border-radius:8px}
.focus{padding:10px 14px;margin:10px 0 4px}
.focus-title,.limit{display:flex;align-items:center;gap:10px;font-weight:600}
.focus-title{font-size:15px}
.monitor-details .focus p{margin:4px 0 0 28px;font-size:13px;line-height:1.6}
.focus .el-icon,.follow-row .el-icon,.stats-strip .el-icon{font-size:18px;color:#5744fb}
.limit{padding:6px 12px;margin-top:8px;background:#fff1de;color:#a54800;line-height:1.5;font-size:13px;font-weight:500;border-radius:6px}
.limit .el-icon{color:#d56306}
.section-heading h3{font-size:18px;margin:0}
.section-heading .range{flex-shrink:0}
.monitor-details .metrics .el-icon{box-sizing:content-box;padding:5px}
.monitor-details .metrics strong{font-size:23px;overflow-wrap:anywhere}
.monitor-details .work-evidence,.monitor-details .pair,.monitor-details .rule-summary{margin-top:14px}
.work-evidence .section-heading{margin-bottom:10px}
.work-evidence h3{font-size:16px}
.checks{border:1px solid #e6e7fa;border-radius:6px;overflow:hidden}
.checks>div{display:grid;grid-template-columns:24% 17% 1fr;align-items:center;font-size:13px;line-height:1.45;padding:6px 12px;gap:6px}
.checks>div+div,.follow-row+.follow-row{border-top:1px solid #e8e9fa}
.checks .badge{justify-self:start;text-align:center;min-width:70px;font-size:12px;font-weight:600;padding:3px 9px}
.check-details{margin-top:12px}
.pair section{background:linear-gradient(120deg,#f6f5ff,#fff)}
.pair .text-link{display:block}
.monitor-details .pair p{margin-bottom:0}
.monitor-details .stats-strip{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:6px;margin-top:0}
.stats-strip span{display:flex;align-items:center;gap:5px}
.stats-strip b{color:#171b42;font-size:14px}
.stats-strip span+span{border-left:1px solid #cccff1;padding-left:5%}
.monitor-details .work-box{padding:0 14px;background:white;overflow:hidden}
.monitor-details .work-box h3{display:flex;justify-content:space-between;margin:0 -14px;padding:5px 14px;background:linear-gradient(90deg,#f5f5ff,#efefff)}
.follow-row{display:grid;grid-template-columns:22px max-content 1fr;gap:9px;align-items:center;padding:6px 10px;font-size:13px;line-height:1.4}
.follow-row span{border-left:1px solid #dfdff3;padding-left:10px;color:#424a70}
.work-box small{padding:0 0 6px}
.todos{font-size:14px;margin:8px 0;padding-left:24px;line-height:1.8}
.zero-todo{text-align:center;display:grid;justify-items:center;padding:10px 0;font-size:16px}
.zero-todo .el-icon{font-size:20px;width:36px;height:36px;border-radius:50%;background:#efebff;color:#5947ff;margin-bottom:4px}
.settings-link{font-size:13px;padding:5px 18px;border:1px solid #8272ff;border-radius:7px;color:#543fff;text-decoration:none;font-weight:600}
.settings-link:hover{background:#f4f2ff}
.work-timeline li{padding-bottom:12px}
.work-heading time{font-variant-numeric:tabular-nums}
.work-heading strong{font-size:14px}
.work-timeline .work-detail-link{font-weight:600}
.work-timeline details[open] .work-detail{background:#fafaff;border:1px solid #eaeaff;padding:10px}
@media(min-width:691px) and (max-height:1000px){
 .monitor-details header{padding-top:6px}
 .heading h2{font-size:18px}
 .monitor-details .plan{padding-block:6px;margin-block:4px}
 .focus{padding-block:5px;margin-block:6px 0}
 .focus-title{font-size:14px}
 .limit{padding-block:4px;margin-top:5px;font-size:12px}
 .monitor-details main{padding-block:7px}
 .monitor-details .stats-strip{padding-block:4px}
 .monitor-details .work-box h3{font-size:15px;padding-block:3px}
 .zero-todo{padding-block:6px}
 .follow-row{padding-block:5px;font-size:12px}
 .work-box small{font-size:12px;padding-bottom:3px}
 .monitor-details .rule-summary{margin-block:8px 0;padding-block:7px}
}
@media(min-width:691px) and (min-height:1150px){
 .monitor-details section{padding:14px 16px}
 .monitor-details .work-box{padding:0 14px}
 .monitor-details .metrics article{padding-block:12px}
 .monitor-details .metrics strong{font-size:25px}
 .checks>div,.monitor-details p,.monitor-details small,.plan-links a{font-size:14px}
 .monitor-details .focus{padding:13px 16px}
 .focus-title{font-size:17px}
 .monitor-details .section-heading h3{font-size:18px}
 .monitor-details footer{padding-block:12px}
 .monitor-details footer .el-button{font-size:14px;height:36px}
}
@media(max-width:690px){
 .heading{gap:6px;flex-wrap:wrap}
 .started-at{order:1;flex-basis:100%}
 .stats-strip span+span{padding-left:0;border:0}
 .stats-strip{font-size:12px}
 .stats-strip .el-icon{display:none}
 .checks>div{grid-template-columns:1fr auto;padding:7px 9px}
 .checks>div span:last-child{grid-column:1/-1;color:#51587d}
 .section-heading{flex-wrap:wrap;gap:5px}
 .section-heading h3{font-size:15px}
 .range button{padding:6px 8px;font-size:12px}
 .monitor-details .metrics strong{font-size:16px}
 .monitor-details .metrics small{font-size:12px}
 .monitor-details .metrics{gap:5px}
 .monitor-details .metrics article{padding-inline:6px}
 .follow-row{gap:5px;padding-inline:0;font-size:12px}
 .footer-actions{flex-wrap:wrap;justify-content:flex-end}
 .monitor-details .history-filters{gap:5px}
 .history-filters>button{padding:6px 7px}
}
@media(max-width:550px),(max-height:640px){
 .monitor-details{overflow-y:auto}
 .monitor-details main{flex:1 0 auto;overflow:visible}
 .monitor-details footer{position:sticky;bottom:0;background:white;z-index:2}
 .monitor-details nav{position:sticky;top:0;background:white;z-index:2}
 .focus{padding:8px}
 .focus-title{font-size:13px}
 .monitor-details .focus p{margin-left:0;font-size:12px}
 .limit{font-size:12px;padding:5px 8px}
}
@media(min-width:691px){
  .monitor-details .limit,.monitor-details .checks>div,
  .monitor-details .follow-row,.monitor-details main p,.monitor-details .work-timeline summary{
    font-size:14px;line-height:1.5
  }
  .monitor-details .badge,.monitor-details .completed-row small{font-size:12px}
  .monitor-details .limit button{flex-shrink:0}
  .monitor-details main{padding-bottom:18px;overscroll-behavior:contain}
}
.todos li{overflow-wrap:anywhere}
.todos small{display:block}
.monitor-details :is(button,a,summary):focus-visible{outline:2px solid var(--el-color-primary);outline-offset:2px}
</style>
