"""Offline checks: npm run build, then py tests/browser/campaign_setup.py [screenshots-dir]."""
import os
import sys
from pathlib import Path
from urllib.parse import urlparse
from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else None
SITE = "https://local.test"
SHOP = dict(accountId="shop", advertiserId="12345678", accountName="示例店铺", platform="QIANCHUAN",
            status="ACTIVE", credentialSource="LIVE", authorizedByUserId="owner", awemes=[])


def check(browser, case):
    page = browser.new_page(viewport=dict(width=1280, height=870), service_workers="block")
    page.set_default_timeout(5000)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    paid = case in ("subscribed", "ready")
    linked = case in ("connected", "ready", "expired", "failed")
    access = "PAID" if paid else "EXPIRED" if case == "expired" else "ACTIVE" if linked else "ELIGIBLE"
    pending, errors = [], []
    page.on("pageerror", lambda exc: errors.append(str(exc)))

    def offline(route):
        url = urlparse(route.request.url)
        path = url.path
        if url.hostname != "local.test":
            errors.append(url.hostname)
            return route.abort()
        if "/api/" not in path:
            asset = (DIST / path.lstrip("/")).resolve()
            assert asset.is_relative_to(DIST)
            return route.fulfill(path=asset if asset.is_file() else DIST / "index.html")
        data = []
        if path.endswith("/me"):
            data = dict(userId="owner", tenantId="tenant", memberRole="OWNER", nickname="用户",
                        subscriptionStatus="ACTIVE" if paid else "NONE", periodStart="2020-01-01T00:00:00Z",
                        periodEnd="2099-01-01T00:00:00Z", qianchuanAccess=dict(status=access, accountLimit=1,
                        expiresAt="2099-01-01T00:00:00Z" if access == "ACTIVE" else None))
        elif path.endswith("/welcome"):
            data = dict(acknowledged=True)
        elif path.endswith("/oauth/accounts"):
            data = [SHOP] if linked else []
            if case == "ready":
                data.append(dict(SHOP, accountId="second", accountName="第二家店", advertiserId="12345679"))
        elif path.endswith("/plans/sync"):
            pending.append(route)  # Hold the response until the loading UI has been checked.
            return
        elif path.endswith("/plans"):
            data = dict(records=[], total=0, summary=dict(comparison={}))
        elif path.endswith("/subscription"):
            data = dict(hasPaidSubscription=False, status="NONE")
        elif path.endswith("/contracts"):
            data = dict(trialEligible=True, current=None)
        elif path.endswith("/orders/pending"):
            data = None
        elif path.endswith("/workspaces/current"):
            data = dict(name="个人服务", accountLimit=1, accountsUsed=0)
        return route.fulfill(json=dict(code=0, data=data))

    page.route("**/*", offline)
    page.goto(SITE + "/campaigns")
    banner = page.locator(".setup-banner")
    empty = page.locator(".setup-empty")
    header = page.locator(".campaign-list-topbar")
    expect(page.locator("#overview-title")).to_be_visible()
    if linked:
        expect(header.locator(".campaign-account-select")).to_contain_text("示例店铺")
    else:
        expect(header.locator(".authorize-account")).to_have_attribute("href", "/authorization")
        expect(header.locator(".campaign-account-select")).to_have_count(0)
        expect(empty).to_contain_text("尚未授权广告账户")
        expect(empty.locator("a")).to_have_attribute("href", "/authorization")
        expect(page.locator(".overview-heading")).to_contain_text("授权广告账户后即可查看投放数据")
    if case in ("ready", "expired"):
        expect(banner).to_have_count(0)
        if case == "expired":
            expect(page.locator(".trial-alert")).to_contain_text("免费授权已到期")
        else:
            expect(page.locator(".square-button.is-loading")).to_be_visible()
    else:
        expected = ["授权广告账户"] if paid else ["查看服务套餐"] if linked else ["授权广告账户", "查看服务套餐"]
        expect(banner.locator("a")).to_have_text(expected)
        if linked:
            expect(empty).to_contain_text("正在同步你的投放计划")
            expect(page.locator(".overview-heading")).to_contain_text("正在同步千川投放数据")
        for width in (1280, 375, 320):
            page.set_viewport_size(dict(width=width, height=870))
            if OUT:
                page.screenshot(path=OUT / f"{case}-{width}.png", full_page=True, animations="disabled")
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), (case, width)
            assert empty.evaluate("el => el.getBoundingClientRect().right <= innerWidth")
    if linked and case != "expired":
        assert len(pending) == 1
        payload = dict(code=409, message="同步失败") if case == "failed" else dict(code=0, data=dict(accounts=[]))
        pending.pop().fulfill(json=payload)
        expect(page.locator(".square-button.is-loading")).to_have_count(0)
        expect(empty).to_have_count(0)
        expect(page.locator(".empty-state")).to_be_visible()
        if case == "failed":
            expect(page.locator(".el-alert")).to_contain_text("千川同步失败")
        if case == "ready":
            header.locator(".campaign-account-select").click()
            page.get_by_role("option", name="第二家店").click()
            expect(header.locator(".campaign-account-select")).to_contain_text("第二家店")
            expect(banner).to_have_count(0)
    assert not pending
    if case == "new":
        banner.get_by_role("button").click()
        expect(banner).to_have_count(0)
        header.locator(".authorize-account").click()
        page.wait_for_url(SITE + "/authorization")
    elif case == "subscribed":
        banner.locator("a").click()
        page.wait_for_url(SITE + "/authorization")
    elif case == "connected":
        banner.locator("a").click()
        page.wait_for_url(SITE + "/subscription")
    assert not errors, errors
    page.close()
    print(case, "OK", flush=True)


if OUT:
    OUT.mkdir(exist_ok=True, parents=True)
with sync_playwright() as engine:
    browser = engine.chromium.launch(headless=True, executable_path=os.getenv("BROWSER_EXECUTABLE"))
    for scenario in ("new", "connected", "subscribed", "ready", "expired", "failed"):
        check(browser, scenario)
    browser.close()
