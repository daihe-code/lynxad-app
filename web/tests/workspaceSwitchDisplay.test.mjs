import assert from 'node:assert/strict';
import test from 'node:test';
import { workspaceSwitchRows } from '../src/features/tenant/workspaceSwitchDisplay.ts';

const personal={tenantId:'personal',membershipId:'pm',name:'个人服务',role:'OWNER'};
const team={tenantId:'team',membershipId:'tm',name:'烘焙团队',role:'ADMIN'};
const foreign={tenantId:'foreign',membershipId:'fm',name:'其他团队',role:'MEMBER'};
const details=[
  {...personal,isTeam:false,displayPlanName:'个人专业版',memberLimit:1,accountLimit:2},
  {...team,isTeam:true,displayPlanName:'团队高阶版',memberLimit:5,accountLimit:10},
  {...foreign,isTeam:true,displayPlanName:'团队尊享版',memberLimit:10,accountLimit:25},
];

test('切换弹窗把当前服务放首位，只展示可访问服务和各自的真实权益',()=>{
  const rows=workspaceSwitchRows([personal,team],details,{tenantId:'team'});
  assert.deepEqual(rows.map(row=>[row.tenantId,row.selected,row.icon,row.description]),[
    ['team',true,'users','团队高阶版 · 管理员 · 5 人 / 10 账户'],
    ['personal',false,'home','个人专业版 · 1 人 / 2 账户'],
  ]);
});

test('旧接口或陈旧成员摘要不冒充其他服务套餐，零广告账户名额不被吞掉',()=>{
  const rows=workspaceSwitchRows([personal,team],[
    {...details[0],accountLimit:0}, {...details[1],membershipId:'old'},
  ],{tenantId:'personal',displayPlanName:'其他版本'});
  assert.equal(rows[0].description,'个人专业版 · 1 人 / 0 账户');
  assert.equal(rows[1].description,'团队服务 · 管理员');
  assert.equal(workspaceSwitchRows([{...team,role:'OWNER'}],[])[0].icon,'grid');
});
