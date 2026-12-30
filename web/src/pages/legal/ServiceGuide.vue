<script setup lang="ts">
import LegalDocument from './LegalDocument.vue';
import source from './guide.md?raw';
</script>

<template>
  <LegalDocument :source="source" standalone />
</template>
