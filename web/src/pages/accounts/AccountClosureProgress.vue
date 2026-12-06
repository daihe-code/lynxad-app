<template>
  <main class="flex min-h-screen items-center justify-center bg-background px-5 py-12 text-foreground">
    <section class="w-full max-w-md rounded-2xl border border-border bg-card p-6 shadow-sm">
      <h1 class="text-xl font-semibold">注销进度</h1>
      <p v-if="error" class="my-4 text-destructive" role="alert">{{ error }}</p>
      <p v-else-if="progress" class="my-4" role="status">{{ closureStatus(progress) }}</p>
      <p v-else class="my-4" role="status">正在查询…</p>
      <div class="flex flex-wrap gap-4">
        <button v-if="key && progress?.status !== 'COMPLETED'" type="button" class="text-primary" :disabled="busy" @click="load">刷新进度</button>
        <router-link class="text-primary" :to="canReturn ? '/accounts' : '/login'">{{ canReturn ? '返回账户管理' : '返回登录页' }}</router-link>
      </div>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed,onMounted,ref } from 'vue';
import { useUserStore } from '@/stores/user';
import { closureStatus,getClosureProgress,savedClosure,type ClosureProgress } from '@/features/tenant/accountClosureApi';
import { requestFailure } from '@/api/apiErrors';
const user = useUserStore();
const key = savedClosure();
const progress = ref<ClosureProgress>(), busy = ref(false), error = ref('');
const canReturn = computed(() => user.isLoggedIn && progress.value?.status !== 'COMPLETED');
async function load() {
  if (!key || (user.me && user.me.userId !== key.userId)) { error.value = '此浏览器标签页没有当前账号的有效进度凭证。'; return; }
  busy.value = true; error.value = '';
  try {
    progress.value = await getClosureProgress(key);
    if (progress.value.status === 'COMPLETED' && user.me?.userId === key.userId) user.clearLocalSession();
  } catch (err) { error.value = requestFailure(err).message; }
  finally { busy.value = false; }
}
onMounted(load);
</script>
