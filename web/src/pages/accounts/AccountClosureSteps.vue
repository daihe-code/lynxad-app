<template>
  <ol class="av4-card closure-steps" aria-label="账号注销步骤">
    <li v-for="(label,index) in labels" :key="label" :aria-current="index+1===step?'step':undefined"><span>{{ index+1 }}</span>{{ label }}</li>
  </ol>
</template>
<script setup lang="ts">
defineProps<{step:1|2|3}>();
const labels=['确认注销范围','本人验证并提交','查看处理结果'];
</script>
<style scoped>
.closure-steps { display: grid; grid-template-columns: repeat(3,minmax(0,1fr)); gap: 6px; margin: 0; list-style: none; padding: 13px 20px; }
.closure-steps li { display: flex; gap: 8px; align-items: center; color: var(--av4-muted); font-size: 13px; }
.closure-steps li span { display: grid; place-items: center; flex: none; width: 24px; height: 24px; border-radius: 50%; background: var(--av4-soft); }
.closure-steps li[aria-current] { color: var(--av4-brand); font-weight: 650; }
.closure-steps li[aria-current] span { color: white; background: var(--color-primary); }
@media(max-width:520px){.closure-steps { padding: 12px; }.closure-steps li{gap:4px;font-size:11px}.closure-steps li span{width:20px;height:20px}}
</style>
