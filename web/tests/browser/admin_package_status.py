"""Run against the local web build; no live admin credentials or requests."""
import os
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import expect, sync_playwright

from account_management import START, END, setup


def check_packages(browser):
    page, errors, writes = setup(browser, paid=False)
    page.add_init_script("sessionStorage.setItem('lynx.admin.token','fixture')")
    new = dict(id='new', phone='13800000000', status='ACTIVE', tenantId='sample', registeredAt=START,
               packageType='NONE', packageStatus='NONE', loginCount=1)
    rows = [new, dict(new, id='paid', packageType='SUBSCRIPTION', packageStatus='ACTIVE', planCode='P0', expiresAt=END),
            dict(new, id='old', packageType='SUBSCRIPTION', packageStatus='EXPIRED', planCode='P2', expiresAt=START)]

    def admin(route):
        url = urlparse(route.request.url)
        if route.request.method != 'GET':
            writes.append(url.path)
            return route.abort()
        data = dict(records=[], total=0)
        if url.path.endswith('/auth/me'):
            data = dict(id='fixture', displayName='测试管理员')
        elif url.path.endswith('/overview'):
            data = dict(users=3, unopenedPackages=1, activePackages=1)
        elif url.path.endswith('/users'):
            records = [new] if parse_qs(url.query).get('status') == ['NONE'] else rows
            data = dict(records=records, total=len(records))
        elif url.path.endswith('/users/new'):
            data = dict(user=new, trial=dict(status='TRIAL', startedAt=START, expiresAt=END))
        route.fulfill(json=dict(code=0, data=data))

    page.route('https://local.test/**/api/v1/admin/**', admin)
    page.goto('https://local.test/admin')
    expect(page.locator('.overview article').filter(has_text='未开通套餐').locator('strong')).to_have_text('1')
    users = page.locator('.admin-panel .el-table__row')
    expect(users.nth(0).locator('td').nth(2)).to_have_text('未开通套餐')
    expect(users.nth(1)).to_contain_text('体验版')
    expect(users.nth(2)).to_contain_text('已到期')
    expect(users.nth(2)).to_contain_text('专业版')
    page.get_by_text('全部套餐状态', exact=True).click()
    page.get_by_role('option', name='未开通套餐').click()
    expect(users).to_have_count(1)
    for action in ('查看资料', '修改套餐'):
        users.get_by_role('button', name=action).click()
        dialog = page.get_by_role('dialog')
        expect(dialog).to_contain_text('未开通套餐')
        for unexpected in ('试用中', '专业版', '2099'):
            expect(dialog).not_to_contain_text(unexpected)
        page.keyboard.press('Escape')
        expect(dialog).to_be_hidden()
    assert not errors and not writes, (errors, writes)
    page.close()


if __name__ == '__main__':
    with sync_playwright() as p:
        chromium = p.chromium.launch(executable_path=os.getenv('BROWSER_EXECUTABLE'))
        check_packages(chromium)
        chromium.close()
        print('Admin package status browser checks passed')
