<template>
  <div class="av4-stack">
    <section v-if="!loading && !error && !accounts.length && !user.authorizationAccess" class="av4-card av4-stack">
      <h2>开通后添加广告账户</h2>
      <div><router-link v-if="user.me?.memberRole==='OWNER'" class="av4-button av4-button--primary" to="/subscription">查看套餐</router-link>
      </div>
    </section>
    <section v-else v-loading="loading" class="av4-card av4-stack accounts-list">
      <div class="av4-inline av4-between">
        <h2>已绑定广告账户</h2>
        <div class="av4-inline">
          <button class="av4-link" type="button" @click="rules=true">查看绑定规则</button>
          <router-link class="av4-link" to="/accounts?tab=workspace-tools">客户分组与积分</router-link>
        </div>
      </div>
      <div class="av4-inline filters">
        <select v-model="path" class="av4-input" aria-label="账户类型">
          <option value="">全部账户类型</option>
          <option v-for="label in paths" :key="label">{{ label }}</option>
        </select>
        <input v-model="search" class="av4-input" type="search" placeholder="搜索账户名称 / ID / 绑定人" aria-label="搜索广告账户">
        <span v-if="overview" class="av4-muted">账户名额 {{ overview.accountsUsed }}<template v-if="overview.accountLimit"> / {{ overview.accountLimit }}</template> 个</span>
      </div>
      <p v-if="error" class="av4-error" role="alert">{{ error }} <button type="button" class="av4-link" @click="load">重试</button></p>
      <div v-else class="av4-table-scroll">
        <table class="av4-table">
          <thead><tr><th>广告账户</th><th>绑定人</th><th>服务状态</th><th>当前权限</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="row in visible" :key="row.id">
              <td><div class="account-id">
                <span><AccountIcon name="douyin"/></span>
                <div><strong>{{ row.account_name || '广告账户' }}</strong><small>ID {{ row.advertiser_id }}</small>
                  <span class="av4-badge av4-badge--neutral">{{ accountPath(row) }}</span></div>
              </div></td>
              <td>{{ holder(row) }}</td>
              <td>
                <span class="av4-badge" :class="user.authorizationAccess && serviceState(row)==='服务中'?'av4-badge--ok':'av4-badge--neutral'">{{ serviceState(row)==='服务中' && !user.authorizationAccess ? '服务已到期' : serviceState(row) }}</span>
                <small v-if="row.reusable_at">保护至 {{ time(row.reusable_at) }}</small>
                <small v-else-if="row.authorized_at">授权于 {{ time(row.authorized_at) }}</small>
              </td>
              <td><span class="av4-badge">本人绑定</span>
                <small v-if="!user.authorizationAccess">购买套餐后恢复使用</small>
                <small v-else-if="serviceState(row)==='待重新授权'">需本人重新授权</small>
                <small v-else-if="serviceState(row)==='服务中'">{{ user.paidAccess ? '素材、创建及投放确认' : '仅可查看' }}</small>
              </td>
              <td><div class="av4-inline">
                <button type="button" class="av4-link" @click="detail=row">详情</button>
                <button type="button" class="av4-link" @click="plansFor=row">查看计划</button>
                <router-link v-if="mine(row)" class="av4-link" :to="{path:'/accounts',query:{tab:'oauth',detail:row.id}}">授权管理</router-link>
              </div></td>
            </tr>
            <tr v-if="!visible.length"><td colspan="5" class="av4-empty">
              {{ loading?'正在读取…':search||path?'未找到匹配的广告账户':'暂无绑定的广告账户' }}
              <button v-if="search||path" type="button" class="av4-link" @click="search=path=''">清空筛选</button>
            </td></tr>
          </tbody>
        </table>
      </div>
      <div class="av4-inline av4-between">
        <span class="av4-muted">共 {{ filtered.length }} 条记录</span>
        <el-pagination v-model:current-page="page" size="small" background :page-size="size" :total="filtered.length" layout="prev,pager,next" />
      </div>
      <div class="av4-callout"><AccountIcon name="sparkle"/>每个广告账户同时只能绑定一名用户。停止服务或解绑不会暂停平台广告。</div>
    </section>
    <div class="av4-inline"><router-link class="av4-link" to="/accounts?tab=logs">操作记录</router-link>
      <router-link v-if="!user.paidAccess && accounts.length && user.me?.memberRole==='OWNER'" class="av4-link" to="/subscription">查看套餐</router-link>
    </div>
    <AccountModal v-if="rules" title="绑定与查看规则" description="按实际广告账户 ID 识别唯一资源。" @close="rules=false">
      <div class="av4-stack">
        <p>同一个广告账户同一时间只能绑定一名用户，不同身份或授权路径不会产生第二份绑定。</p>
        <div class="av4-callout">解除绑定后，名额保护 24 小时。平台广告不会自动停止，仍可能产生费用。</div>
      </div>
      <template #footer><button class="av4-button av4-button--primary" type="button" @click="rules=false">知道了</button></template>
    </AccountModal>
    <AccountAuthorization :bindings="accounts" :overview="overview" @changed="load" />
    <AccountPlansDialog v-if="plansFor" :key="plansFor.id" :account="plansFor" :binding-name="holder(plansFor)" @close="plansFor=undefined" />
    <AccountSpendDrawer v-if="detail" :account="detail" :binding-name="holder(detail)" :workspace-name="overview?.name"
      @close="detail=undefined" />
  </div>
