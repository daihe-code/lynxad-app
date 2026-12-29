"""Account v4 against a local production build. No external requests or real credentials."""
import os
import sys
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else None
START, END = "2025-01-01T00:00:00Z", "2099-01-01T00:00:00Z"


def overview_checks(browser):
    for case in ('new', 'connected', 'subscribed', 'ready', 'existing', 'invalid', 'expired'):
        paid = case not in ('new', 'connected', 'expired')
        linked = case not in ('new', 'subscribed')
        trial = 'ACTIVE' if case == 'connected' else 'EXPIRED' if case == 'expired' else None
        page, errors, writes = setup(browser, paid=paid, trial=trial, unbound=not linked, overview_case=case)
        page.set_viewport_size(dict(width=1280, height=768))
        visit(page, 'workspace', '账户概览')
        panel = page.locator('.overview')
        expect(panel.locator('.overview-name')).to_have_text('我的个人服务')
        expect(panel.locator('.el-loading-mask')).to_be_hidden()
        expect(panel.locator('.av4-grid .av4-card')).to_have_count(2)
        metrics = panel.locator('.overview-metrics > div')
        expect(metrics.nth(0).locator('strong')).to_have_text('专业版' if paid else '未开通')
        if not paid:
            expect(panel.locator('.overview-heading .av4-badge')).to_have_text(
                '免费授权已到期' if case == 'expired' else '未开通套餐')
            expect(page.locator('body')).not_to_contain_text('试用中')
            expect(page.locator('body')).not_to_contain_text('专业版')
        used = 2 if case == 'existing' else int(linked)
        expect(metrics.nth(1).locator('strong')).to_have_text(f"{used} / {10 if paid else 1} 个")
        expect(metrics.nth(2).locator('strong')).to_have_text('810,637 积分' if paid else '—')
        expect(panel.get_by_text('已授权', exact=True)).to_have_count(used if case not in ('expired', 'invalid') else 0)
        expect(panel.locator('a[href="/campaigns/create"]')).to_have_count(int(case == 'ready'))
        if case in ('invalid', 'expired', 'existing'):
            expect(panel).to_contain_text(dict(invalid='待重新授权', expired='免费授权已到期', existing='共用个人服务积分')[case])
            expect(panel.locator('.av4-button--primary')).to_have_count(0)
            page.close()
            continue
        expected = dict(new='可免费授权 1 个', connected='已授权 1 个', subscribed='服务已开通', ready='投放准备已完成')
        expect(panel.locator('.overview-guidance')).to_contain_text(expected[case])
        if not paid:
            expect(page.locator('.account-v4__service .av4-badge, .account-header-status')).to_have_count(0)
            expect(metrics.nth(0).locator('a')).to_have_attribute('href', '/subscription')
        for width in (1280, 390):
            page.set_viewport_size(dict(width=width, height=768))
            shot(page, f'overview-{case}-{width}')
        page.set_viewport_size(dict(width=1280, height=768))
        if not linked:
            expect(panel.locator('.av4-button--primary')).to_have_text('授权广告账户')
            expect(metrics.nth(1).locator('a')).to_have_attribute('href', '/authorization')
            panel.get_by_role('button', name='千川账户开通指引').click()
            expect(page.get_by_role('dialog')).to_contain_text('请先在巨量千川完成开户')
            page.keyboard.press('Escape')
            if case == 'new':
                panel.get_by_text('查看积分规则').click()
                expect(page.get_by_role('dialog')).to_contain_text('积分使用说明')
                page.keyboard.press('Escape')
                page.go_back()
                expect(panel.locator('.overview-empty')).to_be_visible()
            panel.locator('.av4-button--primary').click()
            page.wait_for_url('https://local.test/authorization')
        elif case == 'connected':
            expect(panel.locator('.av4-button--primary')).to_have_text('查看服务套餐')
            panel.locator('.av4-button--primary').click()
            page.wait_for_url('https://local.test/subscription')
        else:
            panel.get_by_text('创建投放计划 →').click()
            page.wait_for_url('https://local.test/campaigns/create')
        assert not errors and not writes, (case, errors, writes)
        page.close()


