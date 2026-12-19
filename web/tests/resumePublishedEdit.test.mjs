import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { resumePublishedEdit } from '../src/features/delivery/resumePublishedEdit.ts';
import { resolvePlanWorkspaceStep } from '../src/features/delivery/planEditStep.ts';

const original = {contentEditDraftId:'draft',accountId:'account',awemeId:'aweme'};
const draft = (status='DRAFT', extra={}) => ({planId:'draft',accountId:'account',awemeId:'aweme',
  contentEdit:{targetPlanId:'lip-balm',status},...extra});
const step = (options={}) => resolvePlanWorkspaceStep({requested:undefined,mode:'edit',published:true,archived:false,viewDefault:4,...options});

test('修改接回同一计划的编辑草稿，保存待核查优先回素材页',()=>{
  assert.deepEqual(resumePublishedEdit('lip-balm',original,draft(),1),{draftId:'draft',step:1});
  assert.deepEqual(resumePublishedEdit('lip-balm',original,draft()),{draftId:'draft',step:3});
  for (const status of ['SAVING','UNCERTAIN']) {
    const resumed=resumePublishedEdit('lip-balm',original,draft(status),1);
    assert.equal(step({unfinishedEdit:resumed.step,lastEdited:2}),3);
  }
  assert.equal(step({requested:'2',unfinishedEdit:3}),2);
  assert.equal(step({mode:'view',unfinishedEdit:3}),4);
  assert.equal(step({mode:'transfer',unfinishedEdit:3}),2);
  assert.equal(step({archived:true,unfinishedEdit:3}),2);
  assert.equal(step(),4);
});

test('不接回其他计划、不同账户或已经收尾的草稿',()=>{
  assert.equal(resumePublishedEdit('paired-plan',original,draft()),undefined);
  for (const bad of [draft('SUCCEEDED'),draft('FAILED'),draft('DRAFT',{planId:'different'}),
    draft('DRAFT',{accountId:'other'}),draft('DRAFT',{awemeId:'other'}),draft('DRAFT',{contentEdit:undefined})])
    assert.equal(resumePublishedEdit('lip-balm',original,bad),undefined);
});

test('使用既有素材编辑器的新增、删除、重生成操作，打开时只读取不新建',()=>{
  const workspace=readFileSync(new URL('../src/pages/campaigns/PlanWorkspace.vue',import.meta.url),'utf8');
  const create=readFileSync(new URL('../src/pages/campaigns/Create.vue',import.meta.url),'utf8');
  const load=workspace.slice(workspace.indexOf('async function load()'),workspace.indexOf('function navigate('));
  assert.match(load,/editing\.value && canEdit\.value && !archivedPlan\.value/);
  assert.match(load,/await creationGet\(original\.contentEditDraftId\)/);
  assert.match(load,/contentDraftId\.value=resume\.draftId/);
  assert.doesNotMatch(load,/beginContentEdit\(|verifyContentEdit\(|creationFeedback\(|creationAddition\(/);
  assert.match(workspace,/<Create v-if="contentDraftId && \(step === 1 \|\| step === 3\)"[^\n]*:initial-plan-id="contentDraftId"/);
  assert.match(create,/<LiveMaterialsStep[^\n]*@generate-addition="generateAddition"[^\n]*@action="openAction"/);
  assert.match(create,/creationFeedback\(state\.value!, id, 'delete', body\)/);
  assert.match(create,/submitRevision\(state\.value!, id, body, next =>/);
  assert.match(create,/function openAction\(kind: 'regenerate'\|'delete', id: string\)/);
});

test('已投放计划的素材工作区不提示素材操作单独确认',()=>{
  const workspace=readFileSync(new URL('../src/pages/campaigns/PlanWorkspace.vue',import.meta.url),'utf8');
  assert.doesNotMatch(workspace,/素材操作单独确认|计划名称修改需保存/);
  assert.match(workspace,/class="btn-next-primary"[^\n]*@click="save"[^\n]*保存修改/);
});
