<template>
  <div class="account-pages account-v4 legacy-closure">
    <AccountModal title="注销本人账号" expanded :busy="busy" @close="emit('close')">
      <AccountClosureFlow :aftercare-user-id="aftercareUserId" :aftercare-token="aftercareToken" @close="emit('close')" @working="busy=$event" />
      <template #footer><span></span></template>
    </AccountModal>
  </div>
</template>
<script setup lang="ts">
import AccountModal from './AccountModal.vue';
import AccountClosureFlow from './AccountClosureFlow.vue';
import {ref} from 'vue';
import './account.css';
import './account-v4.css';
defineProps<{aftercareUserId?:string;aftercareToken?:string}>();
const emit=defineEmits<{close:[]}>();
const busy=ref(false);
</script>
<style scoped>.legacy-closure{display:contents}</style>