def edge_checks(browser):
    page, errors, writes = setup(browser, expired=True)
    visit(page, 'workspace', '账户概览')
    expect(page.locator('.overview')).to_contain_text('订阅已到期或暂停')
    visit(page, 'oauth', '广告账户')
    expect(page.get_by_text('＋ 绑定我的账户')).to_have_count(0)
    expect(page.locator('.accounts-list')).to_contain_text('店铺0')
    assert not errors and not writes
    page.close()

    page, errors, writes = setup(browser, full=True)
    visit(page, 'oauth', '广告账户')
    page.get_by_text('＋ 绑定我的账户').click()
    expect(page.locator('.authorization-add-modal')).to_contain_text('广告账户名额已满')
    assert not errors and not writes
    page.close()

def responsive_checks(browser):
    page, errors, writes = setup(browser)
    for tab, title in [('workspace','账户概览'), ('oauth','广告账户与授权'),
                       ('security','个人信息与安全'), ('logs', '操作记录')]:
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
                menu = page.locator('.acct-menu').bounding_box()
                assert rect['x'] >= menu['x'] + menu['width'], rect
                assert page.locator('.acct-head__h').evaluate("e => parseFloat(getComputedStyle(e).fontSize)") >= 20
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


def trial_checks(browser):
    page, errors, writes = setup(browser, paid=False, trial='ACTIVE')
    page.clock.install(time=datetime(2098, 12, 31, 23, 59, 30, tzinfo=timezone.utc))
    visit(page, 'oauth', '广告账户与授权')
    expect(page.get_by_text('＋ 绑定我的账户')).to_be_enabled()
    page.clock.fast_forward(31000)
    expect(page.get_by_text('＋ 绑定我的账户')).to_have_count(0)
    expect(page.locator('.acct-head')).to_contain_text('3 天免费授权已到期')
    assert not errors and not writes, (errors,writes)
    page.close()
    page, errors, writes = setup(browser)
    page.clock.install(time=datetime(2098, 12, 31, 23, 59, 30, tzinfo=timezone.utc))
    page.goto('https://local.test/campaigns')
    expect(page.get_by_text('继续编辑', exact=True)).to_be_visible()
    page.clock.fast_forward(31000)
    expect(page.get_by_text('继续编辑', exact=True)).to_have_count(0)
    expect(page.get_by_text('计划操作', exact=True)).to_be_visible()
    page.close()
    page, errors, writes = setup(browser, paid=False)
    visit(page, 'oauth', '广告账户与授权')
    page.get_by_text('＋ 绑定我的账户').click()
    expect(page.locator('.authorization-add-modal')).to_contain_text('免费查看 3 天')
    expect(page.get_by_text('前往千川授权')).to_be_enabled()
    assert not errors and not writes, (errors, writes)
    page.close()
    for state in ('ACTIVE','EXPIRED','SUBSCRIPTION_ENDED'):
        page, errors, writes = setup(browser, paid=state=='SUBSCRIPTION_ENDED', expired=True, trial=state)
        visit(page, 'oauth', '广告账户与授权')
        expect(page.get_by_text('＋ 绑定我的账户')).to_have_count(int(state=='ACTIVE'))
        page.goto('https://local.test/campaigns')
        def check(label):
            page.get_by_role('button', name=label, exact=True).first.click()
            expect(page.locator('.el-message-box')).to_contain_text('购买或续订套餐')
            page.get_by_text('暂不购买', exact=True).click()
            expect(page.locator('.el-message-box')).to_be_hidden()
        if state == 'ACTIVE':
            page.get_by_role('button', name='创建投放计划').click()
            expect(page.locator('.campaign-create-check')).to_contain_text('开通服务套餐，继续创建投放计划')
            page.get_by_text('暂时不开通', exact=True).click()
        else:
            check('创建投放计划')
        for button in ('盯盘优化','调控工具','计划操作'):
            check(button)
        page.goto('https://local.test/campaigns/create')
        expect(page).to_have_url('https://local.test/campaigns')
        page.goto('https://local.test/creatives')
        page.get_by_role('button', name='上传素材').click()
        renewal = state == 'SUBSCRIPTION_ENDED'
        expect(page.locator('.asset-subscription-dialog')).to_contain_text('服务套餐已到期' if renewal else '开通服务套餐，上传和管理素材')
        page.get_by_text('暂不续订' if renewal else '暂不开通', exact=True).click()
        page.get_by_role('button', name='爆款复刻').click()
        expect(page.locator('.remake-preview-dialog').get_by_role('button', name='下一步')).to_be_disabled()
        assert not errors and all(path.endswith('/plans/sync') and state=='ACTIVE' for _,path in writes), (errors,writes)
        page.close()

