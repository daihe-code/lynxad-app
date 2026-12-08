<template>
  <div class="av4-stack">
    <div v-if="teamManager" class="av4-inline" aria-label="广告账户范围">
      <router-link class="av4-button" :class="{'av4-button--primary':!all}" to="/accounts?tab=oauth">本人绑定</router-link>
      <router-link class="av4-button" :class="{'av4-button--primary':all}" to="/accounts?tab=oauth&scope=team">团队账户</router-link>
    </div>
    <AccountAuthorization v-if="!all" />
    <section v-else v-loading="loading" class="av4-card">
      <div class="av4-card-head"><h2>团队广告账户</h2><router-link class="av4-button" to="/accounts?tab=workspace-tools">绑定与交接管理</router-link></div>
      <p class="av4-callout"><AccountIcon name="sparkle" />他人账户只读，不代为创建、发布、调预算或启停广告。</p>
      <p v-if="error" class="av4-error" role="alert">{{ error }} <button type="button" class="av4-link" @click="load">重试</button></p>
      <div v-else class="av4-table-scroll">
        <table class="av4-table"><thead><tr><th>广告账户</th><th>绑定成员</th><th>权限</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="binding in accounts" :key="binding.id"><td><strong>{{ binding.account_name || '广告账户' }}</strong><br><small>{{ binding.advertiser_id }}</small></td>
              <td>{{ holder(binding) }}</td><td>{{ binding.bound_user_id===user.me?.userId?'本人绑定':'只读' }}</td>
              <td><button type="button" class="av4-link" @click="detail=binding">详情</button></td></tr>
            <tr v-if="!accounts.length"><td colspan="4" class="av4-empty">{{ loading?'正在读取…':'暂无团队广告账户' }}</td></tr>
          </tbody></table>
      </div>
    </section>
    <AccountSpendDrawer v-if="detail" :account="detail" :binding-name="holder(detail)" :workspace-name="user.me?.tenantName" @close="detail=undefined" />
  </div>
</template>
<script setup lang="ts">
import { computed,ref,watch } from 'vue';
import { useRoute } from 'vue-router';
import { requestFailure } from '@/api/apiErrors';
import { useUserStore } from '@/stores/user';
import { canSuperviseTeam,teamRoleLabel } from '@/features/tenant/accountNavigation';
import { workspaceAccounts,workspaceDirectory,type AccountBinding,type WorkspaceDirectoryMember } from '@/features/tenant/workspaceApi';
import AccountAuthorization from './AccountAuthorization.vue';
import AccountSpendDrawer from './AccountSpendDrawer.vue';
import AccountIcon from './AccountIcon.vue';
const user=useUserStore(),route=useRoute();
const teamManager=computed(()=>!!user.me?.teamWorkspace&&canSuperviseTeam(user.me?.memberRole));
const all=computed(()=>teamManager.value&&route.query.scope==='team');
const accounts=ref<AccountBinding[]>([]),members=ref<WorkspaceDirectoryMember[]>([]),detail=ref<AccountBinding>(),loading=ref(false),error=ref('');
let request=0;
function holder(binding:AccountBinding) {
  const m=members.value.find(member=>member.userId===binding.bound_user_id);
  return m?(m.nickname||m.phone)+' · '+teamRoleLabel(m.role):binding.bound_user_id===user.me?.userId?'本人':'团队成员';
}
async function load(){
  const id=++request;loading.value=true;error.value='';
  try{
    const [rows,dir]=await Promise.all([workspaceAccounts(),workspaceDirectory()]);
    if(id===request&&all.value){accounts.value=rows.filter(a=>a.status!=='RELEASED');members.value=dir.members;}
  }catch(e){if(id===request)error.value=requestFailure(e).message;}
  finally{if(id===request)loading.value=false;}
}
watch(all,value=>{detail.value=undefined;if(value)void load();else{request++;accounts.value=[];members.value=[];}},{immediate:true});
</script>
