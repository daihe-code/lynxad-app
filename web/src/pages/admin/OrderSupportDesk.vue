<template>
  <section class="support-desk">
    <div class="support-filters">
      <el-select v-model="status" clearable placeholder="全部状态" aria-label="售后状态" @change="search">
        <el-option v-for="(label,key) in supportStatuses" :key="key" :value="key" :label="label" />
      </el-select>
      <el-input v-model.trim="order" maxlength="36" clearable placeholder="按原订单号查询" aria-label="原订单号" @keyup.enter="search" @clear="search" />
      <el-button :loading="listBusy" @click="search">查询</el-button>
    </div>
    <el-alert v-if="listError" type="error" :title="listError" :closable="false" />
    <el-table v-loading="listBusy" :data="rows" row-key="ticket.id" empty-text="暂无售后工单">
      <el-table-column label="原订单 / 工作空间" min-width="290">
        <template #default="{row}">{{ row.ticket.orderId }}<small>{{ row.tenantId }}</small></template>
      </el-table-column>
      <el-table-column label="售后类型" min-width="135">
        <template #default="{row}">{{ supportKinds[row.ticket.kind as SupportKind] }}</template>
      </el-table-column>
      <el-table-column label="处理进度" min-width="180">
        <template #default="{row}">{{ supportStatuses[row.ticket.status as SupportStatus] }}
          <small v-if="row.ticket.outcome">{{ supportOutcomes[row.ticket.outcome as SupportOutcome] }}</small>
        </template>
      </el-table-column>
      <el-table-column label="最近更新" min-width="165">
        <template #default="{row}">{{ time(row.ticket.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" min-width="95">
        <template #default="{row}"><el-button link type="primary" :disabled="busy" @click="show(row)">查看</el-button></template>
      </el-table-column>
    </el-table>
    <el-pagination v-model:current-page="page" :total="total" :page-size="20" layout="total, prev, pager, next" @current-change="load" />
    <el-dialog v-model="visible" title="售后工单" width="min(650px, 94vw)" :close-on-click-modal="false"
      :close-on-press-escape="!busy" :show-close="!busy">
      <template v-if="detail">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="原订单">{{ detail.item.ticket.orderId }}</el-descriptions-item>
          <el-descriptions-item label="工作空间">{{ detail.item.tenantId }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.item.ticket.taskKey" label="原任务">{{ detail.item.ticket.taskKey }}</el-descriptions-item>
          <el-descriptions-item label="工单状态">{{ supportKinds[detail.item.ticket.kind] }} · {{ supportStatuses[detail.item.ticket.status] }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.item.ticket.outcome" label="处理结论">{{ supportOutcomes[detail.item.ticket.outcome] }}</el-descriptions-item>
        </el-descriptions>
        <ol class="support-events">
          <li v-for="event in detail.events" :key="event.version">
            <strong>{{ supportEventLabel(event.action) }}</strong> · {{ time(event.at) }}
            <div>{{ event.publicNote }}</div>
            <small v-if="event.internalNote">内部依据：{{ event.internalNote }}</small>
          </li>
        </ol>
        <el-form v-if="detail.actions.length" label-position="top" @submit.prevent="save">
          <el-form-item label="处理动作"><el-select v-model="action" :disabled="busy" aria-label="处理动作" placeholder="选择动作">
            <el-option v-for="opt in detail.actions" :key="opt" :value="opt" :label="supportActions[opt]" />
          </el-select></el-form-item>
          <el-form-item label="回复用户（用户可见）" required>
            <el-input v-model="publicNote" type="textarea" maxlength="1000" show-word-limit :disabled="busy" />
          </el-form-item>
          <el-form-item v-if="needsBasis" label="内部核对依据（仅后台）" required>
            <el-input v-model="basis" type="textarea" maxlength="1000" show-word-limit :disabled="busy"
              placeholder="记录故障证据、原任务规格或权益依据。此审批不执行补偿。" />
          </el-form-item>
        </el-form>
        <p v-else-if="detail.item.ticket.status === 'PENDING_APPROVAL'">请由另一位平台管理员复核。</p>
      </template>
      <el-alert v-if="error" type="error" :title="error" :closable="false" />
      <template #footer>
        <el-button :disabled="busy" @click="visible = false">关闭</el-button>
        <el-button v-if="detail?.actions.length" type="primary" :loading="busy"
          :disabled="!action || publicNote.trim().length < 2 || (needsBasis && basis.trim().length < 2)" @click="save">
          {{ action === 'APPROVE' ? '通过审批（不执行）' : '记录处理' }}
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed,onMounted,ref } from 'vue';
import { AdminApiError,getAdminSupport,listAdminSupport,updateAdminSupport,type SupportDeskRow,type SupportDeskView } from '@/features/admin/adminApi';
import { supportActions,supportEventLabel,supportKinds,supportOutcomes,supportStatuses,
  type SupportAction,type SupportKind,type SupportOutcome,type SupportStatus } from '@/features/billing/orderSupportApi';
const status=ref<SupportStatus|''>(''),order=ref(''),page=ref(1),total=ref(0),rows=ref<SupportDeskRow[]>([]);
const listBusy=ref(false),listError=ref(''),visible=ref(false),detail=ref<SupportDeskView>(),error=ref(''),busy=ref(false);
const action=ref<SupportAction>(),publicNote=ref(''),basis=ref('');
const needsBasis=computed(()=>action.value!=null&&['PROPOSE_COMPENSATION','APPROVE','REJECT'].includes(action.value));
const time=(value:string)=>new Date(value).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false});
const msg=(failure:unknown)=>failure instanceof Error?failure.message:'操作失败，请重试';
let loadVersion=0;
async function load(){
  const current=++loadVersion;
  if(order.value&&!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(order.value)){
    listError.value='请输入完整的原订单号';listBusy.value=false;return;
  }
  listBusy.value=true;listError.value='';
  try{
    const result=await listAdminSupport({status:status.value||undefined,order:order.value||undefined,page:page.value});
    if(current===loadVersion){rows.value=result.items;total.value=result.total;}
  }catch(failure){if(current===loadVersion)listError.value=msg(failure);}
  finally{if(current===loadVersion)listBusy.value=false;}
}
function search(){page.value=1;void load();}
function reset(){action.value=undefined;publicNote.value='';basis.value='';}
async function show(row:SupportDeskRow){
  if(busy.value)return;
  busy.value=true;error.value='';reset();detail.value=undefined;visible.value=true;
  try{detail.value=await getAdminSupport(row.ticket.id);}
  catch(failure){error.value=msg(failure);}
  finally{busy.value=false;}
}
async function save(){
  const ticket=detail.value?.item.ticket, step=action.value;
  if(!ticket||!step||busy.value||publicNote.value.trim().length<2||(needsBasis.value&&basis.value.trim().length<2))return;
  busy.value=true;error.value='';
  try{
    detail.value=await updateAdminSupport(ticket.id,{version:ticket.version,action:step,publicNote:publicNote.value,
      internalBasis:needsBasis.value?basis.value:undefined});
    reset();void load();
  }catch(failure){
    error.value=msg(failure);
    if(failure instanceof AdminApiError&&failure.code===409){
      try{detail.value=await getAdminSupport(ticket.id);action.value=undefined;void load();}
      catch{ /* Keep original conflict visible. */ }
    }
  }finally{busy.value=false;}
}
onMounted(load);
</script>
<style scoped>
.support-desk { display:grid; gap:12px; }
.support-filters { display:flex; flex-wrap:wrap; align-items:center; gap:8px; }
.support-filters .el-input { width:min(260px, 100%); }
.support-filters .el-select { width:150px; }
small { display:block; color:var(--el-text-color-secondary); overflow-wrap:anywhere; }
.support-events { padding-left:22px; max-height:240px; overflow:auto; }
.support-events li { margin:8px 0; white-space:pre-wrap; overflow-wrap:anywhere; }
</style>
