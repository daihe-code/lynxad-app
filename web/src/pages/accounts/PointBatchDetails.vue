<template>
  <AccountModal :title="task ? '积分使用详情' : '积分批次详情'" expanded @close="emit('close')">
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
      <template v-if="task">
        <h3>{{ task.name }} · {{ pointTaskTypes(task) }}</h3>
        <small class="btable__note task-ref">{{ detail.taskKey }}</small>
        <dl class="point-facts">
          <div><dt>广告账户</dt><dd>{{ pointTaskAccount(task) }}</dd></div>
          <div><dt>使用人</dt><dd>{{ task.actor }}</dd></div>
          <div><dt>任务状态</dt><dd>{{ pointStatuses[task.status] }}</dd></div>
          <div><dt>实际已使用</dt><dd>{{ task.used }} 积分</dd></div>
          <div v-if="detail.quoted"><dt>原报价上限</dt><dd>{{ detail.quoted }} 积分</dd></div>
          <div v-if="detail.reserved === '0'"><dt>结算方式</dt><dd>交付后扣分</dd></div>
          <div v-else-if="detail.reserved"><dt>开始时暂占</dt><dd>{{ detail.reserved }} 积分</dd></div>
          <div v-if="detail.reserved !== '0'"><dt>当前暂占 / 已释放</dt><dd>{{ detail.held }} / {{ detail.released ?? '—' }} 积分</dd></div>
          <div v-if="detail.rateVersion"><dt>费率版本</dt><dd :title="detail.rateVersion">{{ detail.rateVersion.slice(0,16) }}</dd></div>
        </dl>
        <p v-if="detail.items?.length" class="point-breakdown">
          <span v-for="item in detail.items" :key="item.unit"><template v-if="item.unit === 'happywan_points'">HappyWan 视频（含实际参考输入） {{ item.points }} 积分</template><template v-else-if="item.unit === 'narration'">旁白语音合成 {{ item.points }} 积分</template><template v-else>{{ item.quantity }} {{ units[item.unit] || '单位' }} × {{ item.unitPoints }} 积分 = {{ item.points }} 积分</template></span>
        </p>
      </template>
      <p v-if="detail.state==='HELD'">{{ detail.reserved==='0'?'待结算，未扣分。':'当前暂占 '+detail.held }}</p>
      <p v-else-if="detail.state==='RELEASED'">{{ detail.reserved==='0'?'任务已结束，未扣分。':'已释放暂占，未扣分。' }}</p>
      <p v-else>{{ detail.state==='REFUNDED'?'原入账（已退回）':'实际入账' }} {{ detail.charged ?? '未记录' }}<span v-if="detail.debt!=='0'"> · 尚欠 {{ detail.debt }}</span></p>
      <div v-if="task" class="task-times">
        <h3>积分流水</h3>
        <p v-if="task.submittedAt">提交 · {{ pointTaskTime(task.submittedAt) }}</p>
        <p v-if="task.postedAt">入账 · {{ pointTaskTime(task.postedAt) }}</p>
        <p v-if="detail.reserved!=='0'">释放暂占不等于退款。过期批次的释放金额不会再计入可用积分。</p>
        <p v-else-if="Number(detail.debt)>0">下次充值将优先抵扣欠分，未还清的部分继续保留。</p>
      </div>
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

import type { PointTaskRow } from '@/features/billing/pointTaskReportApi';
import { pointStatuses,pointTaskAccount,pointTaskTime,pointTaskTypes } from '@/features/billing/pointTaskReportFormat';

const units:Record<string,string>={video_second:'秒视频',image_unit:'张图片',remake_720p_second:'秒 720p 复刻',remake_1080p_second:'秒 1080p 复刻',recommendation:'次组合推荐',title:'条标题'};
const props=defineProps<{ task?: PointTaskRow; focusBatch?: string }>();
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
.point-facts{margin:14px 0;padding:12px 16px;border-radius:10px;background:var(--el-fill-color-light);font-size:14px}
.point-facts div{display:flex;justify-content:space-between;gap:16px;padding:5px 0}
.point-facts dt,.task-times{color:var(--el-text-color-secondary)}
.point-facts dd{overflow-wrap:anywhere;text-align:right}
.point-breakdown span{display:block;color:var(--el-color-primary);margin:5px 0}
.task-times{font-size:13px;margin-top:10px;line-height:1.8}
.point-batch-group{margin:16px 0}.point-batch-group h3{font-weight:600;margin:0 0 6px}.point-batch-group table{width:100%}.task-ref{overflow-wrap:anywhere}
.point-batch-highlight{background:var(--el-color-warning-light-9)}
</style>