</template>
<script setup lang="ts">
import { computed,ref,watch } from 'vue';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { accountPath,serviceState,matchingAccounts } from '@/features/tenant/accountBindingDisplay';
import { workspaceAccounts,workspaceOverview,type WorkspaceOverview,type AccountBinding } from '@/features/tenant/workspaceApi';
import AccountModal from './AccountModal.vue';
import AccountAuthorization from './AccountAuthorization.vue';
import AccountPlansDialog from './AccountPlansDialog.vue';
import AccountSpendDrawer from './AccountSpendDrawer.vue';
import AccountIcon from './AccountIcon.vue';
import { time } from './accountFormat';

const user=useUserStore();
const overview=ref<WorkspaceOverview>(), accounts=ref<AccountBinding[]>([]);
const rules=ref(false);
const plansFor=ref<AccountBinding>(),detail=ref<AccountBinding>(),loading=ref(false),error=ref('');
const search=ref(''),path=ref(''),page=ref(1),size=10;
const mine=(row:AccountBinding)=>row.bound_user_id===user.me?.userId;
const holder=(_row:AccountBinding)=>user.me?.nickname||'本人';
const rows=computed(()=>accounts.value.filter(mine));
const paths=computed(()=>[...new Set(rows.value.map(accountPath))]);
const filtered=computed(()=>matchingAccounts(rows.value,search.value,path.value,holder));
const visible=computed(()=>filtered.value.slice((page.value-1)*size,page.value*size));
watch([search,path],()=>{page.value=1;});
let request=0;
async function load(){
  const id=++request;
  loading.value=true; error.value='';
  try{
    const [list,summary]=await Promise.all([workspaceAccounts(),workspaceOverview()]);
    if(id!==request)return;
    accounts.value=list.filter(a=>a.status!=='RELEASED');
    overview.value=summary;
  }catch(e){if(id===request)error.value=requestFailure(e).message;}
  finally{if(id===request)loading.value=false;}
}
void load();
</script>
<style scoped>
.accounts-list nav { display:flex; gap:24px; border-bottom:1px solid var(--av4-line); }
.accounts-list nav a { color:var(--av4-muted); font-size:14px; padding:0 0 12px; }
.accounts-list nav .selected { color:var(--av4-brand); border-bottom:2px solid; font-weight:600; }
.filters select { width:145px; }
.filters input { flex:1 1 190px; max-width:330px; }
.filters span { margin-left:auto; }
.account-id { display:flex; gap:10px; align-items:center; overflow-wrap:anywhere; }
.account-id>span { background:#252234; color:white; padding:8px; border-radius:9px; }
.account-id svg { width:18px; height:18px; }
.accounts-list small { display:block; margin:4px 0; color:var(--av4-muted); font-size:12px; }
@media(max-width:800px) {
  .accounts-list thead { display:none; }
  .accounts-list tr { display:flex; flex-wrap:wrap; gap:12px; align-items:center; padding-block:14px; border-bottom:1px solid var(--av4-line); }
  .accounts-list td { border:none; padding:0; overflow-wrap:anywhere; }
  .accounts-list td:first-child { width:100%; }
  .accounts-list td:last-child { margin-left:auto; }
  .filters select,.filters input { width:100%; max-width:none; }
}
</style>