def upload_checks(browser):
    for state, width in [('new', 1280), ('expired', 1280), ('expired', 320), ('paid', 1280)]:
        renewal = state == 'expired'
        plans = '查看续订方案' if renewal else '查看服务套餐'
        page, errors, writes = setup(browser, paid=state != 'new', expired=renewal, unbound=state != 'paid')
        page.set_viewport_size(dict(width=width, height=800))
        page.on('filechooser', lambda _: errors.append('Unexpected file chooser'))
        page.goto('https://local.test/creatives')
        offer = page.locator('.asset-subscription-dialog')
        upload = page.get_by_role('button', name='上传素材', exact=True)
        empty = page.locator('#asset-results .nodata')
        expect(empty).to_contain_text('上传已有视频，或用爆款复刻为自己的商品制作新视频。')
        if state == 'paid':
            expect(page.locator('.asset-authorization, .authorize-account')).to_have_count(0)
        else:
            expect(page.locator('.authorize-account')).to_have_attribute('href', '/authorization')
            expect(page.locator('.asset-authorization a')).to_have_attribute('href', '/authorization')
            expect(page.locator('.asset-authorization')).to_contain_text('尚未授权千川广告账户，当前仅展示保存在拾个向的素材。')
        if state == 'new':
            if OUT:
                OUT.mkdir(exist_ok=True, parents=True)
                page.screenshot(path=OUT / f'empty-{width}.png', animations='disabled')
            search = page.get_by_role('searchbox')
            search.fill('筛选')
            expect(empty).to_contain_text('没有匹配的素材')
            search.clear()
            expect(empty).to_contain_text('还没有视频素材')
            page.locator('.ac-chip').nth(1).click()
            expect(empty).to_contain_text('没有匹配的素材')
            page.locator('.ac-chip').first.click()
        for tab, title in [('VIDEO', '上传视频'), ('IMAGE', '上传图片'), ('CAROUSEL', '上传图文')]:
            page.locator('#asset-tab-' + tab).click()
            expect(empty.locator('.nodata__t')).to_have_text('还没有' + title[2:] + '素材')
            upload.click()
            if state == 'paid':
                expect(page.locator('#asset-modal-title')).to_have_text(title)
                expect(offer).not_to_be_visible()
                page.keyboard.press('Escape')
                expect(page.locator('#asset-modal-title')).to_have_count(0)
                continue
            expect(offer.locator('h2')).to_have_text('服务套餐已到期' if renewal else '开通服务套餐，上传和管理素材')
            expect(offer).to_contain_text('续订服务后，即可继续上传素材。' if renewal else '将已有的视频、图片和图文保存到素材库，创建投放计划时可直接选用。')
            expect(offer).to_contain_text('还可使用套餐内的 AI 素材生成与爆款复刻服务。')
            expect(page.locator('input[type=file], .el-message-box')).to_have_count(0)
            expect(offer.get_by_role('link', name=plans)).to_have_attribute('href', '/subscription')
            if tab == 'VIDEO':
                if OUT:
                    OUT.mkdir(exist_ok=True, parents=True)
                    page.screenshot(path=OUT / f'upload-{state}-{width}.png', animations='disabled')
                assert offer.bounding_box()['width'] <= min(412, width - 28)
                assert offer.locator('.el-dialog__body').evaluate('el => el.scrollWidth <= el.clientWidth')
                offer.get_by_role('button', name='暂不续订' if renewal else '暂不开通').click()
            elif tab == 'IMAGE':
                offer.locator('.el-dialog__headerbtn').click()
            else:
                page.keyboard.press('Escape')
            expect(offer).not_to_be_visible()
            expect(page.locator('#asset-tab-' + tab)).to_have_attribute('aria-selected', 'true')
        assert not errors and not writes, (errors, writes)
        if state != 'paid':
            upload.click()
            offer.get_by_role('link', name=plans).click()
            page.wait_for_url('https://local.test/subscription')
        page.close()


