<template>
  <ReferenceModal title="素材导演稿" :width="760" @close="emit('close')">
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="!packet" role="status">正在读取导演稿…</p>
    <div v-else class="director-body">
      <h3>{{ packet.direction.premise }}</h3>
      <p>{{ routes[packet.direction.route] || packet.direction.route }} · {{ packet.campaign.ratio }}<template v-if="packet.duration_seconds"> · 计划 {{ packet.duration_seconds }} 秒</template></p>
      <dl><dt>拍法</dt><dd>{{ packet.direction.reason }}。{{ packet.direction.camera }}</dd>
        <dt>给谁看</dt><dd>{{ packet.buyer.audience }}：{{ packet.buyer.need }}</dd>
        <dt>买家理由</dt><dd>{{ packet.buyer.benefit }}<br />依据：{{ packet.buyer.evidence }}</dd>
        <dt>画幅与美术</dt><dd>{{ packet.campaign.ratio_reason }}。{{ packet.campaign.palette }}；{{ packet.campaign.lighting }}；{{ packet.campaign.setting }}</dd>
        <dt>参考图</dt><dd><ol><li v-for="(role, i) in packet.campaign.reference_roles" :key="i">{{ role }}</li></ol></dd>
      </dl>
      <section v-if="packet.shots.length || packet.frames.length">
        <h4>{{ packet.shots.length ? '分镜与口播' : '逐张图文' }}</h4>
        <ol v-if="packet.shots.length" class="director-sequence"><li v-for="shot in packet.shots" :key="shot.start">
          <b>{{ shot.start }}–{{ shot.end }} 秒</b> · {{ shot.scene }} · 参考图 {{ shot.reference }}<br />{{ shot.visual }}<br />
          <span v-if="shot.line">「{{ shot.line }}」{{ shot.delivery }}</span><br />声音：{{ shot.cue }}
        </li></ol>
        <ol v-else class="director-sequence"><li v-for="(frame, i) in packet.frames" :key="i">
          <b>{{ frameRoles[frame.role] || frame.role }}</b> · 参考图 {{ frame.reference }}<br />{{ frame.visual }}<br />预览文案：{{ frame.caption }}
          <template v-if="frame.spoken"><br />旁白：{{ frame.spoken }}</template>
        </li></ol>
      </section>
      <section v-if="packet.sound"><h4>声音设计</h4><p>{{ packet.sound.voice }} · 大陆标准普通话</p>
        <p>{{ packet.sound.music }} · {{ packet.sound.bpm }} BPM。{{ packet.sound.cues }}</p><p>{{ packet.sound.why }}</p></section>
      <details v-for="prompt in packet.prompts" :key="prompt.role"><summary>{{ prompt.role }} · Muse 执行提示词</summary>
        <pre>{{ prompt.text }}</pre>
      </details>
    </div>
  </ReferenceModal>
</template>

<script setup lang="ts">
import { onUnmounted, ref } from 'vue';
import ReferenceModal from '../reference/ReferenceModal.vue';
import { creationGenerationDirector, type GenerationDirector } from '@/features/delivery/creationApi';

const props = defineProps<{ planId: string; materialId: string }>();
const emit = defineEmits<{ close: [] }>();
const routes: Record<string, string> = { demonstration:'使用演示', detail:'质感与细节', lifestyle:'生活方式', selection:'选购判断', micro_drama:'情境短剧' };
const frameRoles: Record<string, string> = { hook:'开场', detail:'细节', use:'使用', scale:'比例', selection:'选购', close:'收束' };
const packet = ref<GenerationDirector | null>(null), error = ref('');
const request = new AbortController();
onUnmounted(() => request.abort());
void creationGenerationDirector(props.planId, props.materialId, request.signal).then(value => {
  if (!request.signal.aborted) packet.value = value;
}).catch(() => { if (!request.signal.aborted) error.value = '导演稿暂不可用，请刷新后再试。'; });
</script>

<style scoped>
.director-body { display:grid; gap:12px; color:var(--foreground); line-height:1.6; }
.director-body :is(h3,h4,p,ol,dl,dd,pre) { margin:0; }
.director-body dl { display:grid; grid-template-columns:max-content minmax(0,1fr); gap:8px 12px; }
.director-body dt { font-weight:600; }
.director-body ol { padding-inline-start:1.4em; }
.director-sequence { display:grid; gap:8px; }
.director-body details { border-top:1px solid var(--border); padding-block-start:8px; }
.director-body summary { cursor:pointer; }
.director-body pre { padding:10px; white-space:pre-wrap; overflow-wrap:anywhere; background:var(--muted); border-radius:6px; font:inherit; }
</style>
