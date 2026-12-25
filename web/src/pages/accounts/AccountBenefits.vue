<template>
  <SubscriptionBilling :key="[user.me?.tenantId,user.me?.memberRole,filterKey].join(':')" :initial-filter="hasFilter?filter:undefined" />
</template>
<script setup lang="ts">
import { computed } from 'vue';
import { useRoute } from 'vue-router';
import { useUserStore } from '@/stores/user';
import SubscriptionBilling from '../subscription/SubscriptionBilling.vue';
const user=useUserStore(),route=useRoute();
const read=(key:string)=>typeof route.query[key]==='string'?route.query[key] as string:undefined;
const filter=computed(()=>({binding:read('binding'),from:read('from'),to:read('to')}));
const hasFilter=computed(()=>Object.values(filter.value).some(Boolean));
const filterKey=computed(()=>JSON.stringify(filter.value));
</script>
