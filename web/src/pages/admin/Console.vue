<template>
  <main class="admin-console">
    <header class="admin-header"><div><span class="brand"><img src="/shigexiang-logo.svg" alt="" width="28" height="28">拾个向</span><h1>拾个向账户管理后台</h1><span class="admin-only">仅平台管理员</span></div><div class="header-actions"><span>{{ adminSession.me?.displayName }} · {{ adminSession.me?.phone }}</span><el-button v-if="adminSession.me?.canManageAdmins" @click="adminPhonesOpen = true">管理员权限</el-button><el-button :loading="loggingOut" @click="logout">退出登录</el-button></div></header>
    <div class="admin-content">
      <div class="overview"><article v-for="card in overviewCards" :key="card.key"><span>{{ card.label }}</span><strong>{{ overview?.[card.key] ?? '—' }}</strong></article></div>
      <section class="admin-panel">
        <el-tabs v-model="tab"><el-tab-pane label="注册用户" name="users" /><el-tab-pane label="手机号黑名单" name="blacklist" /><el-tab-pane label="用户登录日志" name="logins" /><el-tab-pane label="套餐调整记录" name="adjustments" /><el-tab-pane label="管理员操作记录" name="audit" /><el-tab-pane label="企业资质审核" name="qualifications" /><el-tab-pane label="财务对账" name="finance" /><el-tab-pane label="退款报价与审批" name="refunds" /><el-tab-pane label="售后工单" name="support" /><el-tab-pane label="账号申诉" name="appeals" /></el-tabs>
        <QualificationQueue v-if="tab === 'qualifications'" />
        <PhoneBlacklist v-else-if="tab === 'blacklist'" />
        <FinancialReconciliationPanel v-else-if="tab === 'finance'" />
        <RefundReviewsPanel v-else-if="tab === 'refunds'" />
        <OrderSupportDesk v-else-if="tab === 'support'" />
        <AccountAppealDesk v-else-if="tab === 'appeals'" />
        <div v-else class="filters">
          <template v-if="tab === 'users' || tab === 'logins'">
            <el-input v-model="q" clearable :placeholder="tab === 'users' ? '搜索手机号、用户ID、昵称、公司或账户名称' : '搜索手机号或昵称'"
              aria-label="搜索用户" @keyup.enter="search" @clear="search" />
            <template v-if="tab === 'users'">
              <el-select v-model="accountStatus" clearable placeholder="全部用户状态" aria-label="用户状态" @change="changeAccountStatus">
                <el-option v-for="(label,key) in accountStates" :key="key" :label="label" :value="key" />
              </el-select>
              <el-select v-if="accountStatus !== 'SELF_CLOSED'" v-model="status" clearable placeholder="全部套餐状态" aria-label="套餐状态" @change="search">
                <el-option v-for="(label,key) in packageStates" :key="key" :label="label" :value="key" />
              </el-select>
            </template>
            <template v-else>
              <el-select v-model="result" clearable placeholder="全部登录结果" @change="search">
                <el-option label="登录成功" value="SUCCESS" /><el-option label="登录失败" value="FAILURE" />
              </el-select>
              <el-date-picker v-model="range" type="daterange" value-format="YYYY-MM-DD" start-placeholder="开始日期" end-placeholder="结束日期" @change="search" />
            </template>
            <el-button type="primary" @click="search">搜索</el-button>
          </template>
          <el-button :loading="loading" @click="load">刷新</el-button>
        </div>
        <p v-if="filterUser" class="filter-hint">当前只查看用户 {{ filterName || filterUser }} 的{{ tab === 'logins' ? '登录记录' : '套餐调整记录' }} <el-button link type="primary" @click="clearUserFilter">查看全部用户</el-button></p>
        <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
        <el-table v-if="tab === 'users'" :data="users.records" v-loading="loading" empty-text="暂无符合条件的注册用户">
          <el-table-column label="用户" min-width="205">
            <template #default="{row}">
              <strong>{{ row.nickname || '未填写昵称' }}</strong>
              <el-tag v-if="row.status === 'BLOCKED'" size="small" type="danger">已拉黑</el-tag>
              <el-tag v-if="row.status === 'SELF_CLOSED'" size="small" type="info">自主注销</el-tag>
              <small>{{ row.phone }}</small><small>ID：{{ row.id }}</small>
            </template>
          </el-table-column>
          <el-table-column label="公司 / 拾个向账户" min-width="220"><template #default="{row}">{{ row.companyName || '未填写公司' }}<small v-if="row.status === 'SELF_CLOSED'">已解除账户关联</small><small v-else>{{ [row.tenantName || '尚未创建拾个向账户', workspaceAccountLabel(row.memberRole)].filter(Boolean).join(' · ') }}</small></template></el-table-column>
          <el-table-column label="套餐与到期时间" min-width="230">
            <template #default="{row}">
              <span v-if="row.status === 'SELF_CLOSED'">—</span>
              <template v-else>
                <el-tag :type="row.packageStatus === 'ACTIVE' ? 'success' : 'info'">{{ packageStates[packageState(row)] }}</el-tag>
                <template v-if="packageState(row) !== 'NONE'">
                  <span class="plan-name">{{ planName(row.planCode) }}</span>
                  <small>{{ time(row.expiresAt) }}</small>
                </template>
              </template>
            </template>
          </el-table-column>
          <el-table-column label="注册 / 注销时间" min-width="185"><template #default="{row}">{{ time(row.registeredAt) }}<small v-if="row.closedAt">注销：{{ time(row.closedAt) }}</small></template></el-table-column>
          <el-table-column label="最近成功登录" min-width="185"><template #default="{row}">{{ time(row.lastLoginAt) }}<small>成功登录 {{ row.loginCount }} 次</small></template></el-table-column>
          <el-table-column label="操作" :min-width="accountStatus === 'SELF_CLOSED' ? 140 : 380" fixed="right">
            <template #default="{row}">
              <el-button link type="primary" @click="openUser(row.id)">查看资料</el-button>
              <template v-if="row.status !== 'SELF_CLOSED' && row.status !== 'DELETED'">
                <el-button link type="primary" :disabled="!row.tenantId || openingChange" @click="openPackageChange(row)">修改套餐</el-button>
                <el-button link type="primary" :disabled="!row.tenantId || openingExtension" @click="openExtend(row.id)">延长套餐</el-button>
                <el-button link type="primary" :disabled="!row.tenantId" @click="pointsTarget = row">调整积分</el-button>
                <el-button link type="primary" :disabled="!row.tenantId" @click="ledgerTarget = row">积分流水</el-button>
                <el-button v-if="row.status === 'BLOCKED'" link type="primary" @click="tab = 'blacklist'">管理黑名单</el-button>
                <el-button v-else link type="danger" :disabled="moderating" @click="moderateUser(row, false)">拉黑</el-button>
                <el-button link type="danger" :disabled="moderating" @click="moderateUser(row, true)">删除账户</el-button>
              </template>
            </template>
          </el-table-column>
        </el-table>
        <el-table v-else-if="tab === 'logins'" :data="logins.records" v-loading="loading" empty-text="暂无登录记录"><el-table-column label="用户" min-width="180"><template #default="{row}">{{ row.nickname || '—' }}<small>{{ row.phone || '未识别手机号' }}</small></template></el-table-column><el-table-column label="登录时间（北京时间）" min-width="205"><template #default="{row}">{{ time(row.createdAt) }}</template></el-table-column><el-table-column label="登录方式" min-width="110"><template #default="{row}">{{ loginMethods[row.method] || row.method }}</template></el-table-column><el-table-column label="结果" min-width="110"><template #default="{row}"><el-tag :type="row.result === 'SUCCESS' ? 'success' : 'danger'">{{ row.result === 'SUCCESS' ? '成功' : '失败' }}</el-tag></template></el-table-column><el-table-column prop="ip" label="来源 IP" min-width="150" /><el-table-column prop="userAgent" label="浏览器 / 设备信息" min-width="260" show-overflow-tooltip /><el-table-column prop="failureReason" label="说明" min-width="220" /></el-table>
        <el-table v-else-if="tab === 'adjustments'" :data="adjustments.records" v-loading="loading" empty-text="暂无套餐调整记录"><el-table-column label="操作时间" min-width="185"><template #default="{row}">{{ time(row.createdAt) }}</template></el-table-column><el-table-column prop="actorName" label="操作管理员" min-width="145" /><el-table-column label="影响用户 / 账户" min-width="260"><template #default="{row}">{{ row.userId }}<small>拾个向账户：{{ row.tenantId }}</small></template></el-table-column><el-table-column label="套餐 / 操作" min-width="170"><template #default="{row}">{{ row.type === 'TRIAL' || row.type === 'TRIAL_START' ? '试用期' : planName(row.planCode) }}<small>{{ adjustmentAction(row) }}</small></template></el-table-column><el-table-column label="原到期 → 新到期" min-width="250"><template #default="{row}">{{ time(row.beforeEnd) }}<small>→ {{ time(row.afterEnd) }}</small></template></el-table-column><el-table-column prop="reason" label="操作原因" min-width="240" /></el-table>
        <el-table v-else-if="tab === 'audit'" :data="audit.records" v-loading="loading" empty-text="暂无管理员操作记录"><el-table-column label="时间" min-width="185"><template #default="{row}">{{ time(row.createdAt) }}</template></el-table-column><el-table-column prop="actorName" label="管理员" min-width="145" /><el-table-column label="操作" min-width="160"><template #default="{row}">{{ actions[row.action] || row.action }}</template></el-table-column><el-table-column label="结果" min-width="100"><template #default="{row}"><el-tag :type="row.result === 'SUCCESS' ? 'success' : 'danger'">{{ row.result === 'SUCCESS' ? '成功' : '失败' }}</el-tag></template></el-table-column><el-table-column label="说明" min-width="320"><template #default="{row}">{{ row.description }}<small v-if="row.action === 'POINT_ADJUST' && row.tenantId">拾个向账户 {{ row.tenantId }} · 用户 {{ row.userId }}</small></template></el-table-column><el-table-column prop="ip" label="来源 IP" min-width="150" /></el-table>
        <el-pagination v-if="!['qualifications','blacklist','finance','refunds'].includes(tab)" class="admin-pagination" background layout="total, prev, pager, next" :total="total" :page-size="20" v-model:current-page="page" :disabled="loading" @current-change="load" />
      </section>
    </div>
    <el-drawer :model-value="!!selectedId" title="用户账户资料" size="min(980px, 95vw)" @close="closeUser">
      <div v-loading="detailLoading" class="user-detail"><el-alert v-if="detailError" :title="detailError" type="error" :closable="false" /><template v-if="detail">
        <div class="detail-heading">
          <div><h2>{{ detail.user.nickname || detail.user.phone }}</h2><p>{{ detail.user.phone }} · {{ detail.user.email || '未填写邮箱' }}</p></div>
          <el-tag v-if="detail.user.status === 'SELF_CLOSED'" type="info">自主注销</el-tag>
          <div v-else-if="detail.user.status !== 'DELETED'">
            <el-button :disabled="!detail.user.tenantId || openingExtension" @click="openExtend(detail.user.id)">延长套餐</el-button>
            <el-button :disabled="!detail.user.tenantId" @click="pointsTarget = detail.user">调整积分</el-button>
            <el-button :disabled="!detail.user.tenantId" @click="ledgerTarget = detail.user">积分流水</el-button>
            <el-button type="primary" :disabled="!detail.user.tenantId || openingChange" @click="openPackageChange(detail.user)">修改套餐</el-button>
          </div>
        </div>
        <h3>基础信息</h3><el-descriptions :column="2" border><el-descriptions-item label="用户 ID">{{ detail.user.id }}</el-descriptions-item><el-descriptions-item v-if="!detail.user.closedAt" label="注册时间">{{ time(detail.user.registeredAt) }}</el-descriptions-item><el-descriptions-item label="公司名称">{{ detail.user.companyName || '—' }}</el-descriptions-item><el-descriptions-item label="行业">{{ detail.user.industry || '—' }}</el-descriptions-item><el-descriptions-item label="公司规模">{{ detail.profile?.companyScale || '—' }}</el-descriptions-item><el-descriptions-item label="职位">{{ detail.profile?.position || '—' }}</el-descriptions-item><el-descriptions-item label="月投放预算">{{ detail.profile?.monthlyBudget || '—' }}</el-descriptions-item><el-descriptions-item label="投放经验">{{ detail.profile?.adExperience || '—' }}</el-descriptions-item><el-descriptions-item label="主要需求">{{ detail.profile?.coreDemand || '—' }}</el-descriptions-item><el-descriptions-item label="资料完成时间">{{ time(detail.profile?.completedAt) }}</el-descriptions-item><el-descriptions-item label="账户状态">{{ accountStates[detail.user.status] || detail.user.status }}</el-descriptions-item><el-descriptions-item v-if="!detail.user.closedAt" label="密码是否已设置">{{ detail.user.hasPassword ? '已设置' : '未设置' }}</el-descriptions-item></el-descriptions>
        <template v-if="detail.user.status === 'SELF_CLOSED'">
          <h3>用户历程</h3>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="注册时间">{{ time(detail.user.registeredAt) }}</el-descriptions-item>
            <el-descriptions-item label="最近成功登录">{{ time(detail.user.lastLoginAt) }} · 共 {{ detail.user.loginCount }} 次</el-descriptions-item>
            <el-descriptions-item label="发起注销">{{ time(detail.user.closureStartedAt) }}</el-descriptions-item>
            <el-descriptions-item label="完成注销">{{ time(detail.user.closedAt) }}</el-descriptions-item>
            <el-descriptions-item label="曾关联账户" :span="2">
              <div v-for="account in detail.formerAccounts" :key="account.id">
                {{ [account.name, workspaceAccountLabel(account.role)].filter(Boolean).join(' · ') }}
              </div>
              <span v-if="!detail.formerAccounts?.length">—</span>
            </el-descriptions-item>
          </el-descriptions>
        </template>
        <template v-else>
          <h3>拾个向账户与套餐</h3>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="拾个向账户">{{ detail.user.tenantName || '尚未创建' }}</el-descriptions-item>
            <el-descriptions-item label="广告账户">{{ detail.adAccounts }} 个</el-descriptions-item>
            <el-descriptions-item label="投放计划">{{ detail.adPlans }} 条</el-descriptions-item>
            <el-descriptions-item label="当前套餐">{{ currentPackage(detail.user) }}</el-descriptions-item>
            <template v-if="detail.subscription">
              <el-descriptions-item label="套餐到期时间">{{ time(detail.subscription.expiresAt) }}</el-descriptions-item>
              <el-descriptions-item label="自动续费">{{ detail.subscription.autoRenew ? '开启' : '关闭' }}</el-descriptions-item>
              <el-descriptions-item label="开通来源">{{ payMethods[detail.subscription.payMethod || ''] || detail.subscription.payMethod || '—' }}</el-descriptions-item>
            </template>
          </el-descriptions>
        </template>
        <h3>最近登录记录 <el-button link type="primary" @click="showUserRecords('logins', detail.user)">查看全部登录记录</el-button></h3><el-table :data="detailLogins.records" empty-text="该用户暂无登录记录"><el-table-column label="时间" min-width="190"><template #default="{row}">{{ time(row.createdAt) }}</template></el-table-column><el-table-column label="方式" min-width="105"><template #default="{row}">{{ loginMethods[row.method] }}</template></el-table-column><el-table-column label="结果" min-width="90"><template #default="{row}">{{ row.result === 'SUCCESS' ? '成功' : '失败' }}</template></el-table-column><el-table-column prop="ip" label="来源 IP" min-width="130" /><el-table-column prop="userAgent" label="浏览器 / 设备" min-width="230" show-overflow-tooltip /></el-table>
        <h3>账户套餐调整记录 <el-button link type="primary" @click="showUserRecords('adjustments', detail.user)">查看全部调整记录</el-button></h3><el-table :data="detailAdjustments.records" empty-text="该账户暂无套餐调整记录"><el-table-column prop="actorName" label="管理员" min-width="120" /><el-table-column label="套餐 / 操作" min-width="160"><template #default="{row}">{{ row.type === 'TRIAL' || row.type === 'TRIAL_START' ? '试用期' : planName(row.planCode) }} <small>{{ adjustmentAction(row) }}</small></template></el-table-column><el-table-column label="调整后到期" min-width="185"><template #default="{row}">{{ time(row.afterEnd) }}</template></el-table-column><el-table-column prop="reason" label="原因" min-width="210" /></el-table>
      </template></div>
    </el-drawer>
    <PointAdjustmentDialog v-if="pointsTarget" :target="pointsTarget" @close="pointsTarget = undefined" />
    <el-dialog v-if="ledgerTarget?.tenantId" :model-value="true" title="积分流水" width="min(1050px, 96vw)" append-to-body @close="ledgerTarget = undefined">
      <p class="ledger-workspace">{{ ledgerTarget.tenantName || ledgerTarget.tenantId }}</p>
      <PointLedgerTable :key="ledgerTarget.tenantId" :fetch-page="fetchLedgerPage">
        <template #breakdown="{ row }">
          <div v-for="item in row.items" :key="item.unit" class="text-secondary">{{ ledgerItemLabel(item) }}</div>
        </template>
      </PointLedgerTable>
    </el-dialog>
    <el-dialog v-model="packageChangeOpen" title="修改套餐" width="min(520px, 95vw)" append-to-body
      :close-on-click-modal="false" :close-on-press-escape="!changingPackage" :show-close="!changingPackage">
      <template v-if="packageTarget">
        <p>{{ packageTarget.user.tenantName || packageTarget.user.tenantId }} · {{ packageTarget.user.phone }}</p>
        <el-form label-position="top" @submit.prevent="savePackageChange">
          <el-form-item label="当前套餐">
            {{ currentPackage(packageTarget.user) }}
          </el-form-item>
          <el-form-item label="调整方式" required>
            <el-radio-group v-model="targetMode" :disabled="changingPackage">
              <el-radio value="SUBSCRIPTION">设置套餐</el-radio>
              <el-radio value="TRIAL" :disabled="trialBlocked || onTrial">设置试用</el-radio>
            </el-radio-group>
            <p v-if="trialBlocked" class="note">已付款套餐到期后可设为试用。</p>
          </el-form-item>
          <el-form-item v-if="targetMode === 'TRIAL'" label="试用时长">
            3 天
          </el-form-item>
          <el-form-item v-else label="目标套餐" required>
            <el-select v-model="targetPlan" placeholder="请选择套餐" :disabled="changingPackage">
              <el-option v-for="(label, key) in plans" :key="key" :label="label" :value="key"
                :disabled="hasActivePackage && key === packageTarget.subscription?.planCode" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="targetMode === 'SUBSCRIPTION' && hasActivePackage" label="到期时间">
            {{ time(packageTarget.subscription?.expiresAt) }}
          </el-form-item>
          <el-form-item v-else-if="targetMode === 'SUBSCRIPTION'" label="有效天数" required>
            <el-input-number v-model="targetDays" :min="1" :max="3650" :precision="0" :disabled="changingPackage" />
          </el-form-item>
          <el-form-item label="操作原因" required>
            <el-input v-model="changeReason" type="textarea" :rows="2" maxlength="300" :disabled="changingPackage" />
          </el-form-item>
        </el-form>
        <el-alert v-if="changeError" :title="changeError" type="error" :closable="false" />
      </template>
      <template #footer>
        <el-button :disabled="changingPackage" @click="packageChangeOpen = false">取消</el-button>
        <el-button type="primary" :loading="changingPackage" :disabled="!canChangePackage" @click="savePackageChange">保存套餐</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="extensionOpen" title="手动延长用户套餐" width="min(600px, 95vw)" :close-on-click-modal="false" :close-on-press-escape="!extending" :show-close="!extending">
      <template v-if="extensionTarget"><p><strong>{{ extensionTarget.user.nickname || extensionTarget.user.phone }}</strong> · {{ extensionTarget.user.phone }}</p><el-alert :title="`影响拾个向账户：${extensionTarget.user.tenantName}`" type="info" :closable="false" />
        <el-form class="extension-form" label-position="top"><el-form-item label="延期对象"><el-radio-group v-model="extensionType" :disabled="extending"><el-radio-button value="SUBSCRIPTION">套餐</el-radio-button><el-radio-button value="TRIAL" :disabled="extensionTarget.user.packageStatus === 'ACTIVE'">试用期</el-radio-button></el-radio-group></el-form-item><el-form-item v-if="extensionType === 'SUBSCRIPTION'" label="套餐类型"><el-select v-model="planCode" :disabled="extending || !!extensionTarget.subscription"><el-option v-for="(label,key) in plans" :key="key" :label="label" :value="key" /></el-select><p class="note">{{ extensionTarget.subscription ? '延期沿用现有套餐类型。' : '用户尚未开通套餐，本次将人工开通所选套餐。' }}</p></el-form-item><el-form-item label="延长天数"><el-input-number v-model="days" :min="1" :max="3650" :precision="0" :disabled="extending" /><div class="day-presets"><el-button v-for="value in [7,30,90,365]" :key="value" size="small" :disabled="extending" @click="days=value">{{ value }} 天</el-button></div></el-form-item><el-form-item label="操作原因（必填）"><el-input v-model="reason" type="textarea" rows="3" maxlength="300" show-word-limit :disabled="extending" placeholder="例如：测试延期、客户补偿、线下续期" /></el-form-item></el-form>
        <div class="expiry-review"><p>原到期时间：<strong>{{ time(expectedEnd) }}</strong></p><p>预计延期后：<strong>{{ time(previewEnd) }}</strong></p><span>未到期从原到期时间延长；已到期或新开通从提交时开始。服务端会核对最新到期时间。</span></div><el-alert v-if="extendError" :title="extendError" type="error" :closable="false" />
      </template><template #footer><el-button :disabled="extending" @click="extensionOpen=false">取消</el-button><el-button type="primary" :loading="extending" :disabled="reason.trim().length<2 || !days" @click="confirmExtension">确认延长并记录</el-button></template>
    </el-dialog>
    <el-dialog v-model="adminPhonesOpen" title="管理员权限" width="min(520px, 95vw)"
      :close-on-click-modal="false" :show-close="!grantingPhone" :close-on-press-escape="!grantingPhone" @open="loadAdminPhones">
      <el-alert v-if="adminPhonesError" :title="adminPhonesError" type="error" :closable="false" />
      <el-table :data="adminPhones" v-loading="loadingAdminPhones" max-height="300" empty-text="暂无管理员">
        <el-table-column prop="phone" label="手机号" min-width="125" />
        <el-table-column label="权限" min-width="125">
          <template #default="{ row }">{{ row.canManageAdmins ? '可添加管理员' : '平台管理员' }}</template>
        </el-table-column>
      </el-table>
      <el-form class="admin-phone-form" label-position="top" @submit.prevent="authorizePhone">
        <el-form-item label="新增管理员手机号" :error="grantPhoneError">
          <div class="admin-phone-row">
            <el-input v-model="newAdminPhone" type="tel" inputmode="numeric" maxlength="11" placeholder="输入手机号" :disabled="grantingPhone" />
            <el-button type="primary" native-type="submit" :loading="grantingPhone"
              :disabled="loadingAdminPhones || !/^1[3-9]\d{9}$/.test(newAdminPhone.trim())">添加权限</el-button>
          </div>
        </el-form-item>
      </el-form>
    </el-dialog>
  </main>
