<template>
  <div class="av4-progress">
    <header class="progress-header">
      <router-link class="av4-inline" to="/" aria-label="拾个向 · 返回首页"><img src="/shigexiang-logo.svg" alt="" width="32" height="32">拾个向</router-link>
      <span class="av4-muted">{{ canReturn?user.me?.nickname || '已登录':'未登录' }}</span>
    </header>
    <div class="progress-layout">
      <aside class="progress-sidebar"><div class="av4-inline"><span class="av4-icon"><AccountIcon name="grid" /></span><strong>账户管理</strong></div><p class="av4-callout">注销申请处理结果</p></aside>
      <main class="progress-main av4-stack">
        <div><h1>{{ completed?'注销完成':'注销申请处理结果' }}</h1><p class="av4-muted">本人身份与关联业务的处理结果分别展示。</p></div>
        <AccountClosureSteps :step="3" />
        <section class="av4-card av4-stack">
          <h2>{{ completed?'本人账号已注销':'本人账号注销进度' }}</h2>
          <p v-if="error" class="av4-error" role="alert">{{ error }}</p>
          <div v-else-if="progress" class="progress-center" role="status">
            <span class="av4-icon" :class="{'progress-ok':completed}"><AccountIcon :name="completed?'check':'clock'" /></span>
            <h3>{{ completed?'注销完成':progress.status==='PENDING_APPROVAL'?'请重新核验本人':'申请状态' }}</h3>
            <p class="av4-muted">{{ closureStatus(progress) }}</p>
          </div>
          <p v-else role="status" class="av4-muted">正在查询…</p>
          <dl v-if="progress" class="av4-kv">
            <div><dt>申请编号</dt><dd>{{ progress.id }}</dd></div>
            <div><dt>本人身份</dt><dd>{{ completed?'已注销':'未注销' }}</dd></div>
            <div><dt>最近更新</dt><dd>{{ time(progress.updatedAt) }}</dd></div>
          </dl>
          <template v-if="progress">
            <div class="av4-callout"><AccountIcon name="sparkle" />必要业务记录按规则保留；未完成任务按原服务和实际回执核对。</div>
            <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" />平台广告不会自动暂停。注销后重新注册不会自动恢复原账号、积分或广告账户绑定。</div>
          </template>
          <div class="av4-actions">
            <button v-if="key && !completed" type="button" class="av4-button" :disabled="busy" @click="load">刷新进度</button>
            <router-link class="av4-button" :to="canReturn?accountSecurityPath:'/login'">{{ canReturn?'返回个人信息与安全':'返回登录页' }}</router-link>
          </div>
        </section>
      </main>
    </div>
    <AppFooter />
  </div>
</template>

<script setup lang="ts">
import { computed,onMounted,ref } from 'vue';
import AppFooter from "@/components/AppFooter.vue";
import { useUserStore } from '@/stores/user';
import { closureStatus,getClosureProgress,savedClosure,type ClosureProgress } from '@/features/tenant/accountClosureApi';
import { requestFailure } from '@/api/apiErrors';
import { accountSecurityPath } from '@/features/tenant/accountNavigation';
import AccountClosureSteps from './AccountClosureSteps.vue';
import AccountIcon from './AccountIcon.vue';
import { time } from './accountFormat';
import './account-v4.css';
const user = useUserStore();
const key = ref(savedClosure());
const progress = ref<ClosureProgress>(), busy = ref(false), error = ref('');
const completed = computed(()=>progress.value?.status==='COMPLETED');
const canReturn = computed(() => user.isLoggedIn && progress.value?.status !== 'COMPLETED');
async function load() {
  const current = key.value;
  if (!current || (user.me && user.me.userId !== current.userId)) {
    key.value = null;
    error.value = '此浏览器标签页没有当前账号的有效进度凭证。';
    return;
  }
  busy.value = true; error.value = '';
  try {
    progress.value = await getClosureProgress(current);
    if (progress.value.status === 'COMPLETED' && user.me?.userId === current.userId) user.clearLocalSession();
  } catch (err) { error.value = requestFailure(err).message; }
  finally {
    if (savedClosure()?.id !== current.id) key.value = null;
    busy.value = false;
  }
}
onMounted(load);
</script>
<style scoped>
.av4-progress { background: var(--av4-bg); min-height: 100dvh; display: flex; flex-direction: column; }
.progress-header { min-height: 56px; padding: 0 22px; display: flex; align-items: center; justify-content: space-between; background: var(--av4-card); border-bottom: 1px solid var(--av4-line); }
.progress-header a { color: var(--av4-ink); font-size: 17px; font-weight: 650; }
.progress-layout { display: grid; grid-template-columns: clamp(165px,13vw,208px) minmax(0,1fr); flex: 1; }
.progress-sidebar { background: var(--av4-card); padding: 24px 12px; border-right: 1px solid var(--av4-line); }
.progress-main { padding: 26px clamp(16px,3.5vw,52px) 42px; align-content: start; }
.progress-main h1 { margin: 0; font-size: 24px; }
.progress-center { padding: 44px 12px; text-align: center; display: grid; justify-items: center; gap: 9px; }
.progress-center .av4-icon { border-radius: 50%; width: 44px; height: 44px; }
.progress-ok { color: var(--av4-ok); background: var(--av4-ok-bg); }
@media(max-width:750px){.progress-layout{grid-template-columns:1fr}.progress-sidebar{display:none}}
</style>
