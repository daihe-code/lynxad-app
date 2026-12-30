<script setup lang="ts">
import LegalDocument from './LegalDocument.vue';
import source from './privacy.md?raw';
</script>

<template>
  <LegalDocument :source="source" standalone />
</template>
