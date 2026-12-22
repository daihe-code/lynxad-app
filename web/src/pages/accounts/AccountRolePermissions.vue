<template>
  <AccountModal :title="'固定角色与账户权限'" description="团队管理权不等于他人广告账户操作权。" expanded @close="emit('close')">
    <div class="av4-stack">
      <div class="av4-table-scroll"><table class="av4-table role-permissions">
        <thead><tr><th scope="col">能力</th><th scope="col">所有者</th><th scope="col">管理员</th><th scope="col">协作成员</th></tr></thead>
        <tbody><tr v-for="[ability,owner,admin,member] in rows" :key="ability"><th scope="row">{{ ability }}</th><td>{{ owner }}</td><td>{{ admin }}</td><td>{{ member }}</td></tr></tbody>
      </table></div>
      <div class="av4-callout"><AccountIcon name="sparkle" />广告账户绑定人与人员角色分别记录。角色变化不会接管他人账户或改变原绑定，付费任务仍由所属服务结算。</div>
    </div>
    <template #footer><button class="av4-button av4-button--primary" type="button" @click="emit('close')">知道了</button></template>
  </AccountModal>
</template>
<script setup lang="ts">
import AccountModal from './AccountModal.vue';
import AccountIcon from './AccountIcon.vue';
const emit=defineEmits<{close:[]}>();
const rows=[
  ['自行绑定广告账户','可以','可以','可以'],
  ['创建、发布及调整计划','仅本人绑定','仅本人绑定','仅本人绑定'],
  ['查看其他成员广告账户','只读','只读','—'],
  ['停止他人账户的本站服务','管理员和协作成员','仅协作成员','—'],
  ['解除广告账户绑定','仅本人绑定','仅本人绑定','仅本人绑定'],
  ['添加或停用协作成员','可以','可以','—'],
  ['添加、修改、停用管理员','可以','—','—'],
  ['团队用量 / 本人用量','全团队','全团队','仅本人'],
  ['购买、财务、发票','可以','—','—'],
  ['所有权与关闭服务','可以','—','—'],
];
</script>
<style scoped>
.role-permissions { min-width: 440px; }
.role-permissions tbody th { background: none; color: var(--av4-ink); }
</style>