def setup(browser, paid=True, full=False, expired=False, trial=None, unbound=False, overview_case=None):
    role='OWNER'
    page = browser.new_page(reduced_motion="reduce", viewport={"width": 1280, "height": 900})
    page.set_default_timeout(3900)
    errors, writes = [], []
    page.on('pageerror', lambda e: errors.append(str(e)))
    page.on('console', lambda m: errors.append(m.text) if m.type == 'error' else None)
    me = dict(userId=role, memberRole=role, tenantId="sample",
              nickname='测试用户', tenantName='测试服务', phone='13800000000', hasPassword=True)
    if trial or not paid:
        me.update(qianchuanAccess=dict(status=trial or 'ELIGIBLE',accountLimit=1,expiresAt=END if trial=='ACTIVE' else START))
    if paid:
        me.update(subscriptionPlanCode="P2", displayPlanName="专业版",
                  subscriptionStatus="EXPIRED" if expired else "ACTIVE", periodStart=START,
                  periodEnd="2025-02-01T00:00:00Z" if expired else END)
    bindings = [dict(id=f"account-{i}", account_name=f'店铺{i}', advertiser_id=str(9007199254740993+i),
                     bound_user_id=r, account_role='ADVERTISER', status='ACTIVE', authorization_status='ACTIVE',
                     authorized_at=START, binding_version=1)
                for i, r in enumerate([role,role] if paid else [role])] if (paid or trial) and not unbound else []
    summary = dict(name='测试服务', accountsUsed=len(bindings), accountLimit=2 if full else 10, availablePoints=32620)
    if overview_case:
        me.update(nickname='用户', tenantName='我的工作空间')
        if not paid:
            # The registration trial exists independently of a purchased subscription.
            me.update(displayPlanCode='NONE', displayPlanName='无有效套餐',
                      trialActive=overview_case != 'expired', remainingTrialDays=0 if overview_case == 'expired' else 3,
                      trialStatusLabel='试用已结束' if overview_case == 'expired' else '试用中')
        if overview_case != 'existing':
            bindings = bindings[:1]
        for index, binding in enumerate(bindings):
            binding.update(account_name='示例店铺', platform='QIANCHUAN', grant_expired=int(overview_case == 'invalid'),
                           has_plans=int(overview_case == 'existing' and index == 1))
        summary.update(name=me['tenantName'], accountLimit=10 if paid else 1, accountsUsed=len(bindings),
                       wallet=dict(available=810637 if paid else 0))
    oauth = [dict(accountId=a['id'], accountName=a['account_name'], platform='QIANCHUAN', status='ACTIVE',
                  advertiserId=a['advertiser_id'], authorizedByUserId=a['bound_user_id'], awemes=[]) for a in bindings]
    if overview_case == 'ready':
        oauth[0]['awemes'] = [dict(awemeId='shop', name='示例抖音号', type='SHOP', isPrimary=True)]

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
        elif path.endswith('/subscription'):
            value = dict(hasPaidSubscription=False, status='NONE')
        elif path.endswith('/contracts/catalog'):
            value = []
        elif path.endswith('/contracts'):
            value = dict(trialEligible=True, current=None)
        elif path.endswith('/orders/pending'):
            value = None
        elif path.endswith('/oauth/accounts'):
            value = oauth
        elif path.endswith('/closure-preview'):
            value = dict(scopeRevision='fixture', maskedPhone='138****0000', detachedBindings=0, services=[dict(tenantId='sample', name='测试服务',
                         kind='PERSONAL', role=role, ownBindings=int(paid), requiresOwnerDisposition=False)])
        elif path.endswith('/closure/current'):
            value = None
        elif path.endswith(('/directory','/join','/workspaces','/ownership','/join-codes')):
            errors.append('Retired request: '+path)
        elif path.endswith('/points/tasks'):
            value = dict(totals=dict(count=0, used="0", held="0", returned="0"), list=[])
        elif path.endswith('/audit/records'):
            num = int(parse_qs(url.query)['pageNum'][0])
            rows = [dict(id=str(i), actorName='李洋', executor='小灵', actionType='CREATIVE',
                         objectLabel=f'提交素材任务 {i}', ipMasked="127.0.*.*", authority='本人任务确认',
                         createdAt='2026-11-27T07:12:00Z', result='SUCCESS')
                    for i in range((num-1)*10, min(11, num*10))]
            value = dict(list=rows, total=11, pageNum=num, pageSize=10)
        elif path.endswith('/notifications'):
            value = []
        elif path.endswith('/creative/library'):
            value = dict(items=[],tabCounts=dict(video=0,image=0,carousel=0),
                         statusCounts=dict(all=0,used=0,unused=0,reviewing=0,rejected=0),
                         pageInfo=dict(page=1,total=0),qianchuanBound=bool(bindings))
        elif path.endswith('/plans/sync'):
            value = dict(accounts=[])
        elif path.endswith('/plans'):
            value = dict(records=[dict(planId='plan', name='只读测试计划', budget=250, todayCost=12.34,
                                       status='DRAFT',smartBidType='SMART_BID_CUSTOM',createdAt=START)], total=1, fetchedAt=START)
        elif path.endswith('/oauth/sessions/fixture'):
            value = dict(sessionId='fixture', status='SELECTING', accountLimit=10, accounts=[
                dict(advertiserId=a['advertiser_id'], accountName=a['account_name'],
                     accountRole='ADVERTISER' if a['id']=='account-0' else 'CUSTOMER_ADMIN') for a in bindings])
        return route.fulfill(json=dict(code=0, data=value))

    page.route("**/*", offline)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    return page, errors, writes


