<template>
  <div class="welcome-page">
    <header class="welcome-header">
      <router-link to="/" class="welcome-brand" aria-label="拾个向 · 返回首页">
        <img src="/shigexiang-logo.svg" alt="" width="28" height="28">
        拾个向
      </router-link>
      <button type="button" class="text-action skip" :disabled="busy" @click="continueTo('/campaigns')">
        暂时跳过，进入工作台 <span aria-hidden="true">→</span>
      </button>
      <UserMenu fallback-name="新用户" />
    </header>

    <main class="welcome-content" aria-labelledby="welcome-title">
      <div class="greeting">
        <img src="/shigexiang-logo.svg" alt="" width="36" height="36">
        你好，我是小灵
      </div>
      <h1 id="welcome-title">你的 <span>AI 广告投放团队</span>已就位</h1>
      <p class="intro">帮你做素材、学爆款、盯投放，让你更专注生意</p>
      <p class="support">巨量引擎·巨量千川 <span>｜</span> 商品全域投放 · 直播全域投放</p>

      <section class="examples" aria-label="功能示例">
        <article v-for="item in examples" :key="item.kind">
          <WelcomePreview class="thumbnail" :kind="item.kind" />
          <h2>{{ item.title }}</h2>
          <p>{{ item.summary }}</p>
          <button type="button" class="text-action" aria-haspopup="dialog" @click="show(item)">
            {{ item.action }} <span aria-hidden="true">→</span>
          </button>
        </article>
      </section>

      <section class="preparation" aria-labelledby="start-title" :aria-busy="busy">
        <h2 id="start-title">开始你的第一次投放</h2>
        <ol class="steps">
          <li v-for="(step, index) in steps" :key="step" :aria-current="index === 0 ? 'step' : undefined">
            <span>{{ index + 1 }}</span>{{ step }}
          </li>
        </ol>
        <p>完成以下两项准备即可创建计划，顺序不限</p>
        <div class="choices">
          <section>
            <div>
              <h3>授权广告账户 <span>推荐先做</span></h3>
              <p>可免费授权 1 个千川账户</p>
              <p>官方API接入，无需密码，不会启动广告</p>
            </div>
            <button type="button" class="action primary" :disabled="busy" @click="continueTo('/authorization')">去授权账户</button>
          </section>
          <section>
            <div>
              <h3>选择服务套餐</h3>
              <p>开通素材生成、复刻与盯盘服务</p>
              <p>可先购买，稍后授权广告账户</p>
            </div>
            <button type="button" class="action" :disabled="busy" @click="continueTo('/subscription')">查看服务套餐</button>
          </section>
        </div>
      </section>
      <p class="guide">
        还没有千川广告账户？
        <button type="button" class="text-action" aria-haspopup="dialog" @click="show(guide)">
          查看开通指引 <span aria-hidden="true">→</span>
        </button>
      </p>
    </main>

    <dialog ref="dialog" aria-labelledby="detail-title" aria-describedby="detail-text"
            @click.self="dialog?.close()" @close="detail = null">
      <div v-if="detail" class="detail">
        <h2 id="detail-title">{{ detail.heading }}</h2>
        <WelcomePreview v-if="detail.kind" :kind="detail.kind" expanded />
        <p id="detail-text">{{ detail.description }}</p>
        <button type="button" class="action" autofocus @click="dialog?.close()">返回</button>
      </div>
    </dialog>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { ApiRequestError } from '@/api/apiErrors';
import UserMenu from '@/layouts/UserMenu.vue';
import { useUserStore } from '@/stores/user';
import WelcomePreview from './WelcomePreview.vue';

const user = useUserStore(), router = useRouter();
const busy = ref(false);
const steps = ['投放准备', '创建计划', '跟踪优化'];
const examples = [
  {
    kind: 'dress', title: '智能素材生成', action: '查看生成效果',
    summary: '一款商品，批量生成视频、商品卡和图文。',
    heading: '碎花连衣裙 · 素材示意',
    description: '用上身照展示连衣裙版型，用转身镜头展示裙摆。图片为设计示意。',
  },
  {
    kind: 'drink', title: '爆款复刻', action: '查看复刻示例',
    summary: '借鉴参考视频的创意和节奏，适配你的商品。',
    heading: '蜜桃气泡水 · 复刻示意',
    description: '借鉴柠檬饮料的冰块、果片与气泡飞溅构图，突出蜜桃气泡水的清爽口感。图片为设计示意。',
  },
  {
    kind: 'monitor', title: '智能盯盘优化', action: '查看盯盘过程',
    summary: '跟踪消耗与 ROI，识别风险和增长机会。',
    heading: '消耗保护 · 模拟场景',
    description: '当日消耗达到 400 元时提醒，达到 480 元并核实后按授权暂停。选择仅提醒时，等待你确认。实际执行时间受数据回传影响。',
  },
] as const;
const guide = {
  kind: null, heading: '开通指引',
  description: '请先在巨量千川完成开户，再返回本页授权。也可以暂时跳过，先浏览工作台。',
};
type Detail = typeof examples[number] | typeof guide;
const detail = ref<Detail | null>(null);
const dialog = ref<HTMLDialogElement>();

async function show(item: Detail) {
  detail.value = item;
  await nextTick();
  dialog.value?.showModal();
}

let previousTitle = '';
onMounted(() => { previousTitle = document.title; document.title = '欢迎加入拾个向'; });
onUnmounted(() => { document.title = previousTitle; });

async function continueTo(path: '/authorization' | '/subscription' | '/campaigns') {
  if (busy.value) return;
  busy.value = true;
  try {
    if (!user.welcomeAcknowledged) await user.finishWelcome();
    if (!user.welcomeAcknowledged) {
      ElMessage.error('引导状态暂未保存，请重试。');
      return;
    }
    await router.replace(path);
  } catch (error) {
    if (error instanceof ApiRequestError) error.notifyOnce(ElMessage.error);
    else ElMessage.error('页面暂时无法打开，请重试。');
  } finally {
    busy.value = false;
  }
}
</script>
<style scoped src="./welcome.css"></style>
