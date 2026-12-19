<template>
  <PlanOptimizationRules v-if="editing" ref="editor" :plan-id="planId" :plan="plan" :account-name="account?.accountName" @close="cancelEdit" @saved="savedRules" />
  <PlanOptimizationDetails v-if="mountedDetails" v-show="!editing" ref="details" :editing="!!editing" v-model:authorization-recovery="authorizationRecovery" :plan-id="planId" :plan="plan" :account="account" :start-in-history="startInHistory" :start-in-current="startInCurrent" :history-days="historyDays" @edit="editing = true" @close="emit('close')" @saved="emit('saved')" @data="emit('data', $event)" />
</template>
<script setup lang="ts">
import { ref } from 'vue';
import type { PlanListVo } from '@/features/delivery/deliveryApi';
import type { AccountVo } from '@/features/identity/oauthApi';
import PlanOptimizationRules from './PlanOptimizationRules.vue';
import PlanOptimizationDetails from './PlanOptimizationDetails.vue';
const props = defineProps<{ planId: string; plan?: PlanListVo; account?: AccountVo; startInSetup?: boolean; startInHistory?: boolean | 'KEY'; startInCurrent?: boolean; historyDays?: number; startInRuleReview?: boolean }>();
const emit = defineEmits<{ saved: []; close: []; data: [tab: string] }>();
const editing = ref(!!(props.startInRuleReview || props.startInSetup));
const mountedDetails = ref(!editing.value);
const editor = ref<InstanceType<typeof PlanOptimizationRules>>();
const details = ref<InstanceType<typeof PlanOptimizationDetails>>();
async function canDiscard() { return await editor.value?.canDiscard() ?? true; }
defineExpose({ canDiscard });
const authorizationRecovery = ref<'recheck' | 'reauthorize' | 'opened'>();
async function cancelEdit() {
  if (!await canDiscard()) return;
  if (props.startInSetup && !mountedDetails.value) emit('close');
  else { mountedDetails.value = true; editing.value = false; }
}
function savedRules() {
  emit('saved');
  mountedDetails.value = true;
  editing.value = false;
}
</script>