def personal_checks(browser):
    for paid in (False, True):
        page, errors, writes = setup(browser, paid=paid)
        visit(page, 'team', '账户概览')
        expect(page.locator('.acct-menu')).not_to_contain_text('成员管理')
        expect(page.locator('.acct-wrap')).not_to_contain_text('团队')
        visit(page, 'security', '个人信息与安全')
        assert not errors and not writes, (errors, writes)
        page.close()


def visit(page, tab, title):
    page.goto('https://local.test/accounts?tab='+tab)
    expect(page.locator('.acct-head__h')).to_contain_text(title)


def shot(page, name):
    if OUT:
        OUT.mkdir(exist_ok=True, parents=True)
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
    visit(page, 'oauth', '广告账户与授权')
    expect(page.locator('.accounts-list tbody tr')).to_have_count(2)
    shot(page, 'accounts')
    page.get_by_label('搜索广告账户').fill('店铺1')
    expect(page.locator('.accounts-list tbody tr')).to_have_count(1)
    button('查看计划').click()
    expect(page.locator('.modal')).to_contain_text('12.34')
    shot(page, 'plans')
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
    assert not errors, errors
    page.close()


if __name__ == '__main__':
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=os.getenv('BROWSER_EXECUTABLE'))
        overview_checks(browser)
        if '--overview-only' in sys.argv:
            browser.close()
            print("Account overview browser checks passed")
            sys.exit(0)
        upload_checks(browser)
        responsive_checks(browser)
        binding_checks(browser)
        trial_checks(browser)
        personal_checks(browser)
        edge_checks(browser)
        owner_checks(browser)
        browser.close()
        print("Account v4 browser checks passed")
