<template>
  <div class="finance-tools">
    <strong>{{ user.me?.tenantName }} <small>仅所有者可管理</small></strong>
    <el-radio-group v-model="view" aria-label="财务明细">
      <el-radio-button value="payment">支付账单</el-radio-button>
      <el-radio-button value="invoice">发票管理</el-radio-button>
    </el-radio-group>
    <button type="button" class="obtn" @click="openProfiles">管理开票资料</button>
  </div>
  <InvoiceApplications v-if="view==='invoice'" :revision="revision" @inspect="read(1,$event)" @download="download($event,true)" />
  <section v-if="view==='invoice'" class="acct-card">
    <h2 class="acct-card__t">按订单申请开票</h2>
    <p v-if="data && !data.enabled" class="acct-hint">开票渠道暂未开放，可先维护开票资料并核对可开金额。</p>
    <form class="finance-tools" @submit.prevent="read(1)">
      <input v-model.trim="search" type="search" placeholder="搜索订单号或项目" maxlength="100" aria-label="搜索订单号或项目" />
      <button class="obtn" :disabled="loading">查询</button>
      <button type="button" class="link-act" @click="search='';read(1)">重置</button>
    </form>
    <div v-if="data?.items.length" class="invoice-wrap">
      <table class="btable">
        <thead><tr><th>支付时间</th><th>关联订单</th><th>实付</th><th>可开余额</th><th>状态</th><th>操作</th></tr></thead>
        <tbody><tr v-for="row in data.items" :key="row.order.id">
          <td>{{ billTime(row.order.at) }}</td>
          <td>{{ row.order.title }}<span class="btable__note">{{ row.order.id }}</span></td>
          <td>{{ money(row.order.paidFen!) }}</td><td>{{ money(row.invoice.availableFen) }}</td>
          <td><span class="invoice-status">{{ row.invoice.status }}</span><span v-if="row.invoice.issuedFen" class="btable__note">已开 {{ money(row.invoice.issuedFen) }}</span></td>
          <td><button class="link-act" @click="inspect(row)">{{ data.enabled && row.invoice.availableFen>0?'申请开票':'查看详情' }}</button></td>
        </tr></tbody>
      </table>
      <div class="finance-tools"><button class="obtn" :disabled="page<=1" @click="read(page-1)">上一页</button>{{ page }}<button class="obtn" :disabled="!data.more" @click="read(page+1)">下一页</button></div>
    </div>
    <p v-else-if="data" class="nodata">{{ search?'没有匹配的已付订单':'暂无可查的已付订单' }}</p>
  </section>
  <p v-if="loading && !drawer" role="status">正在读取开票信息…</p>
  <p v-if="error && !drawer && !item" class="account-error">{{ error }} <button @click="read(page)">重试</button></p>
  <el-drawer v-model="drawer" title="开票资料" size="min(650px,100%)" append-to-body :close-on-click-modal="false" @closed="draft=undefined">
    <p class="profile-context">{{ user.me?.tenantName }} · 仅在当前服务内使用</p>
    <p v-if="loading">正在加载…</p>
    <form v-else-if="draft" class="profile-form" @submit.prevent="save(draft)">
      <el-radio-group v-model="draft.kind"><el-radio value="COMPANY">单位</el-radio><el-radio value="PERSONAL">个人</el-radio></el-radio-group>
      <label>发票抬头<input v-model.trim="draft.title" required maxlength="160" /></label>
      <label v-if="draft.kind==='COMPANY'">纳税人识别号<input v-model.trim="draft.taxNo" required minlength="15" maxlength="20" pattern="[A-Za-z0-9]{15,20}" /></label>
      <label>收票邮箱<input v-model.trim="draft.email" type="email" required maxlength="254" /></label>
      <el-checkbox v-model="draft.preferred">设为默认抬头</el-checkbox>
      <div><el-button @click="draft=undefined">取消</el-button><el-button native-type="submit" type="primary" :loading="saving">保存资料</el-button></div>
    </form>
    <template v-else-if="data">
      <el-button type="primary" @click="draft={kind:'COMPANY',title:'',email:'',taxNo:'',preferred:!data.profiles.length,revision:0}">＋ 新增开票资料</el-button>
      <div v-for="p in data.profiles" :key="p.id" class="profile-row">
        <strong>{{ p.title }}</strong> · {{ p.kind==='COMPANY'?'单位':'个人' }} {{ p.preferred?' · 默认':'' }}
        <p v-if="p.taxNo">税号：{{ p.taxNo.slice(0,3) }}***{{ p.taxNo.slice(-4) }}</p>
        <p>邮箱：{{ p.email.replace(/^(.).*@/,'$1***@') }}</p>
        <el-button v-if="!p.preferred" link type="primary" :disabled="saving" @click="save({...p,preferred:true})">设为默认</el-button>
        <el-button link type="primary" @click="draft={...p}">编辑</el-button>
        <el-popconfirm title="确定删除这条开票资料？" @confirm="remove(p)"><template #reference><el-button link type="danger" :disabled="saving">删除</el-button></template></el-popconfirm>
      </div>
      <p class="profile-tip">修改或删除资料不会改变已提交的开票申请。请确保抬头与实际购买方一致。</p>
    </template>
    <p v-if="error" role="alert">{{ error }} <button v-if="!data" @click="read(page)">重试</button></p>
    <template #footer><el-button v-if="!draft" type="primary" :disabled="saving" @click="drawer=false">完成</el-button></template>
  </el-drawer>
  <el-dialog :model-value="!!item" title="开票详情" width="min(520px,94vw)" @close="item=undefined">
    <template v-if="item">
      <p>{{ item.order.title }} · {{ item.invoice.status }}</p>
      <p class="acct-hint">关联订单：{{ item.order.id }}</p>
      <p v-if="!data?.enabled" class="acct-hint">开票渠道暂未开放，可先维护开票资料。</p>
      <p>实付 {{ money(item.order.paidFen!) }} · 已退 {{ money(item.order.refundedFen) }} · 退款中 {{ money(item.order.refundPendingFen) }}</p>
      <p>已开净额 {{ money(item.invoice.issuedFen) }} · 申请占额 {{ money(item.invoice.pendingFen) }}</p>
      <div v-for="entry in history" :key="entry.id" class="ticket">
        <div><strong>{{ entry.operation==='REVERSE'?'红冲':'开票' }} · {{ money(entry.amountFen) }}</strong>
          <small>{{ billTime(entry.createdAt) }} {{ entry.documentNo?' · '+entry.documentNo:'' }}{{ entry.originalNo?' · 原票号 '+entry.originalNo:'' }}</small>
        </div>
        <template v-if="entry.status==='SUCCESS'">
          <button class="link-act" @click="download(entry.id)">下载票据</button>
          <button class="link-act" :disabled="sending" @click="recipient='';mailId=entry.id;mailNotice=''">重发邮件</button>
          <form v-if="mailId===entry.id" class="finance-tools" @submit.prevent="resend(entry.id)">
            <el-input v-model="recipient" type="email" autocomplete="off" maxlength="254" placeholder="请输入申请时的原收票邮箱" />
            <el-button native-type="submit" :loading="sending" :disabled="!recipient.trim()">确认重发</el-button>
            <el-button :disabled="sending" @click="mailId=''">取消</el-button>
          </form>
        </template>
        <span v-else>{{ entry.status==='FAILED'?'失败，请联系客服核实':entry.status==='ACTION_REQUIRED'?'请联系收票方确认':'渠道处理中' }}</span>
      </div>
      <p v-if="mailNotice" role="status">{{ mailNotice }}</p>
      <strong>可开余额 {{ money(item.invoice.availableFen) }}</strong>
      <template v-if="data?.enabled && item.invoice.availableFen>0 && !item.invoice.pendingFen">
        <el-select v-model="profileId" placeholder="选择发票抬头"><el-option v-for="p in data.profiles" :key="p.id" :value="p.id!" :label="p.title"/></el-select>
        <p v-if="chosen">收票邮箱：{{ chosen.email }}</p>
        <el-button v-else @click="item=undefined;openProfiles()">管理开票资料</el-button>
        <el-button type="primary" :disabled="!chosen" :loading="saving" @click="submit">确认抬头、金额和邮箱并申请</el-button>
      </template>
      <p v-if="error" role="alert">{{ error }}</p>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import InvoiceApplications from './InvoiceApplications.vue';
