import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import test from 'node:test';
import { compile } from 'vue';
import { parse } from 'vue/compiler-sfc';

function* vueFiles(path) {
  for (const entry of readdirSync(path, { withFileTypes: true })) {
    const file = new URL(entry.name + (entry.isDirectory() ? '/' : ''), path);
    if (entry.isDirectory()) yield* vueFiles(file);
    else if (entry.name.endsWith('.vue')) yield file;
  }
}

function* elements(node) {
  if (!node) return;
  if (node.type === 1) yield node;
  if (Array.isArray(node.children)) for (const child of node.children) yield* elements(child);
}

const pages = new URL('../src/pages/', import.meta.url);
function mediaElements(file, tags) {
  const { descriptor, errors } = parse(readFileSync(file, 'utf8'));
  assert.deepEqual(errors, [], file.pathname);
  return [...elements(descriptor.template?.ast)].filter(node => tags.includes(node.tag));
}

const attr = (node, name) => node.props.find(prop => prop.type === 6 && prop.name === name);
const blocksSaveMenu = node => node.props.some(prop => prop.name === 'on'
  && prop.arg?.content === 'contextmenu' && prop.modifiers.some(modifier => modifier.content === 'prevent'));

test('仅素材中心视频预览可按权限显示下载，其他播放器始终隐藏下载且不限制倍速或画中画', () => {
  const preview = new URL('creatives/AssetModal.vue', pages);
  for (const dir of ['creatives/', 'campaigns/create/']) {
    let checked = 0;
    for (const file of vueFiles(new URL(dir, pages))) {
      for (const node of mediaElements(file, ['video', 'audio'])) {
        const where = file.pathname + ':' + node.loc.start.line;
        if (file.href === preview.href && node.tag === 'video') {
          const render = compile(node.loc.source.replace('v-else-if', 'v-if'));
          for (const allowed of [undefined, false, 'true', true]) {
            const video = render({
              item: { id: 'video', type: 'VIDEO' }, previewUrls: { playUrl: '/video.mp4' },
              assetUrl: url => url, readDimensions() {}, previewFailed() {},
              allowVideoPreviewDownload: allowed,
            }, []);
            assert.equal(video.type, 'video');
            assert.equal(video.props.controlslist, allowed === true ? undefined : 'nodownload', where);
          }
        } else {
          assert.equal(attr(node, 'controlslist')?.value?.content, 'nodownload', where);
        }
        assert.equal(attr(node, 'disablepictureinpicture'), undefined, where);
        assert.ok(blocksSaveMenu(node), where);
        checked++;
      }
    }
    assert.ok(checked > 0, dir);
  }
});

test('素材预览弹窗保留原生播放控件，并隐藏视频、音频和图片的右键保存入口', () => {
  const file = new URL('creatives/AssetModal.vue', pages);
  const nodes = mediaElements(file, ['video', 'audio', 'img']);
  assert.equal(nodes.length, 3);
  for (const node of nodes) {
    assert.ok(blocksSaveMenu(node), node.tag);
    if (node.tag !== 'img') assert.ok(attr(node, 'controls'), node.tag);
  }
});
