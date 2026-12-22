"""Account v4 against a local production build. No external requests or real credentials."""
import os
import sys
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else None
START, END = "2025-01-01T00:00:00Z", "2099-01-01T00:00:00Z"


def edge_checks(browser):
    page, errors, writes = setup(browser, expired=True)
    visit(page, 'workspace', '账户概览')
    expect(page.locator('.overview')).to_contain_text('订阅已到期或暂停')
    visit(page, 'oauth', '广告账户')
    expect(page.get_by_text('＋ 绑定我的账户')).to_be_disabled()
    expect(page.locator('.accounts-list')).to_contain_text('店铺0')
    assert not errors and not writes
    page.close()

    page, errors, writes = setup(browser, full=True)
    visit(page, 'oauth', '广告账户')
    page.get_by_text('＋ 绑定我的账户').click()
    expect(page.locator('.authorization-add-modal')).to_contain_text('广告账户名额已满')
    assert not errors and not writes
    page.close()

    page, errors, writes = setup(browser, race=True)
    visit(page, 'team', '成员管理')
    page.get_by_text('＋ 添加成员').click()
    page.locator('.member-field input[type=tel]').fill('13800000000')
    page.get_by_text('发送验证码', exact=True).click()
    page.locator('input[autocomplete=one-time-code]').fill('123456')
    page.get_by_text('验证并添加', exact=True).click()
    expect(page.locator('.modal')).to_contain_text('本次未添加成员')
    assert len([path for _, path in writes if path.endswith('/join')]) == 1, writes
    assert not errors, errors
    page.close()


def responsive_checks(browser):
    page, errors, writes = setup(browser)
    for tab, title in [('workspace','账户概览'), ('oauth&scope=team','广告账户与授权'),
                       ('team','成员管理'), ('security','个人信息与安全'), ('logs', '操作记录')]:
        visit(page, tab, title)
        expect(page.locator('.acct-wrap .av4-card').first).to_be_visible()
        for width in [1920, 1440, 1366, 1280, 1024, 768, 390]:
            page.set_viewport_size(dict(width=width, height=820))
            page.evaluate('() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))')
            if width in [1280, 390]:
                shot(page, f'{tab.split("&")[0]}-{width}')
            rect = page.locator('.acct-wrap .av4-card').first.bounding_box()
            assert rect['x'] >= 0 and rect['x']+rect['width'] <= width+1, (tab, width, rect)
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), (tab, width)
            if width == 1280:
                assert abs(rect['x']-254) < 1, rect
                assert page.locator('.acct-head__h').evaluate("e => getComputedStyle(e).fontSize") == '26px'
    assert not errors and not writes, (errors, writes)
    page.close()


def binding_checks(browser):
    page, errors, writes = setup(browser)
    visit(page, 'oauth', '广告账户')
    page.get_by_text('＋ 绑定我的账户').click()
    expect(page.locator('.authorization-add-modal')).to_contain_text('1/3')
    page.keyboard.press("Escape")
    page.goto('https://local.test/oauth/callback?ok=1&authorization_id=fixture')
    expect(page.locator('.qc-binding')).to_contain_text('2/3')
    page.get_by_label('平台身份路径').select_option(label='直投')
    expect(page.locator('.qc-binding__account')).to_have_count(1)
    page.get_by_label('平台身份路径').select_option('')
    page.get_by_label('搜索账户名称或 ID').fill("9007199254740994")
    expect(page.locator('.qc-binding__account')).to_have_count(1)
    page.get_by_label('搜索账户名称或 ID').fill("")
    for choice in page.locator('.qc-binding__account input').all():
        choice.check()
    page.get_by_text("下一步（已选 2 个）").click()
    expect(page.locator('.qc-review')).to_contain_text('9007199254740994')
    expect(page.get_by_role('button', name='确认绑定')).to_be_disabled()
    page.locator('.qc-review input').check()
    expect(page.get_by_role('button', name='确认绑定')).to_be_enabled()
    shot(page, 'confirm-binding')
    page.get_by_text('上一步').click()
    page.get_by_text("下一步（已选 2 个）").click()
    expect(page.get_by_role('button', name='确认绑定')).to_be_disabled()
    assert not errors and not writes, (errors, writes)
    page.close()


