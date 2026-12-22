<template>
  <AccountShell active="team">
    <template #head-actions><button type="button" class="av4-button av4-button--primary" :disabled="busy || !directory || !user.paidAccess" @click="invite=true">＋ 添加成员</button></template>
  <div v-loading="loading" class="av4-stack">
    <section class="av4-card" aria-label="团队成员">
      <div class="av4-card-head"><h2>团队成员</h2></div>
      <p v-if="error" class="av4-error" role="alert">{{ error }} <button type="button" class="av4-link" @click="load">重试</button></p>
      <template v-if="directory">
        <div class="av4-callout av4-inline av4-between">
          <span>有效成员 <b>{{ directory.used+1 }}</b> 人　 剩余名额 <b>{{ available }}</b> 人</span>
          <span>团队协作 · {{ user.me?.displayPlanName || '无有效套餐' }} · 共 {{ directory.limit+1 }} 人，含所有者</span>
        </div>
        <div class="av4-inline member-tabs" aria-label="成员状态">
          <button type="button" :aria-pressed="status==='ACTIVE'" @click="setStatus('ACTIVE')">有效成员 {{ active.length }}</button>
          <button type="button" :aria-pressed="status==='DISABLED'" @click="setStatus('DISABLED')">已停用 {{ inactive.length }}</button>
        </div>
        <div class="av4-table-scroll">
          <table class="av4-table members-table">
            <thead><tr><th scope="col">成员</th><th scope="col">角色</th><th scope="col">绑定广告账户</th><th scope="col">状态</th><th scope="col">操作</th></tr></thead>
            <tbody>
              <tr v-for="row in visibleMembers" :key="row.id">
                <td><div class="av4-inline member-person">
                  <span class="member-avatar" aria-hidden="true"><img v-if="row.avatarUrl && !failedAvatars.has(row.id)" :src="row.avatarUrl" alt="" @error="failedAvatars.add(row.id)"><template v-else>{{ name(row).slice(0,1) }}</template></span>
                  <span><strong>{{ name(row) }}</strong> <small v-if="self(row)" class="av4-badge av4-badge--neutral">我</small><br><small class="av4-muted">{{ row.phone || '—' }}</small></span>
                </div></td>
                <td><span class="av4-badge" :class="{'av4-badge--neutral':row.role==='MEMBER'}">{{ teamRoleLabel(row.role) }}</span></td>
                <td><span class="mobile-caption">绑定账户：</span>{{ accountsError?'—':bound(row).length+' 个' }}<br><small v-if="!accountsError && bound(row).length" class="av4-muted">{{ row.status==='DISABLED'?'已停服待交接':'本人唯一绑定' }}</small></td>
                <td><span class="av4-badge" :class="row.status==='ACTIVE'?'av4-badge--ok':'av4-badge--neutral'">{{ row.status==='ACTIVE'?'正常':'已停用' }}</span></td>
                <td><div class="av4-inline member-actions">
                  <router-link v-if="self(row)" class="av4-link" :to="accountSecurityPath">个人信息</router-link>
                  <button v-if="!self(row) && bound(row).length" type="button" class="av4-link" @click="viewing=row">查看绑定广告账户</button>
                  <button v-if="actions(row).changeRole && row.status==='ACTIVE'" type="button" class="av4-link" :disabled="busy" @click="editing=row">修改角色</button>
                  <button v-if="actions(row).manageable" type="button" class="av4-link" :disabled="busy" @click="row.status==='ACTIVE' ? disabling=row : restoring=row">{{ row.status==='ACTIVE'?'停用':'恢复' }}</button>
                  <button v-if="actions(row).manageable && row.status==='DISABLED'" type="button" class="av4-link" :disabled="busy" @click="remove(row)">移除</button>
                  <router-link v-if="!self(row) && owner && row.status==='DISABLED'" class="av4-link" :to="{path:'/accounts',query:{tab:'benefits',actor:row.userId}}">积分明细</router-link>
                  <span v-if="!self(row)&&!actions(row).manageable&&!bound(row).length" class="av4-muted">不可修改</span>
                </div></td>
              </tr>
              <tr v-if="!filtered.length"><td class="av4-empty" colspan="5">暂无记录</td></tr>
            </tbody>
          </table>
        </div>
        <div class="av4-inline av4-between member-pagination av4-muted">
          <span>共 {{ filtered.length }} 条记录</span>
          <div class="av4-inline"><span>每页 {{ pageSize }} 条</span>
            <button v-if="pages>1" class="av4-button" type="button" :disabled="page===1" @click="page--">上一页</button>
            <span class="av4-badge">{{ page }}</span>
            <button v-if="pages>1" class="av4-button" type="button" :disabled="page>=pages" @click="page++">下一页</button>
          </div>
        </div>
        <p v-if="accountsError" class="av4-error" role="status">{{ accountsError }}</p>
        <p v-if="!owner" class="av4-muted">你可以添加和管理协作成员，不能修改所有者或其他管理员。</p>
        <hr class="av4-divider">
        <div class="member-summary av4-muted">
          <p><strong>所有者</strong><br>可直接停用管理员，无需先降级。</p>
          <p><strong>管理员</strong><br>只能管理协作成员，不能管理其他管理员。</p>
          <p><strong>绑定账户</strong><br>成员停用后仍保留原绑定记录，不会自动改绑。</p>
        </div>
      </template>
      <p v-if="actionError" class="av4-error" role="alert">{{ actionError }}</p>
    </section>

    <div class="av4-callout"><AccountIcon name="sparkle" />停用收回当前团队访问权并释放成员名额，原角色保留。广告账户名额不会随成员停用立即释放，千川已有广告不会自动暂停。</div>
    <div class="av4-inline">
      <button class="av4-link" type="button" @click="permissions=true">查看角色权限</button>
      <router-link class="av4-link" :to="accountLogsPath">操作记录</router-link>
      <button v-if="owner" class="av4-link" type="button" :disabled="busy || !recipients.length" @click="transferring=true">转让所有权</button>
      <router-link class="av4-link" to="/accounts?tab=benefits">查看团队用量</router-link>
    </div>

    <TeamMemberDialog v-if="invite || editing" :owner="owner" :workspace-name="workspaceName" :member="editing" :directory="directory" :remaining-seats="available" @capacity="load" @close="closeForm" @saved="closeForm();load()" />
    <AccountRolePermissions v-if="permissions" @close="permissions=false" />
    <OwnershipTransferDialog v-if="transferring" :recipients="recipients" @close="transferring=false" @sent="transferring=false" />
    <TeamCapacityDialog v-if="restoring && available===0" :owner="owner" :workspace-name="workspaceName" :directory="directory" @close="restoring=undefined" />
    <AccountModal v-else-if="restoring" :title="'恢复'+teamRoleLabel(restoring.role)" description="恢复原角色，平台授权与自动操作另行核验。" :busy="busy" @close="restoring=undefined">
      <div class="av4-stack">
        <dl class="av4-kv">
          <div><dt>成员</dt><dd>{{ name(restoring) }}</dd></div>
          <div><dt>保留的角色</dt><dd>{{ teamRoleLabel(restoring.role) }}</dd></div>
          <div v-if="directory"><dt>恢复后人数</dt><dd>{{ directory.used+2 }} / {{ directory.limit+1 }} 人</dd></div>
        </dl>
        <div class="av4-callout av4-callout--warn">恢复成员身份不自动恢复账户服务、旧自动操作确认或人工暂停计划；需要本人重新核验平台授权。</div>
        <p v-if="actionError" class="av4-error" role="alert">{{ actionError }}</p>
      </div>
      <template #footer>
        <button class="av4-button" type="button" :disabled="busy" @click="restoring=undefined">取消</button>
        <button class="av4-button av4-button--primary" type="button" :disabled="busy || !directory" @click="restore(restoring)">恢复成员身份</button>
      </template>
    </AccountModal>
    <AccountModal v-if="disabling" class="av4-member-modal" expanded :title="'停用'+teamRoleLabel(disabling.role)" :busy="busy"
      :description="name(disabling)+' 将失去当前团队访问权；原角色保留，无需先降级。'" @close="disabling=undefined">
      <div class="av4-stack">
        <dl class="av4-kv disabled-summary"><div><dt>成员及原角色</dt><dd>{{ name(disabling) }} · {{ teamRoleLabel(disabling.role) }}</dd></div>
          <div><dt>本人绑定账户</dt><dd>{{ bound(disabling).map(a=>a.account_name || a.advertiser_id).join('、') || (accountsError?'读取失败':'暂无绑定') }}</dd></div>
          <div><dt>交接协调人</dt><dd>{{ directory?.members.find(row=>row.role==='OWNER')?.nickname || '团队所有者' }}</dd></div></dl>
        <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" /><span><strong>立即收回访问权，账户不改绑</strong><br>停用后该成员无法发起新操作；已发送请求按原回执核实。恢复成员后，广告账户仍需本人重新授权。</span></div>
        <div class="av4-callout av4-callout--warn"><AccountIcon name="sparkle" />停用立即释放成员名额，不立即释放广告账户名额，也不会自动暂停平台广告。</div>
      </div>
      <template #footer><button type="button" class="av4-button" :disabled="busy" @click="disabling=undefined">取消</button><button type="button" class="av4-button av4-button--danger" :disabled="busy" @click="disable(disabling)">确认停用</button></template>
    </AccountModal>
    <AccountModal v-if="viewing&&!detail" :title="name(viewing)+' · 绑定广告账户'" description="只读查看，不可代为操作该成员的广告账户。" @close="viewing=undefined">
      <div v-for="binding in bound(viewing)" :key="binding.id" class="av4-inline av4-between"><span>{{ binding.account_name || binding.advertiser_id }}</span><button type="button" class="av4-link" @click="detail=binding">详情</button></div>
      <template #footer><button type="button" class="av4-button" @click="viewing=undefined">关闭</button></template>
    </AccountModal>
    <AccountSpendDrawer v-if="detail" :account="detail" :may-stop="!!viewing && actions(viewing).manageable" @stopped="detail=undefined;viewing=undefined;load()" :workspace-name="workspaceName" :binding-name="viewing?name(viewing):undefined" @close="detail=undefined" />
  </div>
  </AccountShell>
