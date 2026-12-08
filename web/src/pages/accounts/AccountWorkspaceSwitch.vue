<template>
  <el-dialog :model-value="true" title="切换个人或团队" width="min(480px, calc(100vw - 32px))"
    append-to-body :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @close="emit('close')">
    <div class="switch-account-list">
      <el-button v-for="space in spaces" :key="space.tenantId" :disabled="busy || space.tenantId===user.me?.tenantId"
        @click="choose(space.tenantId)">{{ space.name }} · {{ space.tenantId===user.me?.tenantId?'当前服务':teamRoleLabel(space.role) }}</el-button>
      <p v-if="!spaces.length">暂无其他可用服务</p>
      <p v-if="error" role="alert">{{ error }}</p>
    </div>
  </el-dialog>
</template>
<script setup lang="ts">
import { ref } from 'vue';
import { useUserStore } from '@/stores/user';
import { useAccountWorkspaces } from '@/features/tenant/useAccountWorkspaces';
import { teamRoleLabel } from '@/features/tenant/accountNavigation';
import { requestFailure } from '@/api/apiErrors';
const user=useUserStore(), {spaces,change}=useAccountWorkspaces(), emit=defineEmits<{close:[]}>();
const busy=ref(false),error=ref('');
async function choose(id:string) {
  if(busy.value)return;
  busy.value=true;error.value='';
  try{await change(id);}catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
</script>
<style scoped>
.switch-account-list { display: grid; gap: 10px; }
.switch-account-list .el-button { margin: 0; justify-content: flex-start; min-height: 40px; }
</style>
