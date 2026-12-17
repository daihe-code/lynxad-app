import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { materialGenerationProgress as progress } from '../src/features/delivery/materialGenerationProgress.ts';
import { requestFailure } from '../src/api/apiErrors.ts';

const counts = (...pairs) => pairs.map(([completed,total]) => ({ completed, total }));

test('总进度以和文字相同的成品数量为准，不停在引擎的 1%', () => {
  const c = counts([0,1], [4,4], [0,1], [0,6]);
  assert.deepEqual(progress(c, 'RUNNING', 1), { completed: 4, total: 12, percent: 33 });
  assert.deepEqual(progress(counts([0,2], [6,6], [2,3], [0,10]), 'RUNNING', 1), { completed: 8, total: 21, percent: 38 });
  assert.equal(progress(counts([0,12]), 'RUNNING', 50).percent, 0);
  assert.equal(progress([{ completed: 4, total: 12, failed: 2 }], 'RUNNING', 1).percent, 33);
});

test('无法核对总数时不编造分母，仍使用服务端阶段进度', () => {
  assert.deepEqual(progress(counts([4,4], [0,null]), 'RUNNING', 16), { completed: 4, total: null, percent: 16 });
  assert.equal(progress([], 'QUEUED', 1).percent, 1);
  assert.equal(progress(counts([0,0]), 'SUBMITTING', Number.NaN).percent, 0);
});

test('转入同步不倒退，未真正结束不显示 100%', () => {
  assert.equal(progress(counts([11,12]), 'RUNNING', 1).percent, 92);
  assert.equal(progress(counts([11,12]), 'IMPORTING', 80).percent, 92);
  assert.equal(progress(counts([12,12]), 'IMPORTING', 100).percent, 99);
  assert.equal(progress(counts([12,12]), 'RUNNING', 100).percent, 99);
  assert.equal(progress(counts([4,12]), 'IMPORTING', 91).percent, 91);
  assert.equal(progress(counts([12,12]), 'SUCCEEDED', 99).percent, 100);
});

test('用户进度页统一显示生成中，不展示后台同步', () => {
  const page = readFileSync(new URL('../src/pages/campaigns/create/MaterialGenerationProgress.vue', import.meta.url), 'utf8');
  assert.match(page, /class="gauge__cap">生成中/);
  assert.doesNotMatch(page, /千川|同步中|正在登记|waiting_muse|账号|限流/);
});

test('批量生成期间仅多商品显示已就绪的只读预览，结束后开放编辑和发布', () => {
  const page = readFileSync(new URL('../src/pages/campaigns/create/CreateMaterialsStep.vue', import.meta.url), 'utf8');
  const branches = page.match(/<template v-if="batchRunning">([\s\S]*?)<\/template>\s*<template v-else>([\s\S]*?)<\/main>/);
  assert.ok(branches, '应分别保留批量生成进度和素材结果分支');
  const [, running, results] = branches;
  assert.doesNotMatch(page, /waiting_muse|video_slot_resume|showCompletedVideos/);
  assert.match(running, /<MaterialGenerationProgress\b/);
  assert.match(running, /v-if="productRows.length"/);
  assert.match(page, /m.productId === run.productId && run.readyIds.includes\(m.id\) && materialHasPreview\(m\)/);
  assert.deepEqual([...running.matchAll(/@click="([^"]+)"/g)].map(m => m[1]), ['earlyPreviewId = item.id']);
  assert.doesNotMatch(running, /发布投放|编辑素材|删除素材/);
  assert.match(page, /<button v-if="!batchRunning" class="btn-next-primary"/);
  assert.match(results, /<MaterialPreview\b/);
  assert.match(results, /@click="openSyncPreview\(m\)">预览素材<\/button>/);
  assert.match(results, /@click="openAudioPreview\(issue\)">预览素材<\/button>/);
});

test('余额预检错误复用数量校验提示，不清空选择或先进入进度', () => {
  const message = '本次预计需要 800 积分，当前可用 700 积分，差 100 积分';
  const rejection = requestFailure({ code: 1903, message }, { method: 'POST' });
  assert.equal(rejection.message, message);
  assert.equal(rejection.automaticRetry, false);

  const materials = readFileSync(new URL('../src/pages/campaigns/create/CreateMaterialsStep.vue', import.meta.url), 'utf8');
  const wizard = readFileSync(new URL('../src/pages/campaigns/Create.vue', import.meta.url), 'utf8');
  const submit = materials.slice(materials.indexOf('function submitGeneration()'), materials.indexOf('function deferGeneration()'));
  assert.match(materials, /class="generation-count-error" role="alert">\{\{ generationCountError \|\| generationSubmitError \}\}/);
  assert.match(submit, /emit\('generate', \[\.\.\.generationIds\.value\], generationVideoStyle\.value, \{ \.\.\.requestedCounts\.value \},/);
  assert.match(submit, /message => \{ generationSubmitError\.value = message; \}/);
  assert.doesNotMatch(submit.slice(0, submit.indexOf('else {')), /generationOpen\.value = false|requestedCounts\.value =|generationIds\.value =/);
  assert.match(wizard, /if \(failure\.code === 1903 && onInsufficient\) \{ onInsufficient\(failure\.message\); return; \}/);
});
