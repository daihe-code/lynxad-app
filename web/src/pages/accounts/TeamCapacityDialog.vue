<template>
  <AccountModal title="成员名额已满" description="套餐人数包含所有者，验证手机号不会预留成员名额。" @close="emit('close')">
    <div class="av4-stack">
      <p v-if="duringJoin" class="av4-error" role="alert">名额已用完，本次未添加成员。请在释放名额后重新验证。</p>
      <dl class="av4-kv">
        <div><dt>当前团队</dt><dd>{{ workspaceName }}</dd></div>
        <div><dt>当前套餐</dt><dd>{{ user.me?.displayPlanName || '—' }}</dd></div>
        <div v-if="directory"><dt>有效成员</dt><dd>{{ directory.used+1 }} / {{ directory.limit+1 }} 人</dd></div>
      </dl>
      <div class="av4-callout">停用不再协作的成员可释放成员名额，其广告账户仍需停服、核实及交接。增购积分不会增加成员数。</div>
      <p v-if="!owner">请联系所有者调整套餐。</p>
    </div>
    <template #footer>
      <button type="button" class="av4-button" @click="emit('close')">返回</button>
      <router-link v-if="owner" class="av4-button av4-button--primary" to="/subscription">查看套餐</router-link>
    </template>
  </AccountModal>
</template>
<script setup lang="ts">
import { useUserStore } from '@/stores/user';
import type { WorkspaceDirectory } from '@/features/tenant/workspaceApi';
import AccountModal from './AccountModal.vue';
defineProps<{owner:boolean;workspaceName:string;directory?:WorkspaceDirectory;duringJoin?:boolean}>();
const emit=defineEmits<{close:[]}>();
const user=useUserStore();
</script>