import { computed,onBeforeUnmount,ref,watch } from 'vue';
import { apiGet,apiPost,apiDelete } from '@/api/http';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { billTime } from '@/features/billing/paymentBillFormat';
import { formatPlanPrice as money } from '@/features/billing/subscriptionPresentation';
import type { PaymentBill, InvoiceBalance } from '@/features/billing/paymentBillsApi';
interface Profile {id?:string;kind:'COMPANY'|'PERSONAL';title:string;taxNo:string;email:string;preferred:boolean;revision:number}
interface Item {order:PaymentBill;invoice:InvoiceBalance}
interface Page {items:Item[];profiles:Profile[];enabled:boolean;more:boolean}
const revision=ref(0);
const emit=defineEmits<{changed:[]}>();
const view=defineModel<string>({default:'payment'});
const user=useUserStore(),base='/api/v1/billing/invoices';
const drawer=ref(false),loading=ref(false),saving=ref(false),error=ref(''),page=ref(1),search=ref('');
const data=ref<Page>(),draft=ref<Profile>(),item=ref<Item>(),profileId=ref(''),key=ref('');
const chosen=computed(()=>data.value?.profiles.find(p=>p.id===profileId.value));
let request:AbortController|undefined,alive=true;
async function read(n:number,orderId?:string){
  request?.abort();
  const controller=request=new AbortController();
  loading.value=true;error.value='';data.value=undefined;
  try{
    const result=await apiGet<Page>(base,{params:{page:n,search:orderId??search.value},signal:controller.signal});
    if(controller.signal.aborted)return;
    page.value=n;data.value=result;
    if(orderId){
      const match=result.items.find(entry=>entry.order.id===orderId);
      if(match)void inspect(match);
      else error.value='该订单开票状态已变更，请刷新账单或前往发票管理核对。';
    }
  }catch(e){if(!controller.signal.aborted)error.value=requestFailure(e).message;}
  finally{if(!controller.signal.aborted)loading.value=false;}
}
defineExpose({openOrder:(id:string)=>read(1,id)});
function openProfiles(){drawer.value=true;void read(page.value);}
interface Ticket {id:string; operation:string; status:string; amountFen:number; documentNo?:string; originalNo?:string; createdAt:string}
const history=ref<Ticket[]>([]);
const mailId=ref(''),recipient=ref(''),mailNotice=ref(''),sending=ref(false);
async function resend(id:string){
  if(sending.value || id!==mailId.value)return;
  const current=key.value;
  sending.value=true;mailNotice.value='';
  try{
    await apiPost(base+'/documents/'+encodeURIComponent(id)+'/resend',{email:recipient.value.trim()});
    if(alive && current===key.value){
      mailNotice.value='重发请求已受理，请留意原收票邮箱。';
      mailId.value='';recipient.value='';
    }
  }catch(e){if(alive && current===key.value)mailNotice.value=requestFailure(e).message;}
  finally{sending.value=false;}
}
async function download(id:string,fromList=false){
  const current=key.value;
  try{
    const url=await apiPost<string>(base+'/documents/'+encodeURIComponent(id),{});
    if(alive && (fromList ? view.value==='invoice' : item.value) && current===key.value && new URL(url).protocol==='https:'){
      const link=document.createElement('a');
      link.href=url;link.rel='noopener noreferrer';link.target='_blank';link.click();
    }
  }catch(e){if(current===key.value)error.value=requestFailure(e).message;}
}
async function inspect(row:Item){
  error.value='';item.value=row;profileId.value=data.value?.profiles.find(p=>p.preferred)?.id??'';
  const current=key.value=crypto.randomUUID();
  history.value=[];recipient.value='';mailId.value='';mailNotice.value='';
  try{
    const entries=await apiGet<Ticket[]>(base+'/history',{params:{orderId:row.order.id}});
    if(alive && key.value===current)history.value=entries;
  }catch(e){if(key.value===current)error.value=requestFailure(e).message;}
}
async function mutate(action:()=>Promise<unknown>){
  if(saving.value||!alive)return;
  saving.value=true;error.value='';
  try{
    await action();
    if(alive){draft.value=undefined;item.value=undefined;revision.value++;emit("changed");await read(page.value);}
  }catch(e){error.value=requestFailure(e).message;}
  finally{saving.value=false;}
}
const save=(p:Profile)=>mutate(()=>apiPost(base+'/profiles',p));
const remove=(p:Profile)=>mutate(()=>apiDelete(base+'/profiles/'+encodeURIComponent(p.id!),{params:{revision:p.revision}}));
function submit(){
  const row=item.value,p=chosen.value;
  if(!row||!p)return;
  void mutate(()=>apiPost(base+'/applications',{orderId:row.order.id,amountFen:row.invoice.availableFen,profileId:p.id,revision:p.revision,key:key.value}));
}
watch(view,v=>{if(v==='invoice')void read(1);},{immediate:true});
onBeforeUnmount(()=>{alive=false;request?.abort();});
</script>
<style scoped>
.ticket{display:flex;flex-wrap:wrap;gap:10px;align-items:center;justify-content:space-between;padding:12px 0;border-block-start:1px solid var(--el-border-color-lighter);overflow-wrap:anywhere}
.ticket small{display:block;color:var(--el-text-color-secondary);margin-top:4px}
.ticket button{flex-shrink:0}
.invoice-wrap .btable :is(th,td){font-size:12px;padding:16px 14px;text-align:left;border-bottom:1px solid var(--av4-line)}
.invoice-wrap .btable th,.invoice-status{background:var(--av4-soft);color:var(--av4-muted)}
.invoice-wrap .btable__note{display:block;font-size:11px;overflow-wrap:anywhere;color:var(--av4-muted);margin-top:5px}
.invoice-status{border-radius:6px;padding:4px 7px}
.finance-tools :deep(.el-radio-button__inner){padding:10px 18px;border:0;color:var(--av4-muted);background:var(--av4-soft);box-shadow:none}
.finance-tools :deep(.el-radio-button.is-active .el-radio-button__inner){background:var(--av4-card);color:var(--av4-ink);font-weight:600;box-shadow:0 2px 8px #51456816}
.finance-tools{display:flex;align-items:center;gap:12px;flex-wrap:wrap;margin:12px 0}
.finance-tools strong{margin-right:auto}.finance-tools small{font-weight:400;color:var(--el-text-color-secondary);margin-left:10px}
.profile-form,.profile-form label{display:grid;gap:12px}
.profile-context { margin-bottom:22px; color:var(--el-text-color-secondary); font-size:13px; }
.profile-tip { margin-top:18px; padding:14px 18px; border-radius:10px; font-size:12px; background:var(--el-color-primary-light-9); }
.profile-row{padding:18px 0;border-bottom:1px solid var(--el-border-color);line-height:2;overflow-wrap:anywhere}
input{padding:10px 12px;border-radius:8px;border:1px solid var(--el-border-color)}
.invoice-wrap{overflow:auto}.invoice-wrap table{min-width:680px;width:100%}
</style>