</template>
<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { blockPhone, changePackage, deleteAdminUser, getAdminPhones, getAdminPointHistory, grantAdminPhone, type AdminMe, type ChangePackage } from '@/features/admin/adminApi';
import { ledgerItemLabel } from './ledgerBreakdown';
import type { PointLedgerQuery } from '@/features/billing/pointLedger';
import { workspaceAccountLabel } from '@/features/tenant/workspaceApi';
import { adminSession, adminLogout, getAdminOverview, getAdminUsers, getAdminUser, getAdminLogins, getPackageAdjustments, getAdminAudit, extendPackage, type AdminOverview, type AdminPage, type AdminUser, type AdminUserDetail, type AdminLoginLog, type PackageAdjustment, type AdminAudit } from '@/features/admin/adminApi';
import QualificationQueue from './QualificationQueue.vue';
import FinancialReconciliationPanel from './FinancialReconciliationPanel.vue';
import RefundReviewsPanel from './RefundReviewsPanel.vue';
import OrderSupportDesk from './OrderSupportDesk.vue';
import AccountAppealDesk from './AccountAppealDesk.vue';
import PhoneBlacklist from './PhoneBlacklist.vue';
import PointAdjustmentDialog from './PointAdjustmentDialog.vue';
import PointLedgerTable from '@/components/PointLedgerTable.vue';
const router=useRouter();
const plans:Record<string,string>={BASIC:'基础版',PROFESSIONAL:'专业版',FLAGSHIP:'旗舰版'};
const accountStates:Record<string,string>={ACTIVE:'正常',BLOCKED:'已拉黑',SELF_CLOSED:'自主注销'};
const planNames:Record<string,string>={...plans,P0:'体验版',P1:'入门版',P2:'专业版',P3:'高阶版'};
const planName=(code?:string)=>code ? planNames[code] || code : '';
const packageStates={ACTIVE:'正式用户',EXPIRED:'已到期',NONE:'未开通套餐'};
function packageState(user:AdminUser) {
  return user.packageStatus==='ACTIVE'||user.packageStatus==='EXPIRED' ? user.packageStatus : 'NONE';
}
function currentPackage(user:AdminUser) {
  const state=packageState(user);
  return state==='NONE' ? packageStates.NONE : [packageStates[state],planName(user.planCode)].filter(Boolean).join(' · ');
}
const payMethods:Record<string,string>={WECHAT:'微信支付',ADMIN:'管理员人工开通'};
const loginMethods:Record<string,string>={PASSWORD:'密码登录',SMS:'短信登录',LEGACY:'历史登录'};
const actions:Record<string,string>={LOGIN:'管理员登录',LOGOUT:'管理员退出',PASSWORD_CHANGE:'修改管理员密码',PACKAGE_EXTEND:'手动延长套餐',PACKAGE_CHANGE:'修改套餐',QUALIFICATION_REVIEW:'企业资质人工审核',PHONE_BLOCK:'添加黑名单',PHONE_UNBLOCK:'解除拉黑',USER_DELETE:'删除账户'};
actions.ADMIN_PHONE_GRANT = '添加管理员权限';
actions.POINT_ADJUST = '调整积分';
actions.FINANCE_RECONCILIATION = '导入财务对账';
actions.FINANCE_RECON_REVIEW = '记录财务核对结果';
actions.FINANCE_RECON_ASSIGN = '指派财务对账工单';
actions.REFUND_QUOTE_REQUEST = '提交退款报价审批';
actions.REFUND_QUOTE_DECISION = '记录退款报价审批';
actions.REFUND_EXECUTE = '发起原路退款';
actions.REFUND_RECHECK = '重新核对原退款单';
actions.ORDER_SUPPORT_ACTION = '处理订单售后工单';
actions.ORDER_SUPPORT_EXECUTE = '执行已审批售后补偿';
const overviewCards:{key:keyof AdminOverview;label:string}[]=[{key:'users',label:'在册用户'},{key:'selfClosedUsers',label:'自主注销'},{key:'accounts',label:'拾个向账户'},{key:'activePackages',label:'生效套餐'},{key:'unopenedPackages',label:'未开通套餐'},{key:'todayLogins',label:'今日成功登录'}];
const blank=<T,>():AdminPage<T>=>({records:[],total:0,pageNum:1,pageSize:20});
const overview=ref<AdminOverview>(),users=ref(blank<AdminUser>()),logins=ref(blank<AdminLoginLog>()),adjustments=ref(blank<PackageAdjustment>()),audit=ref(blank<AdminAudit>());
const pointsTarget = ref<AdminUser>();
const ledgerTarget = ref<AdminUser>();
const fetchLedgerPage = (query: PointLedgerQuery) => {
  const target = ledgerTarget.value;
  if (!target?.tenantId) return Promise.reject(new Error('拾个向账户不可用'));
  return getAdminPointHistory(target.id, target.tenantId, query);
};
const accountStatus = ref('');
const tab=ref('users'),q=ref(''),status=ref(''),result=ref(''),range=ref<[string,string]>(),page=ref(1),loading=ref(false),error=ref(''),filterUser=ref(''),filterName=ref('');
const total=computed(()=>({users:users.value.total,logins:logins.value.total,adjustments:adjustments.value.total,audit:audit.value.total})[tab.value]||0);
const time=(value?:string|null)=>value?new Date(value).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false}):'—';
const msg=(e:unknown)=>e instanceof Error?e.message:'管理数据暂不可用，请重试';
let loadNumber=0;
async function load(){if(['qualifications','blacklist','finance','refunds','support'].includes(tab.value)){++loadNumber;loading.value=false;error.value='';return;}const n=++loadNumber;loading.value=true;error.value='';const params={pageNum:page.value,pageSize:20};try{const [summary,data]=await Promise.all([getAdminOverview(),tab.value==='users'?getAdminUsers({...params,q:q.value,status:status.value,accountStatus:accountStatus.value}):tab.value==='logins'?getAdminLogins({...params,q:q.value,result:result.value,userId:filterUser.value,from:range.value?.[0],to:range.value?.[1]}):tab.value==='adjustments'?getPackageAdjustments({...params,userId:filterUser.value}):getAdminAudit(params)]);if(n!==loadNumber)return;overview.value=summary;if(tab.value==='users')users.value=data as AdminPage<AdminUser>;else if(tab.value==='logins')logins.value=data as AdminPage<AdminLoginLog>;else if(tab.value==='adjustments')adjustments.value=data as AdminPage<PackageAdjustment>;else audit.value=data as AdminPage<AdminAudit>;}catch(e){if(n===loadNumber)error.value=msg(e);}finally{if(n===loadNumber)loading.value=false;}}
function search(){page.value=1;void load();}
function changeAccountStatus() {
  if (accountStatus.value === 'SELF_CLOSED') status.value = '';
  search();
}
function tabChanged(){page.value=1;q.value='';accountStatus.value='';status.value='';result.value='';range.value=undefined;if(!['logins','adjustments'].includes(tab.value)){filterUser.value='';filterName.value='';}void load();}
watch(tab,tabChanged);
function clearUserFilter(){filterUser.value='';filterName.value='';search();}
const selectedId=ref(''),detail=ref<AdminUserDetail>(),detailLoading=ref(false),detailError=ref(''),detailLogins=ref(blank<AdminLoginLog>()),detailAdjustments=ref(blank<PackageAdjustment>());
let detailNumber=0;
async function openUser(id:string){selectedId.value=id;detail.value=undefined;detailLogins.value=blank();detailAdjustments.value=blank();await loadDetail(id);}
async function loadDetail(id:string){const n=++detailNumber;detailLoading.value=true;detailError.value='';try{const [value,logs,history]=await Promise.all([getAdminUser(id),getAdminLogins({userId:id,pageNum:1,pageSize:10}),getPackageAdjustments({userId:id,pageNum:1,pageSize:10})]);if(n===detailNumber&&selectedId.value===id){detail.value=value;detailLogins.value=logs;detailAdjustments.value=history;}}catch(e){if(n===detailNumber)detailError.value=msg(e);}finally{if(n===detailNumber)detailLoading.value=false;}}
function closeUser(){detailNumber++;selectedId.value='';detail.value=undefined;}
const moderating = ref(false);
async function moderateUser(user: AdminUser, deleting: boolean) {
  if (moderating.value) return;
  moderating.value = true;
  const title = deleting ? '删除账户' : '拉黑手机号';
  const description = deleting
    ? `删除 ${user.phone} 的账户后，该账户无法恢复，手机号将保留，历史记录可供审计。`
    : `拉黑 ${user.phone} 后，将禁止注册和登录，已有会话也会失效。`;
  try {
    const { value } = await ElMessageBox.prompt(description, title, {
      confirmButtonText: deleting ? '确认删除' : '确认拉黑',
      cancelButtonText: '取消',
      confirmButtonClass: 'el-button--danger',
      closeOnClickModal: false,
      inputPlaceholder: '请输入操作原因',
      inputValidator: (value: string) => {
        const length = value?.trim().length ?? 0;
        return length >= 2 && length <= 300 || '请填写2至300字的操作原因';
      },
    });
    if (deleting) await deleteAdminUser(user.id, value.trim());
    else await blockPhone(user.phone, value.trim(), user.id);
    ElMessage.success(deleting ? '账户已删除' : '已加入黑名单');
    if (deleting && selectedId.value === user.id) closeUser();
    if (deleting && users.value.records.length === 1 && page.value > 1) page.value--;
    await load();
  } catch (error) {
    if (error instanceof Error) ElMessage.error(msg(error));
  } finally {
    moderating.value = false;
  }
}
function showUserRecords(target:string,user:AdminUser){filterUser.value=user.id;filterName.value=user.phone;closeUser();if(tab.value!==target)tab.value=target;else search();}
function adjustmentAction(row: PackageAdjustment) {
  if (row.type === 'TRIAL_START') return `开启试用 ${row.days} 天`;
  if (row.type === 'TRIAL_CONVERT') return `转为正式用户 · ${row.days} 天`;
  if (row.type === 'PLAN_CHANGE') return row.days ? `人工开通 ${row.days} 天` : '切换套餐';
  return `延长 ${row.days} 天`;
}
const packageChangeOpen = ref(false), openingChange = ref(false), changingPackage = ref(false);
const packageTarget = ref<AdminUserDetail>(), targetPlan = ref(''), targetDays = ref<number | undefined>(30);
const targetMode = ref<ChangePackage['mode']>('SUBSCRIPTION');
const changeReason = ref(''), changeError = ref(''), changeRequestId = ref('');
const hasActivePackage = computed(() => packageTarget.value?.user.packageStatus === 'ACTIVE');
const onTrial = computed(() => !hasActivePackage.value && packageTarget.value?.trial?.status === 'TRIAL');
const trialBlocked = computed(() => hasActivePackage.value && packageTarget.value?.subscription?.paidThisPeriod === true);
const canChangePackage = computed(() => !!packageTarget.value?.user.tenantId && changeReason.value.trim().length >= 2
  && (targetMode.value === 'TRIAL'
    ? !onTrial.value && !trialBlocked.value
    : !!targetPlan.value && (hasActivePackage.value ? targetPlan.value !== packageTarget.value.subscription?.planCode : !!targetDays.value)));