def setup(browser, role='OWNER', team=True, paid=True, full=False, race=False, expired=False):
    page = browser.new_page(reduced_motion="reduce", viewport={"width": 1280, "height": 900})
    page.set_default_timeout(3900)
    errors, writes = [], []
    page.on('pageerror', lambda e: errors.append(str(e)))
    page.on('console', lambda m: errors.append(m.text) if m.type == 'error' else None)
    me = dict(userId=role, memberRole=role, teamWorkspace=team, tenantId="sample",
              nickname='测试用户', tenantName='测试服务', phone='13800000000', hasPassword=True)
    if paid:
        me.update(subscriptionPlanCode="T2", displayPlanName="专业版",
                  subscriptionStatus="EXPIRED" if expired else "ACTIVE", periodStart=START,
                  periodEnd="2025-02-01T00:00:00Z" if expired else END)
    members = [dict(userId=r, id=r, role=r if r != 'OFF' else 'MEMBER', nickname=n, phone='138****0000',
                    status='ACTIVE' if r != 'OFF' else 'DISABLED')
               for r, n in zip(['OWNER', 'ADMIN', 'MEMBER', 'OFF'], ['店主', '林雨', '李洋', '前成员'])]
    bindings = [dict(id=r, account_name=f'店铺{i}', advertiser_id=str(9007199254740993+i),
                     bound_user_id=r, account_role='ADVERTISER', status='ACTIVE', authorization_status='ACTIVE',
                     authorized_at=START, binding_version=1)
                for i, r in enumerate([role, 'MEMBER'] if team and role != 'MEMBER' else [role])] if paid else []
    summary = dict(name='测试服务', isTeam=team, accountsUsed=len(bindings), accountLimit=2 if full else 10, availablePoints=32620)
    oauth = [dict(accountId=a['id'], accountName=a['account_name'], platform='QIANCHUAN', status='ACTIVE',
                  advertiserId=a['advertiser_id'], authorizedByUserId=a['bound_user_id'], awemes=[]) for a in bindings]

    def offline(route):
        req = route.request
        url = urlparse(req.url)
        if url.hostname != "local.test":
            return route.abort()
        path = url.path
        if "/api/" not in path:
            asset = (DIST / path.lstrip("/")).resolve()
            if not asset.is_relative_to(DIST):
                return route.abort()
            return route.fulfill(path=asset if asset.is_file() else DIST / "index.html")
        if req.method != 'GET':
            writes.append((req.method, path))
        value = {}
        if path.endswith('/me'):
            value = me
        elif path.endswith("/welcome"):
            value = dict(acknowledged=True)
        elif path.endswith('/workspaces/current'):
            value = summary
        elif path.endswith('/current/accounts'):
            value = bindings
        elif path.endswith('/oauth/accounts'):
            value = oauth
        elif path.endswith('/workspaces'):
            value = [me, dict(tenantId='personal', name='本人', role='OWNER', isTeam=False)] if team else [me]
        elif path.endswith('/closure-preview'):
            kind = 'PERSONAL' if not team else 'TEAM_OWNER' if role == 'OWNER' else 'JOINED_TEAM'
            value = dict(scopeRevision='fixture', maskedPhone='138****0000', detachedBindings=0, services=[dict(tenantId='sample', name='测试服务',
                         kind=kind, role=role, ownBindings=int(paid), requiresOwnerDisposition=kind == 'TEAM_OWNER')])
        elif path.endswith('/closure/current'):
            value = None
        elif path.endswith('/directory'):
            value = dict(limit=2 if full else 6, used=2, members=members)
        elif path.endswith('/join-codes'):
            value = dict(id='join', cooldownSec=60)
        elif path.endswith('/join'):
            if race:
                return route.fulfill(json=dict(code=1910, message="子账户额度已满", data=None))
            value = dict(membershipId='joined')
        elif path.endswith('/ownership'):
            value = None
        elif path.endswith('/points/tasks'):
            value = dict(totals=dict(count=0, used="0", held="0", returned="0"), list=[])
        elif path.endswith('/audit/records'):
            num = int(parse_qs(url.query)['pageNum'][0])
            rows = [dict(id=str(i), actorName='李洋', executor='小灵', actionType='CREATIVE',
                         objectLabel=f'提交素材任务 {i}', ipMasked="127.0.*.*", authority='本人任务确认',
                         createdAt='2026-11-27T07:12:00Z', result='SUCCESS')
                    for i in range((num-1)*10, min(11, num*10))]
            value = dict(list=rows, total=11, pageNum=num, pageSize=10)
        elif path.endswith('/plans'):
            value = dict(records=[dict(planId='plan', name='只读测试计划', budget=250, todayCost=12.34,
                                       status='DRAFT', createdAt=START)], total=1, fetchedAt=START)
        elif path.endswith('/oauth/sessions/fixture'):
            value = dict(sessionId='fixture', status='SELECTING', accountLimit=10, accounts=[
                dict(advertiserId=a['advertiser_id'], accountName=a['account_name'],
                     accountRole='ADVERTISER' if a['id']==role else 'CUSTOMER_ADMIN') for a in bindings])
        return route.fulfill(json=dict(code=0, data=value))

    page.route("**/*", offline)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    return page, errors, writes


