<template>
  <div class="av4-stack">
    <section class="av4-card">
      <div class="av4-card-head"><h2>当前套餐</h2><router-link v-if="canPurchase" class="av4-button" to="/subscription">订阅与套餐</router-link></div>
      <dl class="av4-kv">
        <div><dt>当前服务</dt><dd>{{ user.me?.tenantName || '—' }}</dd></div>
        <div><dt>套餐状态</dt><dd>{{ user.me?.displayPlanName || '无有效套餐' }} · {{ user.me?.teamWorkspace?'团队协作':'个人工作' }}</dd></div>
        <div><dt>服务周期截止</dt><dd>{{ time(user.me?.periodEnd) }}</dd></div>
        <div><dt>本人用量范围</dt><dd>{{ fullView?'查看本团队任务':'仅查看本人任务' }}</dd></div>
      </dl>
    </section>
    <section class="av4-card"><h2>{{ fullView?'团队用量':'本人用量' }}</h2><PointTaskDetails :owner="fullView" :refresh-key="0" :initial-filter="filter" :key="filterKey" /></section>
  </div>
</template>
<script setup lang="ts">
import { computed } from 'vue';
import { useRoute } from 'vue-router';
import { useUserStore } from '@/stores/user';
import { canSuperviseTeam } from '@/features/tenant/accountNavigation';
import PointTaskDetails from './PointTaskDetails.vue';
import { time } from './accountFormat';
const user=useUserStore(),route=useRoute();
const fullView=computed(()=>canSuperviseTeam(user.me?.memberRole));
const canPurchase=computed(()=>user.me?.memberRole==='OWNER'||user.me?.memberRole==='FINANCE'||user.me?.memberRoles?.includes('FINANCE'));
const read=(key:string)=>typeof route.query[key]==='string'?route.query[key] as string:undefined;
const filter=computed(()=>({binding:read('binding'),from:read('from'),to:read('to'),actor:fullView.value?read('actor'):undefined}));
const filterKey=computed(()=>JSON.stringify(filter.value));
</script>
