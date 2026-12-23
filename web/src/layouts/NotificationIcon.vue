<template>
  <span class="notice-icon" aria-hidden="true">
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
      <g v-if="kind === 'success'">
        <circle cx="12" cy="12" r="9.5" />
        <path d="m7.5 12 3 3 6-6" />
      </g>
      <path v-else-if="kind === 'decision'" d="m2 18 6-6 4 4L22 5m-7 0h7v7" />
      <path v-else-if="kind === 'notice'" d="M12 2c1.5 7 3 8.5 10 10-7 1.5-8.5 3-10 10-1.5-7-3-8.5-10-10C9 10.5 10.5 9 12 2Z" />
      <path v-else d="M10.6 3.9a1.6 1.6 0 0 1 2.8 0l8.7 15a1.5 1.5 0 0 1-1.3 2.2H3.2a1.5 1.5 0 0 1-1.3-2.2ZM12 9v4.5m0 3.5v.1" />
    </svg>
  </span>
</template>
<script setup lang="ts">
import type { ReminderKind } from '@/features/tenant/inboxPresentation';
defineProps<{ kind: ReminderKind }>();
</script>
<style scoped>
.notice-icon {
  flex: none; display: grid; place-items: center; width: var(--icon-size, 26px);
  height: var(--icon-size, 26px); border-radius: 10px; color: var(--notice-color); background: var(--notice-bg);
}
svg { width: 56%; }
</style>