def role_checks(browser):
    for role, team, paid in [('OWNER', False, False), ('OWNER', False, True),
                             ('ADMIN', True, True), ('MEMBER', True, True), ('OWNER', True, True)]:
        page, errors, writes = setup(browser, role, team, paid, full=True)
        label = f"{role}-{'team' if team else 'personal'}-{'paid' if paid else 'new'}"
        visit(page, 'workspace', '账户概览')
        expect(page.locator('.acct-menu').get_by_text('成员管理')).to_have_count(int(team and role != 'MEMBER'))
        expect(page.locator('.overview')).to_contain_text('我的广告账户' if paid else '尚未开通套餐')
        if team:
            page.locator('.account-v4__service button').click()
            expect(page.locator('.workspace-switch-row')).to_have_count(2)
            page.keyboard.press('Escape')
        shot(page, label)
        if team and role != 'MEMBER':
            visit(page, 'team', '成员管理')
            expect(page.locator('.members-table tbody tr')).to_have_count(3)
            if role == 'ADMIN':
                expect(page.get_by_text('转让所有权')).to_have_count(0)
                expect(page.get_by_text('修改角色')).to_have_count(0)
                expect(page.locator('.members-table button').get_by_text('停用')).to_have_count(1)
            page.get_by_text("＋ 添加成员").click()
            expect(page.locator('.modal')).to_contain_text('成员名额已满')
            expect(page.locator('.modal a[href="/subscription"]')).to_have_count(int(role == 'OWNER'))
            page.keyboard.press('Escape')
        if not paid:
            visit(page, 'oauth', '广告账户')
            expect(page.get_by_text('开通后添加广告账户')).to_be_visible()
            expect(page.get_by_text('＋ 绑定我的账户')).to_have_count(0)
        visit(page, 'security', '个人信息与安全')
        if role != 'OWNER':
            page.get_by_text('退出当前团队').click()
            expect(page.locator('.modal')).to_contain_text('店铺0')
            expect(page.get_by_role('button', name='确认退出')).to_be_disabled()
            page.get_by_text('继续协作').click()
        shot(page, label+'-security')
        page.get_by_text('申请注销', exact=True).click()
        expect(page.get_by_text('确认你要注销的账号')).to_be_visible()
        shot(page, label+'-closure')
        assert not writes and not errors, (label, writes, errors)
        page.close()


def visit(page, tab, title):
    page.goto('https://local.test/accounts?tab='+tab)
    expect(page.locator('.acct-head__h')).to_contain_text(title)


