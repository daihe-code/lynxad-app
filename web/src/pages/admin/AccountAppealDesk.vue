<template>
  <section>
    <div class="filters">
      <el-select v-model="status" aria-label="申诉状态" style="width:145px" @change="load">
        <el-option v-for="(text,key) in labels" :key="key" :label="text" :value="key"/>
      </el-select>
      <el-button @click="load" :loading="busy">刷新</el-button>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false"/>
    <el-table :data="rows" row-key="id" empty-text="暂无账号申诉">
      <el-table-column prop="id" label="申诉编号" min-width="230" />
      <el-table-column label="原手机号／事项" min-width="150"><template #default="{row}">{{ row.maskedPhone }} · {{ row.purpose==='ACCESS'?'登录':'注销' }}</template></el-table-column>
      <el-table-column label="核验依据" min-width="150"><template #default="{row}">{{ row.evidenceRef||'—' }}</template></el-table-column>
      <el-table-column label="操作" min-width="170"><template #default="{row}">
        <el-button v-if="row.status==='RECEIVED'&&row.subjectId" link type="primary" :disabled="busy" @click="propose(row)">登记核验</el-button>
        <el-button v-if="reviewer(row)" link type="primary" :disabled="busy" @click="commit(row,'CONFIRM')">确认核验结论</el-button>
        <el-button v-if="row.status==='RECEIVED'||reviewer(row)" link :disabled="busy" @click="commit(row,'DECLINE')">结案</el-button>
      </template></el-table-column>
    </el-table>
  </section>
</template>
<script setup lang="ts">
import {onMounted,ref} from 'vue';
import {ElMessageBox} from 'element-plus';
import {adminSession,decideAccountAppeal,listAccountAppeals,type AccountAppeal,type AccountAppealStatus} from '@/features/admin/adminApi';
const labels={RECEIVED:'待受理',REVIEW_PENDING:'待另一管理员复核',VERIFIED:'已登记核验',CLOSED:'已结案'};
const rows=ref<AccountAppeal[]>([]),status=ref<AccountAppealStatus>('RECEIVED'),busy=ref(false),error=ref('');
const reviewer=(row:AccountAppeal)=>row.status==='REVIEW_PENDING'&&!!adminSession.me&&row.proposer!==adminSession.me.id;
const msg=(e:unknown)=>e instanceof Error?e.message:'无法处理，请稍后重试';
let seq=0;
async function load(){
  const current=++seq;busy.value=true;error.value='';
  try{const list=await listAccountAppeals(status.value);if(current===seq)rows.value=list;}
  catch(e){if(current===seq)error.value=msg(e);}
  finally{if(current===seq)busy.value=false;}
}
async function propose(row:AccountAppeal){
  try{const result=await ElMessageBox.prompt('只填写已核验的客服工单编号，不录入证件或验证码。','登记身份核验',{
    inputPattern:/^[A-Za-z][A-Za-z0-9_/-]{5,79}$/,inputErrorMessage:'请输入有效的核验工单编号'});
    await commit(row,'PROPOSE',result.value);
  }catch { /* Dismissed. */ }
}
async function commit(row:AccountAppeal,action:'PROPOSE'|'CONFIRM'|'DECLINE',reference?:string){
  if(busy.value)return;
  if(action!=='PROPOSE')try{await ElMessageBox.confirm('只记录处理结论，不修改账号或签发登录凭证。','确认申诉处理');}catch{return;}
  busy.value=true;error.value='';
  try{await decideAccountAppeal(row,action,reference);await load();}
  catch(e){error.value=msg(e);}
  finally{busy.value=false;}
}
onMounted(load);
</script>
<style scoped>.filters{display:flex;gap:10px;margin-block:12px}</style>