watch([targetMode, targetPlan, targetDays, changeReason], () => {
  changeRequestId.value = crypto.randomUUID();
  changeError.value = '';
});
async function openPackageChange(user: AdminUser) {
  if (!user.tenantId || openingChange.value || changingPackage.value) return;
  openingChange.value = true;
  try {
    const target = await getAdminUser(user.id, user.tenantId);
    packageTarget.value = target;
    targetMode.value = 'SUBSCRIPTION';
    targetPlan.value = target.user.planCode ?? '';
    targetDays.value = 30;
    changeReason.value = '';
    changeError.value = '';
    changeRequestId.value = crypto.randomUUID();
    packageChangeOpen.value = true;
  } catch (error) { ElMessage.error(msg(error)); }
  finally { openingChange.value = false; }
}
async function savePackageChange() {
  const target = packageTarget.value;
  if (changingPackage.value || !canChangePackage.value || !target?.user.tenantId) return;
  changingPackage.value = true;
  changeError.value = '';
  try {
    await changePackage(target.user.id, {
      requestId: changeRequestId.value,
      tenantId: target.user.tenantId,
      mode: targetMode.value,
      planCode: targetMode.value === 'SUBSCRIPTION' ? targetPlan.value : null,
      days: targetMode.value === 'SUBSCRIPTION' && !hasActivePackage.value ? targetDays.value ?? null : null,
      expectedUpdatedAt: target.subscription?.updatedAt ?? null,
      expectedTrialEnd: target.trial?.expiresAt ?? null,
      reason: changeReason.value.trim(),
    });
    packageChangeOpen.value = false;
    ElMessage.success('套餐已更新');
    await load();
    if (selectedId.value === target.user.id) await loadDetail(target.user.id);
  } catch (error) { changeError.value = msg(error); }
  finally { changingPackage.value = false; }
}
const extensionOpen=ref(false),extensionTarget=ref<AdminUserDetail>(),openingExtension=ref(false),extensionType=ref<'TRIAL'|'SUBSCRIPTION'>('TRIAL'),planCode=ref('PROFESSIONAL'),days=ref(30),reason=ref(''),requestId=ref(''),extending=ref(false),extendError=ref('');
const expectedEnd=computed(()=>extensionType.value==='TRIAL'?extensionTarget.value?.trial?.expiresAt||null:extensionTarget.value?.subscription?.expiresAt||null);
const previewEnd=computed(()=>extensionTarget.value?new Date(Math.max(Date.now(),expectedEnd.value?Date.parse(expectedEnd.value):0)+(days.value||0)*86400000).toISOString():null);
watch([extensionType,planCode,days,reason],()=>{requestId.value=crypto.randomUUID();});
async function openExtend(id:string){if(openingExtension.value||extending.value)return;openingExtension.value=true;try{const value=await getAdminUser(id);if(!value.user.tenantId){ElMessage.warning('该用户尚未创建拾个向账户');return;}extensionTarget.value=value;extensionType.value=value.trial && value.user.packageStatus!=='ACTIVE' && (!value.subscription || value.trial.status==='TRIAL')?'TRIAL':'SUBSCRIPTION';planCode.value=value.subscription?.planCode||'PROFESSIONAL';days.value=30;reason.value='';extendError.value='';requestId.value=crypto.randomUUID();extensionOpen.value=true;}catch(e){ElMessage.error(msg(e));}finally{openingExtension.value=false;}}
async function confirmExtension(){if(extending.value||!extensionTarget.value||reason.value.trim().length<2||!days.value)return;const id=extensionTarget.value.user.id;extending.value=true;extendError.value='';try{await extendPackage(id,{requestId:requestId.value,type:extensionType.value,planCode:extensionType.value==='SUBSCRIPTION'?planCode.value:undefined,days:days.value,expectedEnd:expectedEnd.value,reason:reason.value.trim()});extensionOpen.value=false;ElMessage.success('套餐已延长，操作记录已保存');await load();if(selectedId.value===id)await loadDetail(id);}catch(e){extendError.value=msg(e);}finally{extending.value=false;}}
const loggingOut=ref(false);
async function logout(){loggingOut.value=true;try{await adminLogout();}catch{}finally{loggingOut.value=false;await router.replace('/admin/login');}}
const adminPhonesOpen = ref(false), adminPhones = ref<AdminMe[]>([]);
const newAdminPhone = ref(''), adminPhonesError = ref(''), grantPhoneError = ref('');
const loadingAdminPhones = ref(false), grantingPhone = ref(false);
watch(newAdminPhone, () => { grantPhoneError.value = ''; });
async function loadAdminPhones() {
  if (loadingAdminPhones.value) return;
  newAdminPhone.value = '';
  adminPhonesError.value = '';
  grantPhoneError.value = '';
  loadingAdminPhones.value = true;
  try { adminPhones.value = await getAdminPhones(); }
  catch (err) { adminPhonesError.value = msg(err); }
  finally { loadingAdminPhones.value = false; }
}
async function authorizePhone() {
  const phone = newAdminPhone.value.trim();
  if (grantingPhone.value || loadingAdminPhones.value || !/^1[3-9]\d{9}$/.test(phone)) return;
  grantingPhone.value = true;
  grantPhoneError.value = '';
  try {
    adminPhones.value.push(await grantAdminPhone(phone));
    newAdminPhone.value = '';
    ElMessage.success('管理员权限已添加');
  } catch (err) { grantPhoneError.value = msg(err); }
  finally { grantingPhone.value = false; }
}
onMounted(load);
</script>
<style scoped>
.admin-header .brand img { vertical-align: middle; margin-right: 4px; }
.ledger-workspace{margin:0 0 16px;color:#777b95}
.admin-phone-form{margin-top:20px}.admin-phone-row{display:flex;gap:10px;width:100%}.admin-phone-row .el-input{min-width:0}
.admin-console{min-height:100dvh;background:#f6f7fb;color:#222943}.admin-header{display:flex;justify-content:space-between;align-items:center;gap:20px;background:#fff;border-bottom:1px solid #e6e8f1;padding:22px 36px}.admin-header>div:first-child{display:flex;gap:16px;align-items:center;flex-wrap:wrap}.brand{font-weight:750;color:#5b55ef;font-size:22px}.admin-header h1{font-size:20px;margin:0}.admin-only{font-size:12px;padding:5px 8px;background:#eeedff;color:#625dea;border-radius:5px}.header-actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.header-actions>span{font-size:13px;color:#667088;margin-right:10px}.admin-content{max-width:1680px;margin:auto;padding:28px 36px}.overview{display:grid;grid-template-columns:repeat(6,1fr);gap:16px;margin-bottom:24px}.overview article{border:1px solid #e6e8f1;background:#fff;border-radius:12px;padding:22px}.overview span{display:block;font-size:13px;color:#768096}.overview strong{display:block;font-size:27px;margin-top:12px}.admin-panel{padding:24px;border-radius:12px;border:1px solid #e6e8f1;background:#fff}.filters{display:flex;align-items:center;flex-wrap:wrap;gap:12px;margin:6px 0 20px}.filters>.el-input{width:min(340px,100%)}.filters>.el-select{width:190px}.filter-hint,.note{font-size:12px;color:#758096;line-height:1.8}.admin-console :deep(.el-table small){display:block;font-size:12px;color:#8590a2;line-height:1.7;overflow-wrap:anywhere}.admin-console :deep(.el-table strong){font-weight:600}.admin-pagination{justify-content:flex-end;overflow:auto;margin-top:24px}.plan-name{margin-left:8px;font-size:13px}.user-detail{min-height:160px}.detail-heading{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:22px}.detail-heading h2{font-size:22px;margin:0}.detail-heading p{font-size:13px;color:#758096}.user-detail h3{font-size:15px;margin:26px 0 14px}.user-detail h3>.el-button{margin-left:14px}.user-detail :deep(.el-descriptions__content){overflow-wrap:anywhere}.extension-form{margin-top:22px}.extension-form .note{width:100%;margin:6px 0 0}.day-presets{display:flex;gap:8px;margin-left:15px;flex-wrap:wrap}.day-presets .el-button+.el-button{margin-left:0}.expiry-review{padding:12px 16px;background:#f6f6fc;border-radius:8px;margin:15px 0}.expiry-review p{font-size:13px;margin:5px 0}.expiry-review span{display:block;font-size:12px;color:#758096;line-height:1.8;margin-top:10px}@media(max-width:900px){.admin-header{padding:20px;align-items:flex-start;flex-direction:column}.admin-content{padding:20px}.overview{grid-template-columns:repeat(3,1fr)}}@media(max-width:540px){.admin-header,.admin-content{padding:16px}.admin-header h1{font-size:17px}.admin-panel{padding:16px}.overview{grid-template-columns:repeat(2,1fr);gap:10px}.overview article{padding:16px}.filters{align-items:stretch}.filters>.el-input,.filters>.el-select{width:100%}.header-actions>span{width:100%;margin:0}.detail-heading{align-items:flex-start;flex-direction:column}.day-presets{width:100%;margin:12px 0 0}.admin-pagination{justify-content:flex-start}.user-detail :deep(.el-descriptions__label){white-space:normal}}
</style>
