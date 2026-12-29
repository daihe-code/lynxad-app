<template>
  <el-dialog v-model="open" :title="title" width="426px" align-center append-to-body
    class="campaign-dialog campaign-create-check" modal-class="campaign-create-overlay" destroy-on-close>
    <template v-if="both">
      <p>两项操作顺序不限，已完成的进度将保留。</p>
      <div class="step">
        <div><strong>授权广告账户</strong><small>{{ mode === 'new' ? '可免费授权 1 个千川广告账户' : '重新连接千川广告账户' }}</small></div>
        <router-link to="/authorization">去授权</router-link>
      </div>
      <div class="step">
        <div><strong>选择服务套餐</strong><small>开通素材制作、广告投放及盯盘优化服务</small></div>
        <router-link to="/subscription">查看套餐</router-link>
      </div>
    </template>
    <p v-else-if="mode === 'connected'">广告账户已授权，开通服务后即可使用智能素材生成、爆款复刻及盯盘优化。</p>
    <p v-else>服务套餐已开通，连接千川账户后即可同步商品及投放信息。授权不会自动启动广告。</p>
    <template #footer>
      <button type="button" :class="{ outline: both }" @click="open = false">{{ both ? '暂时不创建' : mode === 'connected' ? '暂时不开通' : '暂时跳过' }}</button>
      <router-link v-if="mode === 'connected'" class="primary" to="/subscription">查看服务套餐</router-link>
      <router-link v-if="mode === 'subscribed'" class="primary" to="/authorization">去授权账户</router-link>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed } from 'vue';

const open = defineModel<boolean>({ required: true });
const props = defineProps<{ mode: 'new' | 'reconnect' | 'connected' | 'subscribed' }>();
const both = computed(() => props.mode === 'new' || props.mode === 'reconnect');
const title = computed(() => both.value ? '创建投放计划前，请完成以下准备'
  : props.mode === 'connected' ? '开通服务套餐，继续创建投放计划' : '授权广告账户，继续创建投放计划');
</script>

<style scoped>
:global(.campaign-create-overlay.el-overlay) { background: #1a1b2e66; }
:global(.campaign-create-check.el-dialog) { border-radius: 16px; }
:global(.campaign-create-check .el-dialog__header) { padding: 22px 48px 12px 22px; border: none; }
:global(.campaign-create-check .el-dialog__title) { font-size: 16px; font-weight: 700; }
:global(.campaign-create-check .el-dialog__headerbtn) { right: 14px; top: 18px; }
:global(.campaign-create-check .el-dialog__body) { padding: 0 22px; max-height: calc(100dvh - 180px); }
:global(.campaign-create-check .el-dialog__footer) { padding: 18px 22px 22px; margin: 0; border: none; }
p { margin: 0; font-size: 13px; line-height: 23px; color: #616789; }
.step { display: flex; align-items: center; justify-content: space-between; gap: 12px; border-top: 1px solid #e9eaf7; padding: 14px 0; }
p + .step { margin-top: 18px; }
.step strong, .step small { display: block; line-height: 20px; }
.step strong { color: #1a1b2e; font-size: 14px; }
.step small { color: #616789; font-size: 12px; }
a, button { display: inline-flex; align-items: center; flex: none; box-sizing: border-box; background: transparent; color: #424363; font: inherit; font-size: 13px; font-weight: 600; padding: 0; min-height: 34px; border: 0; border-radius: 8px; text-decoration: none; cursor: pointer; }
a, .outline { padding: 0 13px; border: 1px solid #e0e3f5; }
a { color: #514df1; }
a:hover, button:hover { background: #f4f4ff; }
.primary { color: #fff; background: #575cf6; border-color: transparent; }
.primary:hover { background: #4348db; }
@media (max-width: 420px) { .step { gap: 6px; } .step a { padding: 0 9px; } }
</style>
