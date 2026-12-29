<template>
  <aside v-if="!closed" class="setup-banner" aria-label="投放准备">
    <img src="/shigexiang-logo.svg" alt="" width="24" height="24">
    <p>{{ messages[mode] }}</p>
    <div class="setup-actions">
      <button v-if="mode === 'ready'" class="primary" type="button" @click="$emit('create')">创建投放计划</button>
      <template v-else>
        <router-link v-if="mode !== 'connected'" class="primary" to="/authorization">授权广告账户</router-link>
        <router-link v-if="mode !== 'subscribed'" :class="{ primary: mode === 'connected' }" to="/subscription">查看服务套餐</router-link>
      </template>
    </div>
    <button type="button" aria-label="关闭投放准备提示" @click="closed = true"><el-icon><Close /></el-icon></button>
  </aside>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { Close } from '@element-plus/icons-vue';

const messages = {
  ready: '投放准备已完成。创建首个投放计划，让小灵帮你准备素材、关注投放表现。',
  new: '可免费授权 1 个千川广告账户，开通套餐后即可制作素材和投放广告。',
  connected: '广告账户已连接。开通服务套餐，使用智能素材生成、爆款复刻与盯盘优化。',
  subscribed: '服务套餐已开通。授权千川广告账户后，即可同步商品和投放数据。',
  reconnect: '重新授权千川广告账户，即可在剩余免费期内查看投放数据。',
};
defineProps<{ mode: keyof typeof messages }>();
defineEmits<{ create: [] }>();
const closed = ref(false);
</script>

<style scoped>
.setup-banner { display: flex; align-items: center; gap: 12px; margin-bottom: 20px; padding: 10px 10px 10px 18px; border-radius: 12px; background: #eeedff; color: #424363; }
.setup-banner p { flex: 1; margin: 0; font-size: 14px; line-height: 22px; }
.setup-actions { display: flex; align-items: center; gap: 18px; }
.setup-actions :is(a, button) { display: inline-flex; align-items: center; justify-content: center; min-height: 34px; color: #514df1; font-size: 14px; font-weight: 600; white-space: nowrap; text-decoration: none; border: 0; cursor: pointer; }
.setup-actions a:hover { text-decoration: underline; }
.setup-actions .primary { padding: 0 16px; border-radius: 9px; background: var(--el-color-primary); color: white; }
.setup-actions .primary:hover { background: #4845dc; text-decoration: none; }
.setup-banner > button { display: grid; place-items: center; width: 34px; height: 34px; border: 0; background: transparent; border-radius: 8px; color: #797ca3; font-size: 18px; cursor: pointer; }
.setup-banner > button:hover { background: #e1e0fc; color: #4348db; }
@media (max-width: 760px) {
  .setup-banner { display: grid; grid-template-columns: 22px 1fr 30px; align-items: start; gap: 10px 8px; padding: 12px; }
  .setup-banner > button { grid-area: 1 / 3; margin-top: -6px; }
  .setup-actions { grid-column: 2 / -1; gap: 12px; flex-wrap: wrap; }
  .setup-actions a, .setup-banner p { font-size: 13px; }
  .setup-actions .primary { padding: 0 12px; }
}
</style>