def shot(page, name):
    if OUT:
        page.screenshot(path=OUT / f'{name}.png', full_page=True, animations='disabled')
    assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), name


def owner_checks(browser):
    page, errors, writes = setup(browser)
    button = lambda name: page.get_by_role("button", name=name, exact=True)
    visit(page, 'workspace', '账户概览')
    expect(page.locator('.overview-metrics')).to_contain_text('32,620')
    shot(page, 'overview')
    page.get_by_role('link', name='操作记录', exact=True).click()
    expect(page.locator('.log-table tbody tr')).to_have_count(10)
    shot(page, 'log')
    page.locator('.log-table summary').first.click()
    expect(page.locator('.log-table')).to_contain_text('127.0.*.*')
    button("下一页").click()
    expect(page.locator('.log-table tbody tr')).to_have_count(1)
    button('筛选记录').click()
    expect(page.locator('#audit-filters')).to_be_visible()
    page.get_by_text("返回概览", exact=True).click()
    visit(page, 'oauth&scope=team', '广告账户与授权')
    expect(page.locator('.accounts-list tbody tr')).to_have_count(2)
    shot(page, 'accounts')
    page.get_by_label('搜索广告账户').fill('李洋')
    expect(page.locator('.accounts-list tbody tr')).to_have_count(1)
    button('查看计划').click()
    expect(page.locator('.modal')).to_contain_text('12.34')
    shot(page, 'plans')
    page.keyboard.press('Escape')
    button('详情').click()
    expect(page.locator('.el-drawer')).to_contain_text('只读')
    expect(page.get_by_text('解除本人绑定')).to_have_count(0)
    shot(page, 'other')
    page.keyboard.press('Escape')
    page.get_by_label('搜索广告账户').fill('店铺0')
    button('详情').click()
    page.get_by_text('解除本人绑定').click()
    expect(button('确认解除绑定')).to_be_disabled()
    page.locator('.authorization-cancel-modal input').check()
    expect(button('确认解除绑定')).to_be_enabled()
    button('保留授权').click()
    assert not writes, writes
    visit(page, 'security', '个人信息与安全')
    for action, title in [('编辑昵称','编辑昵称'),('查看','本人登录设备'),('修改','修改本人密码')]:
        button(action).click()
        expect(page.locator('.modal__title')).to_contain_text(title)
        page.keyboard.press('Escape')
    visit(page, 'team', '成员管理')
    expect(page.locator('.members-table tbody tr')).to_have_count(3)
    shot(page, 'members')
    for action, title in [('查看角色权限','固定角色与账户权限'),('转让所有权','转让团队所有权'),
                          ('修改角色','修改成员角色'),('停用','停用管理员'),('查看绑定广告账户','绑定广告账户')]:
        button(action).first.click()
        expect(page.locator('.modal__title')).to_contain_text(title)
        page.keyboard.press('Escape')
    assert not writes, writes
    page.get_by_text('已停用 1').click()
    button('恢复').click()
    expect(page.locator('.modal')).to_contain_text('恢复后人数')
    button('取消').click()
    button('＋ 添加成员').click()
    expect(page.locator('.member-role input')).to_have_count(2)
    page.locator('.member-role input').last.check()
    page.locator('.member-field input[type=tel]').fill("123")
    button("发送验证码").click()
    expect(page.locator('.modal')).to_contain_text('请输入正确的手机号')
    assert not writes
    page.locator('.member-field input[type=tel]').fill('13800000000')
    button('发送验证码').click()
    page.locator('input[autocomplete=one-time-code]').fill('123456')
    button('验证并添加').click()
    expect(page.locator('.modal')).to_contain_text('成员已添加')
    button('完成').click()
    assert len(writes) == 2 and writes[-1][1].endswith('/join'), writes
    assert not errors, errors
    page.close()


if __name__ == '__main__':
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=os.getenv('BROWSER_EXECUTABLE'))
        responsive_checks(browser)
        binding_checks(browser)
        role_checks(browser)
        edge_checks(browser)
        owner_checks(browser)
        browser.close()
        print("Account v4 browser checks passed")
