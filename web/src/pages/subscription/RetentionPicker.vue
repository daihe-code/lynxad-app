<template>
  <div class="retention-picker">
    <p>选择下期保留资源。请在生效前在工作空间内完成调整；系统不会自动解绑、停用或删除资料。</p>
    <fieldset v-for="group in groups" :key="group.key">
      <legend>{{ group.label }}（{{ modelValue[group.key].length }}/{{ options.target[group.key] }}）</legend>
      <span v-if="!options[group.key].length">暂无</span>
      <el-checkbox v-for="row in options[group.key]" :key="row.id" :model-value="modelValue[group.key].includes(row.id)"
        :disabled="disabled || row.required || (!modelValue[group.key].includes(row.id) && modelValue[group.key].length >= options.target[group.key])"
        @change="set(group.key, row.id, $event === true)">{{ row.name }}</el-checkbox>
    </fieldset>
  </div>
</template>
<script setup lang="ts">
import type { RetentionChoice, RetentionOptions } from '@/features/billing/contractApi';
const props=defineProps<{ options: RetentionOptions; modelValue: RetentionChoice; disabled?: boolean }>();
const emit=defineEmits<{ 'update:modelValue':[RetentionChoice] }>();
const groups = [{ key:'accounts', label:'广告账户' },{ key:'members', label:'成员' },{ key:'spaces', label:'客户空间' }] as const;
function set(group:keyof RetentionChoice,id:string,checked:boolean) {
  const prior=props.modelValue[group];
  emit('update:modelValue',{ ...props.modelValue, [group]: checked ? Array.from(new Set([...prior,id])) : prior.filter(x=>x!==id) });
}
</script>
<style scoped>
.retention-picker { display: grid; gap: 8px; }
fieldset { border: 1px solid var(--el-border-color); border-radius: 8px; padding: 4px 8px; min-width: 0; }
.el-checkbox { max-width: 100%; margin-right: 12px; }
:deep(.el-checkbox__label) { white-space: normal; overflow-wrap: anywhere; }
</style>