</template>
<script setup lang="ts">
import AccountShell from './AccountShell.vue';
import { computed,onMounted,reactive,ref,watch } from 'vue';
import { ElMessage,ElMessageBox } from 'element-plus';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { accountLogsPath,accountSecurityPath,teamMemberActions,teamRoleLabel } from '@/features/tenant/accountNavigation';
import { changeChild,removeChild,workspaceAccounts,workspaceDirectory,type AccountBinding,type WorkspaceDirectory,type WorkspaceDirectoryMember } from '@/features/tenant/workspaceApi';
import AccountIcon from './AccountIcon.vue';
import AccountModal from './AccountModal.vue';
import AccountRolePermissions from './AccountRolePermissions.vue';
import AccountSpendDrawer from './AccountSpendDrawer.vue';
import OwnershipTransferDialog from './OwnershipTransferDialog.vue';
import TeamCapacityDialog from './TeamCapacityDialog.vue';
import TeamMemberDialog from './TeamMemberDialog.vue';
const user=useUserStore(),owner=computed(()=>user.me?.memberRole==='OWNER'),workspaceName=computed(()=>user.me?.tenantName||'当前团队');
const directory=ref<WorkspaceDirectory>(),accounts=ref<AccountBinding[]>([]),loading=ref(true),busy=ref(false),error=ref(''),actionError=ref(''),accountsError=ref('');
const restoring=ref<WorkspaceDirectoryMember>();
const invite=ref(false),editing=ref<WorkspaceDirectoryMember>(),disabling=ref<WorkspaceDirectoryMember>(),viewing=ref<WorkspaceDirectoryMember>(),detail=ref<AccountBinding>();
const permissions=ref(false),transferring=ref(false),failedAvatars=reactive(new Set<string>());
const status=ref<'ACTIVE'|'DISABLED'>('ACTIVE'),pageSize=10,page=ref(1);
const active=computed(()=>directory.value?.members.filter(r=>r.status==='ACTIVE')??[]);
const inactive=computed(()=>directory.value?.members.filter(r=>r.status==='DISABLED')??[]);
const filtered=computed(()=>status.value==='ACTIVE'?active.value:inactive.value);
const pages=computed(()=>Math.max(1,Math.ceil(filtered.value.length/pageSize)));
const visibleMembers=computed(()=>filtered.value.slice((page.value-1)*pageSize,page.value*pageSize));
const available=computed(()=>directory.value?Math.max(0,directory.value.limit-directory.value.used):undefined);
const self=(row:WorkspaceDirectoryMember)=>row.userId===user.me?.userId;
const actions=(row:WorkspaceDirectoryMember)=>teamMemberActions(user.me?.memberRole,row.role,self(row));
const recipients=computed(()=>active.value.filter(row=>actions(row).transfer));
const bound=(row:WorkspaceDirectoryMember)=>accounts.value.filter(a=>a.bound_user_id===row.userId&&a.status!=='RELEASED');
const name=(row:WorkspaceDirectoryMember)=>row.nickname||row.phone||'团队成员';
function setStatus(next:'ACTIVE'|'DISABLED'){status.value=next;page.value=1;}
function closeForm(){invite.value=false;editing.value=undefined;}
watch(restoring,()=>{actionError.value='';});
watch(pages,count=>{page.value=Math.min(page.value,count);});
async function load(){
  loading.value=true;error.value='';accountsError.value='';
  const [team,bindings]=await Promise.allSettled([workspaceDirectory(),workspaceAccounts()]);
  if(team.status==='fulfilled')directory.value=team.value;else{directory.value=undefined;error.value=requestFailure(team.reason).message;}
  if(bindings.status==='fulfilled')accounts.value=bindings.value;else{accounts.value=[];accountsError.value='广告账户：'+requestFailure(bindings.reason).message;}
  loading.value=false;
}
async function mutate(action:()=>Promise<unknown>){
  if(busy.value||loading.value)return false;
  busy.value=true;actionError.value='';
  try{await action();await load();return true;}catch(e){actionError.value=requestFailure(e).message;ElMessage.error(actionError.value);return false;}
  finally{busy.value=false;}
}
async function disable(row:WorkspaceDirectoryMember){if(actions(row).manageable&&await mutate(()=>changeChild(row.id,{active:false}))){disabling.value=undefined;setStatus('DISABLED');}}
async function restore(row:WorkspaceDirectoryMember){
  if(!actions(row).manageable||row.status!=='DISABLED'||!available.value)return;
  if(await mutate(()=>changeChild(row.id,{active:true}))){
    restoring.value=undefined;
    setStatus('ACTIVE');
  }else await load();
}
async function remove(row:WorkspaceDirectoryMember){
  if(!actions(row).manageable||row.status!=='DISABLED'||busy.value)return;
  try{await ElMessageBox.confirm('移除成员不会删除已有素材、账务或投放记录。','移除成员',{type:'warning'});}catch{return;}
  await mutate(()=>removeChild(row.id));
}
onMounted(load);
</script>
<style scoped>
.members-table { min-width: 650px; }
.member-tabs { border-bottom: 1px solid var(--av4-line); margin: 12px 0; gap: 16px; }
.member-tabs button { color: var(--av4-muted); background: transparent; border: 0; border-bottom: 2px solid transparent; padding: 8px 0; font: inherit; cursor: pointer; }
.member-tabs button[aria-pressed="true"] { color: var(--av4-brand); border-bottom-color: var(--av4-brand); font-weight: 600; }
.member-avatar { width: 28px; height: 28px; flex: none; border-radius: 50%; background: var(--av4-selected); color: var(--av4-brand); display: grid; place-items: center; overflow: hidden; }
.member-avatar img { width: 100%; height: 100%; object-fit: cover; }
.member-person,.member-actions { gap: 7px; }
.member-pagination { margin: 12px 0; }
.member-summary { display: grid; gap: 16px; grid-template-columns: repeat(3,minmax(0,1fr)); }
.disabled-summary { padding: 14px; border-radius: 8px; background: var(--av4-soft); }
.mobile-caption { display:none; }
@media(max-width:800px) {
  .member-summary { grid-template-columns:1fr; }
  .mobile-caption { display:inline; color:var(--av4-muted); }
  .members-table { min-width:0; }
  .members-table thead,.members-table td:nth-child(3) :is(br,small) { display:none; }
  .members-table tr { display:flex; flex-wrap:wrap; gap:10px; align-items:center; border-bottom:1px solid var(--av4-line); padding:14px 0; }
  .members-table td { border:none; padding:0; overflow-wrap:anywhere; }
  .members-table td:first-child,.members-table td:last-child { width:100%; }
  .member-actions { gap:12px; }
  .member-actions .av4-link { min-height:32px; }
}
</style>
