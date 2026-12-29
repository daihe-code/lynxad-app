<template>
  <div v-if="kind === 'monitor'" class="preview monitor" :class="{ expanded }">
    <div class="monitor-heading"><strong>消耗保护</strong>模拟示例</div>
    <ol>
      <li><time>14:20</time>消耗达到提醒金额</li>
      <li><time>14:21</time>核实已达到保护金额</li>
      <li><time>14:22</time>已按授权暂停计划</li>
    </ol>
  </div>
  <div v-else class="preview photos" :class="[kind, { expanded, strip }]">
    <template v-for="([label, subject], index) in frames[kind]" :key="label">
      <span v-if="index === 1" aria-hidden="true">{{ kind === 'drink' ? '+' : '→' }}</span>
      <span v-if="index === 2 && kind === 'drink'" aria-hidden="true">→</span>
      <div class="photo" role="img" :aria-label="label + '：' + subject">
        <span>{{ label }}</span>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
const frames = {
  dress: [
    ['商品原图', '蓝色碎花连衣裙'],
    ['商品卡', '模特在咖啡馆外展示版型'],
    ['视频示意', '模特在林荫道转身展示裙摆'],
  ],
  drink: [
    ['参考创意', '柠檬饮料和飞溅的冰块'],
    ['目标商品', '蜜桃气泡水'],
    ['复刻示意', '蜜桃气泡水和飞溅的冰块、果片与气泡'],
  ],
};
defineProps<{ kind: keyof typeof frames | 'monitor'; expanded?: boolean; strip?: boolean }>();
</script>

<style scoped>
.preview {
  height: 128px;
  display: flex;
  justify-content: center;
  border-radius: 11px;
  font-size: 12px;
  background: linear-gradient(120deg, #eeeeff, #f6f6ff);
}
.photos {
  align-items: center;
  background: linear-gradient(120deg, #eef5ff, #e5e9fb);
  padding: 7px;
  color: var(--secondary);
  container-type: inline-size;
}
.photos.drink { background: linear-gradient(120deg, #fff3dc, #fce7e9); }
.photos.expanded { height: auto; padding-block: 12px; }
.photos > span { width: min(8cqi, 24px); text-align: center; font-size: 16px; }
.photo {
  width: min(27cqi, 76px);
  aspect-ratio: 2 / 3;
  border: 2px solid #fff;
  border-radius: 8px;
  display: grid;
  place-items: end center;
  padding-bottom: 3px;
  box-shadow: 0 4px 10px #19173820;
  /* The dress and drink rows share one sprite, split at y=586 of 1254. */
  background: #fff url('./examples.webp') left top / 300% 214% no-repeat border-box;
}
.drink .photo { background-size: 300% 188%; background-position-y: bottom; }
.expanded .photo { width: min(27cqi, 117px); }
.photo:nth-of-type(2) { background-position-x: center; }
.photo:last-of-type { background-position-x: right; }
.dress .photo:last-child { margin-left: 5px; }
.photo span {
  font-size: 10px;
  line-height: 18px;
  padding: 0 5px;
  color: white;
  background: #121632b8;
  border-radius: 4px;
  white-space: nowrap;
}
.photos.strip { height: auto; padding: 0 0 24px; background: transparent; border-radius: 0; }
.strip > span { display: none; }
.strip .photo { position: relative; width: calc(100% / 3); box-shadow: none; border: 0; border-radius: 0; padding: 0; }
.strip .photo:first-of-type { border-radius: 9px 0 0 9px; }
.strip .photo:last-of-type { border-radius: 0 9px 9px 0; margin: 0; }
.strip .photo span { position: absolute; top: calc(100% + 6px); background: transparent; color: inherit; font-size: 11px; }
.monitor {
  flex-direction: column;
  padding: 0 18px;
  text-align: left;
  line-height: 25px;
}
.monitor.expanded { height: 176px; padding-inline: clamp(16px, 5vw, 28px); }
.monitor-heading { display: flex; justify-content: space-between; color: var(--secondary); margin-bottom: 3px; }
.monitor-heading strong { color: var(--accent); }
.monitor ol { list-style: none; padding: 0; margin: 0; }
.monitor li { display: flex; align-items: center; }
.monitor time { color: var(--secondary); font-variant-numeric: tabular-nums; display: flex; align-items: center; }
.monitor time::after {
  content: '';
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #7066ff;
  box-shadow: 0 0 0 4px #e1dfff;
  margin: 0 10px;
}
.monitor li:last-child { color: #00745f; font-weight: 600; }
.monitor li:last-child time::after { background: #09a982; box-shadow: 0 0 0 4px #d3f4e9; }
</style>
