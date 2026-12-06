<template>
  <AccountModal :title="task ? '任务扣分明细' : '积分批次详情'" expanded @close="emit('close')">
    <p v-if="loading" role="status">正在加载积分批次…</p>
    <p v-else-if="error" class="account-error" role="alert">{{ error }} <button type="button" class="link-act" @click="load">重试</button></p>
    <div v-else-if="wallet" ref="walletList">
      <p>可用 {{ wallet.available }} · 暂占 {{ wallet.held }}<span v-if="wallet.debt !== '0'"> · 欠分 {{ wallet.debt }}</span></p>
      <p v-if="wallet.heldWithoutBatch !== '0'" class="acct-hint">另有 {{ wallet.heldWithoutBatch }} 积分暂占未记录批次。</p>
      <section v-for="group in pointBatchGroups(wallet.batches)" :key="group.source" class="point-batch-group">
        <h3>{{ group.label }}</h3>
        <p v-if="!group.items.length" class="acct-hint">暂无批次</p>
        <div v-else class="overflow-x-auto">
          <table class="btable">
            <thead><tr><th scope="col">批次</th><th scope="col">发放</th><th scope="col">可用</th><th scope="col">暂占</th><th scope="col">到期时间</th></tr></thead>
            <tbody><tr v-for="row in group.items" :key="row.id" :class="{ 'point-batch-highlight': focusBatch===row.id }" :data-focused="focusBatch===row.id || undefined">
              <td><span :title="row.id">{{ row.id.slice(0, 12) }}</span></td><td>{{ row.issued }}</td><td>{{ row.available }}</td><td>{{ row.held }}</td>
              <td class="account-nowrap">{{ pointBatchExpiry(row.expiresAt,row.expired) }}</td>
            </tr></tbody>
          </table>
        </div>
      </section>
    </div>
    <template v-else-if="detail">
      <p v-if="task">{{ task.name }} <span class="btable__note task-ref">{{ detail.taskKey }}</span></p>
      <p v-if="detail.state==='HELD'">当前暂占 {{ detail.held }}</p>
      <p v-else-if="detail.state==='RELEASED'">已释放暂占，未扣分。</p>
      <p v-else>{{ detail.state==='REFUNDED'?'原入账（已退回）':'实际入账' }} {{ detail.charged ?? '未记录' }}<span v-if="detail.debt!=='0'"> · 尚欠 {{ detail.debt }}</span></p>
      <p v-if="detail.legacy" class="acct-hint">这条历史任务原扣分没有完整的批次记录，只显示账本中可查的分摊。</p>
      <p v-if="detail.heldWithoutBatch!=='0'" class="acct-hint">{{ detail.heldWithoutBatch }} 积分暂占未记录批次。</p>
      <p v-if="detail.chargedWithoutBatch && detail.chargedWithoutBatch!=='0'" class="acct-hint">{{ detail.chargedWithoutBatch }} 积分没有对应的批次记录。</p>
      <div v-if="detail.batches.length" class="point-batch-group overflow-x-auto">
        <table class="btable">
          <thead><tr><th scope="col">来源 / 批次</th><th scope="col">用途</th><th scope="col">当前暂占</th><th scope="col">{{ detail.state==='REFUNDED'?'原扣分':'实扣' }}</th><th scope="col">到期未回可用</th><th scope="col">到期时间</th></tr></thead>
          <tbody><tr v-for="row in detail.batches" :key="row.batchId">
            <td>{{ pointBatchSources[row.source] }}<span class="btable__note" :title="row.batchId">{{ row.batchId.slice(0, 12) }}</span></td>
            <td>{{ pointSplitOrder(row,detail.state) }}</td><td>{{ row.held }}</td><td>{{ row.charged }}</td><td>{{ row.expiredReturn }}</td>
            <td class="account-nowrap">{{ pointBatchExpiry(row.expiresAt) }}</td>
          </tr></tbody>
        </table>
      </div>
      <p v-else class="acct-hint">暂无可核对的批次分摊</p>
    </template>
    <template #footer><button type="button" class="btn-modal-primary" @click="emit('close')">关闭</button></template>
  </AccountModal>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { taskPointBatches,walletPointBatches,type PointTaskBatches,type WalletBatches } from '@/features/billing/pointBatchApi';
import { pointBatchExpiry,pointBatchGroups,pointBatchSources,pointSplitOrder } from '@/features/billing/pointBatchFormat';
import AccountModal from './AccountModal.vue';

const props=defineProps<{ task?: { id: string; name: string }; focusBatch?: string }>();
const emit=defineEmits<{ close: [] }>();
const user=useUserStore();
const principal=()=>[user.me?.tenantId,user.me?.userId,user.me?.memberRole,user.me?.memberRoles?.join(',')].join('/');
const wallet=ref<WalletBatches>(),detail=ref<PointTaskBatches>(),loading=ref(true),error=ref('');
const walletList=ref<HTMLElement>();
let active: AbortController | undefined;
async function load(){
  active?.abort();const controller=new AbortController();active=controller;
  const scope=principal(); const task=props.task?.id;
  loading.value=true;error.value='';wallet.value=undefined;detail.value=undefined;
  try {
    if(task) {
      const result=await taskPointBatches(task,controller.signal);
      if(!controller.signal.aborted&&scope===principal()&&task===props.task?.id&&result.taskId===task)detail.value=result;
    } else {
      const result=await walletPointBatches(controller.signal);
      if(!controller.signal.aborted&&scope===principal()&&!props.task)wallet.value=result;
    }
  } catch(cause) {
    if(!controller.signal.aborted&&scope===principal())error.value=requestFailure(cause).message;
  } finally {if(active===controller)loading.value=false;}
}
watch(principal,()=>{active?.abort();emit('close');});
watch(()=>props.task?.id,()=>{void load();});
watch([wallet,()=>props.focusBatch],async()=>{
  if(!props.focusBatch||!wallet.value)return;
  await nextTick();walletList.value?.querySelector('[data-focused="true"]')?.scrollIntoView({block:'nearest'});
});
onMounted(()=>{void load();});
onBeforeUnmount(()=>active?.abort());
</script>

<style scoped>
.point-batch-group{margin:16px 0}.point-batch-group h3{font-weight:600;margin:0 0 6px}.point-batch-group table{width:100%}.task-ref{overflow-wrap:anywhere}
.point-batch-highlight{background:var(--el-color-warning-light-9)}
</style>
