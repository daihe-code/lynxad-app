<template>
  <main class="appeal">
    <router-link to="/login">返回登录</router-link>
    <h1>账号申诉</h1>
    <el-tabs v-model="tab">
      <el-tab-pane name="submit" label="提交申诉">
        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="原绑定手机号"><el-input v-model.trim="phone" maxlength="11" inputmode="numeric" autocomplete="off" /></el-form-item>
          <el-form-item label="申诉事项"><el-radio-group v-model="purpose"><el-radio value="ACCESS">无法登录</el-radio><el-radio value="CLOSURE">需要注销</el-radio></el-radio-group></el-form-item>
          <el-button type="primary" native-type="submit" :disabled="!phone" :loading="busy">提交</el-button>
        </el-form>
        <section v-if="receipt" role="status">
          <p>请保存工单编号和查询码。联系原服务客服完成身份核验时，只提供工单编号。</p>
          <p>工单编号：<code>{{ receipt.progress.id }}</code></p>
          <p>查询码：<code>{{ receipt.token }}</code></p>
        </section>
      </el-tab-pane>
      <el-tab-pane name="progress" label="查进度">
        <el-form label-position="top" @submit.prevent="query">
          <el-form-item label="工单编号"><el-input v-model.trim="id" maxlength="36" autocomplete="off" /></el-form-item>
          <el-form-item label="查询码"><el-input v-model.trim="token" type="password" maxlength="64" autocomplete="off" /></el-form-item>
          <el-button type="primary" native-type="submit" :disabled="!id||!token" :loading="busy">查询</el-button>
        </el-form>
        <p v-if="progress" role="status">{{ progress.status==='REVIEWED'?'核验已记录，请沿原客服工单查看下一步。':'等待核对' }}</p>
      </el-tab-pane>
    </el-tabs>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
  </main>
</template>
<script setup lang="ts">
import {ref,watch} from 'vue';
import {useRoute} from 'vue-router';
import {apiPost} from '@/api/http';
import {requestFailure} from '@/api/apiErrors';
type Progress={id:string;status:'PROCESSING'|'REVIEWED';updatedAt:string};
const base='/api/v1/tenant/auth/account-recovery';
const opts={headers:{'X-Quiet-Request':'true'}};
const route=useRoute();
const tab=ref('submit'),phone=ref(''),purpose=ref<'ACCESS'|'CLOSURE'>(route.query.purpose==='CLOSURE'?'CLOSURE':'ACCESS'),id=ref(''),token=ref('');
const receipt=ref<{progress:Progress;token:string}>(),progress=ref<Progress>(),busy=ref(false),error=ref('');
watch(tab,()=>{error.value='';});
async function submit(){
  if(busy.value)return;
  if(!/^1[3-9]\d{9}$/.test(phone.value)){error.value='请填写正确的原手机号';return;}
  busy.value=true;error.value='';
  try{const value=await apiPost<{progress:Progress;token:string}>(base+'/requests',{phone:phone.value,purpose:purpose.value},opts);
    receipt.value=value;id.value=value.progress.id;token.value=value.token;phone.value='';}
  catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
async function query(){
  if(busy.value)return;
  if(!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(id.value)||!/^[a-f0-9]{64}$/.test(token.value)){
    error.value='工单编号或查询码格式有误';return;
  }
  busy.value=true;error.value='';progress.value=undefined;
  try{progress.value=await apiPost<Progress>(base+'/progress',{id:id.value,token:token.value},opts);}
  catch(e){error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
</script>
<style scoped>
.appeal{margin:40px auto;padding:24px;width:min(520px,94%);background:rgb(var(--c-surface));overflow-wrap:anywhere}
.appeal h1{font-size:24px;margin-block:12px}.appeal p{margin:12px 0}
</style>
