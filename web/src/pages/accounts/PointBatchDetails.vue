<template>
  <AccountModal :class="{ 'billing-dialog billing-dialog--wide': task }" :description="task ? detail?.taskKey || task.taskKey : undefined"
    :title="task ? '积分使用详情' : '积分批次详情'" expanded @close="emit('close')">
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
        <dl class="dialog-facts summary">
          <div><dt>业务任务</dt><dd>{{ task.name }}</dd></div>
          <div><dt>广告账户</dt><dd>{{ pointTaskAccount(task) }}</dd></div>
          <div><dt>使用人</dt><dd>{{ task.actor }}</dd></div>
          <div><dt>任务状态</dt><dd><span class="task-status" :class="{ completed: task.status==='COMPLETED' }">{{ pointStatuses[task.status] }}</span></dd></div>
        </dl>
        <dl class="dialog-facts usage">
          <div><dt>确认的服务规格</dt><dd>{{ specification || pointTaskTypes(task) }}</dd></div>
          <div><dt>最高扣分上限</dt><dd>{{ count(detail.quoted) }} 积分</dd></div>
          <div><dt>实际已使用</dt><dd>{{ count(detail.charged ?? task.used) }} 积分</dd></div>
          <div><dt>暂占中 / 已退回</dt><dd>{{ count(detail.held) }} / {{ count(task.returned) }} 积分</dd></div>
          <div><dt>积分来源</dt><dd>{{ sources || (detail.state==='HELD' ? '待结算' : '未记录批次') }}</dd></div>
          <div><dt>计费版本</dt><dd>{{ detail.rateVersion || '未记录' }}</dd></div>
          <div v-if="Number(detail.debt)>0"><dt>尚欠积分</dt><dd>{{ count(detail.debt) }} 积分</dd></div>
        </dl>
        <p class="dialog-note">同一项生成只扣一次积分。{{ prepaid ? '开始时先预留，完成后按实际用量扣分，多余部分自动退回；失败部分不收费。' : '不预扣、不冻结，按实际交付用量扣分；未交付不扣分。' }}</p>
        <h3 class="timeline-title">积分流水</h3>
        <ol class="point-timeline">
          <li>
            <b>{{ prepaid ? '开始生成，预留　'+count(detail.reserved)+' 积分' : '提交任务' }}</b>
            <p>{{ task.submittedAt ? pointTaskTime(task.submittedAt)+' · ' : '' }}使用确认时的规格与费率</p>
          </li>
          <li v-if="detail.state==='HELD'"><b>{{ prepaid ? '当前暂占　'+count(detail.held)+' 积分' : '待结算，未扣分' }}</b></li>
          <li v-else-if="detail.state==='RELEASED'"><b>任务已结束，未扣分</b></li>
          <li v-else>
            <b>{{ detail.state==='REFUNDED' ? '原入账' : task.status==='PARTIAL' ? '部分完成，使用' : '生成完成，使用' }}　{{ count(detail.charged ?? task.used) }} 积分</b>
            <p>{{ task.postedAt ? pointTaskTime(task.postedAt)+' · ' : '' }}仅对成功交付部分扣分</p>
          </li>
          <li v-if="Number(task.returned)>0">
            <b>{{ detail.state==='REFUNDED' ? '已退回或冲抵' : '退回未使用积分' }}　{{ count(task.returned) }} 积分</b>
            <p>退回原批次；不延长原有效期</p>
          </li>
          <li v-if="Number(detail.debt)>0"><b>下次充值将优先抵扣欠分，未还清的部分继续保留。</b></li>
        </ol>
      </template>
      <details class="dialog-extra">
        <summary>计费明细与批次分摊</summary>
        <p v-if="detail.items?.length" class="point-breakdown">
          <span v-for="item in detail.items" :key="item.unit"><template v-if="item.unit === 'happywan_points'">HappyWan 视频（含实际参考输入） {{ item.points }} 积分</template><template v-else-if="item.unit === 'narration'">旁白语音合成 {{ item.points }} 积分</template><template v-else>{{ item.quantity }} {{ units[item.unit] || '单位' }} × {{ item.unitPoints }} 积分 = {{ item.points }} 积分</template></span>
        </p>
        <p v-if="prepaid">释放暂占 {{ count(detail.released) }} 积分。释放暂占不等于退款，过期批次的释放金额不会再计入可用积分。</p>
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
      </details>
    </template>
    <template #footer><button type="button" class="btn-modal-primary" @click="emit('close')">{{ task ? '我知道了' : '关闭' }}</button></template>
  </AccountModal>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { taskPointBatches,walletPointBatches,type PointTaskBatches,type WalletBatches } from '@/features/billing/pointBatchApi';
import { pointBatchExpiry,pointBatchGroups,pointBatchSources,pointSplitOrder } from '@/features/billing/pointBatchFormat';
import AccountModal from './AccountModal.vue';

import type { PointTaskRow } from '@/features/billing/pointTaskReportApi';
import { pointStatuses,pointTaskAccount,pointTaskTime,pointTaskTypes } from '@/features/billing/pointTaskReportFormat';

const units:Record<string,string>={video:'条视频',image:'张图片',native_image_text:'套图文',generated_1k:'张1K图片',video_ceiling_second:'秒视频上限',video_second:'秒视频',image_unit:'张图片',remake_720p_second:'秒 720p 复刻',remake_1080p_second:'秒 1080p 复刻',recommendation:'次组合推荐',title:'条标题'};
const props=defineProps<{ task?: PointTaskRow; focusBatch?: string }>();
const emit=defineEmits<{ close: [] }>();
const user=useUserStore();
const principal=()=>[user.me?.tenantId,user.me?.userId,user.me?.memberRole,user.me?.memberRoles?.join(',')].join('/');
const wallet=ref<WalletBatches>(),detail=ref<PointTaskBatches>(),loading=ref(true),error=ref('');
const walletList=ref<HTMLElement>();
const count=(value?:string|null)=>value?.replace(/^\d+/,whole=>whole.replace(/\B(?=(\d{3})+(?!\d))/g,',')) ?? '—';
const prepaid=computed(()=>Number(detail.value?.reserved)>0);
const sources=computed(()=>[...new Set(detail.value?.batches.map(batch=>pointBatchSources[batch.source]))].join('、'));
const specification=computed(()=>Object.entries(detail.value?.requested ?? {})
  .filter(([unit])=>Object.hasOwn(units,unit))
  .map(([unit,quantity])=>quantity+units[unit]).join(' · '));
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
.usage { margin-top:16px; }
.task-status { font-size:11px; border-radius:5px; background:var(--av4-selected); padding:3px 7px; }
.task-status.completed { color:var(--av4-ok); background:var(--av4-ok-bg); }
.timeline-title { margin:23px 0 16px; font-size:15px; font-weight:600; }
.point-timeline { border-left:1px solid var(--av4-line); padding-left:20px; font-size:12px; color:var(--dialog-value); }
.point-timeline li { position:relative; margin-bottom:20px; }
.point-timeline li::before { content:''; position:absolute; width:8px; height:8px; border-radius:50%; left:-25px; top:6px; background:color-mix(in srgb,var(--av4-brand) 48%,var(--av4-selected)); }
.point-timeline p { color:var(--dialog-muted); margin-top:3px; }
.point-breakdown span { display:block; color:var(--av4-brand); margin:5px 0; }
.point-batch-group{margin:16px 0}.point-batch-group h3{font-weight:600;margin:0 0 6px}.point-batch-group table{width:100%}.task-ref{overflow-wrap:anywhere}
.point-batch-highlight{background:var(--el-color-warning-light-9)}
</style>
