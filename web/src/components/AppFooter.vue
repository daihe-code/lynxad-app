<template>
  <footer class="app-footer">
    <div class="app-footer__inner">
      <p>© 2026 拾个向 · {{ BRAND_TAGLINE }}</p>
      <nav aria-label="页脚导航">
        <router-link to="/legal/terms">用户服务协议</router-link>
        <router-link to="/legal/guide">服务指南</router-link>
        <router-link to="/legal/privacy">隐私政策</router-link>
      </nav>
    </div>
  </footer>
</template>

<script setup lang="ts">
import { BRAND_TAGLINE } from "@/brand";
</script>

<style scoped>
.app-footer {
  flex: none;
  background: #1a1a32;
  color: rgb(255 255 255 / 70%);
  font-size: 13px;
  line-height: 1.4;
}
.mg-main + .app-footer { margin-top: 48px; }
.app-footer__inner {
  max-width: 1128px;
  margin-inline: auto;
  padding: 23px 24px;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 14px 24px;
}
.app-footer p { margin: 0; }
.app-footer nav { display: flex; flex-wrap: wrap; justify-content: center; gap: 10px 28px; }
.app-footer a { color: rgb(255 255 255 / 85%); text-decoration: none; }
.app-footer a:hover, .app-footer a:focus-visible { color: white; text-decoration: underline; text-underline-offset: 4px; }
@media (max-width: 600px) {
  .app-footer__inner { flex-direction: column; padding: 20px 16px; text-align: center; }
}
</style>
