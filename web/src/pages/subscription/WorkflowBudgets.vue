<template>
  <section class="acct-card budget">
    <div class="summary"><h2 class="acct-card__t">自动扣分预算</h2>
      <span class="subscription-muted">仅所有者可授权 · 按北京时间自然月生效</span>
    </div>
    <p role="alert" v-if="error && !selected">{{ error }} <button class="link-act" @click="load">刷新</button></p>
    <div v-for="row in rows" :key="row.workflow" class="line">
      <div><strong>{{ row.scope }}</strong><small>{{ row.month }} · {{ row.limitPoints?'本月上限 '+count(row.limitPoints)+' 积分':row.enabled?'未授权':'暂未配置计量' }}</small></div>
      <div>已扣 {{ count(row.spent) }} · 待结算预算 {{ count(row.held) }}</div>
      <div class="tools">
        <button v-if="row.limitPoints" class="link-act" @click="edit(row,true)">撤销</button>
        <button class="obtn" :disabled="!row.enabled" @click="edit(row,false)">{{ row.limitPoints?'调整预算':'设置预算' }}</button>
      </div>
    </div>
    <el-dialog v-model="open" :title="revoke?'撤销自动扣分授权':'确认自动扣分预算'" width="min(460px,94vw)" @closed="selected=undefined;error=''">
      <template v-if="selected">
        <strong>{{ selected.scope }} · {{ selected.month }}</strong>
        <p v-if="revoke">撤销后不再发起新的计费任务，已提交的任务按原约定结算。</p>
        <template v-else>
          <p>授权预算内，有业务权限的账户在可用积分大于 0 时即可发起任务，不预扣、不冻结积分。已扣和待结算预算合计不能超过上限。</p>
          <p>成功交付后按实际用量扣分。余额不足时记为欠分，不影响本次交付；下次充值先抵欠分，不自动增购。</p>
          <p v-if="selected.workflow === 'RECOMMENDATION'">每次推荐最多扣 {{ count(selected.perTaskCap ?? 0) }} 积分。未授权时仅做同类目筛选。</p>
          <p v-else>仅限盯盘自动生成素材，基础检查无需授权。</p>
          <label>本月累计上限（积分）
            <el-input-number v-model="amount" :min="minimum" :max="1000000000" :precision="0" controls-position="right" />
          </label>
          <p>本月已占用 {{ count(selected.held + selected.spent) }} 积分。月底、额度用尽、费率变更或撤销后停止新增扣分。</p>
        </template>
        <p v-if="error" role="alert">{{ error }}</p>
        <label class="budget-consent">
          <input type="checkbox" v-model="checked" />
          <span v-if="revoke">确认撤销本项授权</span>
          <span v-else>我同意按实际用量自动扣分，欠分由后续充值抵扣</span>
        </label>
      </template>
      <template #footer>
        <el-button :disabled="busy" @click="open=false">取消</el-button>
        <el-button type="primary" :disabled="!checked || !revoke && !amount" :loading="busy" @click="save">{{ revoke?'确认撤销':'确认授权' }}</el-button>
      </template>
    </el-dialog>
  </section>
</template>
<script setup lang="ts">
import { computed, ref, onMounted, onUnmounted } from 'vue';
import { apiGet, apiPut } from '@/api/http';
import { requestFailure } from '@/api/apiErrors';

interface Budget {
  workflow:string; month:string; revision:number; limitPoints:number; held:number;
  spent:number; perTaskCap?:number; tariff:string; scope:string; enabled:boolean;
}
const base='/api/v1/billing/workflow-budgets';
const rows=ref<Budget[]>([]), selected=ref<Budget>(), amount=ref<number>(), error=ref('');
const open=ref(false), checked=ref(false), revoke=ref(false), busy=ref(false);
const count=(n:number)=>n.toLocaleString('zh-CN');
const minimum=computed(()=>selected.value ? Math.max(1,selected.value.held+selected.value.spent) : 1);
const cancel=new AbortController();
async function load(){
  error.value='';
  try{ rows.value=await apiGet<Budget[]>(base,{signal:cancel.signal}); }
  catch(e){ error.value=requestFailure(e).message; }
}
function edit(row:Budget,stop:boolean){
  selected.value=row;revoke.value=stop;amount.value=row.limitPoints||undefined;
  error.value='';checked.value=false;open.value=true;
}
async function save(){
  if(!selected.value||busy.value||!checked.value)return;
  const {workflow,month,revision,tariff}=selected.value;
  busy.value=true;error.value='';
  try{
    await apiPut(base+'/'+workflow,{month,revision,tariff,confirmed:true,limitPoints:revoke.value?0:amount.value});
    open.value=false;await load();
  }catch(e){checked.value=false;error.value=requestFailure(e).message;}
  finally{busy.value=false;}
}
onMounted(load);
onUnmounted(()=>cancel.abort());
</script>
<style scoped>
.budget{margin:16px 0;font-size:14px}
.summary,.line,.tools{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.line{border-top:1px solid var(--el-border-color-lighter);padding:14px 0 4px;margin-top:12px}
.line>div:first-child{min-width:200px}
small{display:block;color:var(--el-text-color-secondary);margin-top:4px}
p{margin:12px 0;line-height:1.7}
p[role=alert]{color:var(--el-color-danger)}
.budget-consent{display:flex;align-items:flex-start;gap:8px;line-height:1.5;cursor:pointer}
.budget-consent input{flex:none;width:16px;height:16px;margin:3px 0 0;accent-color:var(--el-color-primary)}
.budget :deep(.el-dialog__footer .el-button){padding-inline:16px;border:1px solid var(--el-border-color)}
@media(max-width:600px){.tools{margin-left:auto}.line>div:first-child{width:100%}}
</style>
