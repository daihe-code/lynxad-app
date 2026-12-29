"""Offline checks: npm run build, then py tests/browser/campaign_setup.py [screenshots-dir]."""
import os
import sys
from pathlib import Path
from urllib.parse import parse_qs, urlparse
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
    paid = case in ("subscribed", "ready", "invalid", "fetch_error", "api_expired", "sync_expired")
    linked = case not in ("new", "subscribed")
    access = "PAID" if paid else "EXPIRED" if case == "expired" else "ACTIVE" if linked else "ELIGIBLE"
    pending, errors, queries = [], [], []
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
            if case == "invalid":
                data = [dict(SHOP, status="UNUSABLE")]
            if case == "ready":
                data.append(dict(SHOP, accountId="second", accountName="第二家店", advertiserId="12345679",
                                 awemes=[dict(awemeId="aweme", name="示例抖音号", type="SHOP", isPrimary=True)]))
        elif path.endswith("/plans/sync"):
            pending.append(route)  # Hold the response until the loading UI has been checked.
            return
        elif path.endswith("/plans"):
            queries.append(parse_qs(url.query))
            if case == "api_expired":
                return route.fulfill(json=dict(code=1211, message="授权失效"))
            if case == "fetch_error" and len(queries) == 1:
                return route.fulfill(json=dict(code=409, message="获取失败"))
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
        expect(header.locator(".campaign-account-avatar--selected")).to_have_count(0)
    else:
        expect(header.locator(".authorize-account")).to_have_attribute("href", "/authorization")
        expect(header.locator(".campaign-account-select")).to_have_count(0)
        expect(empty).to_contain_text("尚未授权广告账户")
        expect(empty.locator("a")).to_have_attribute("href", "/authorization")
        expect(page.locator(".overview-heading")).to_contain_text("授权广告账户后即可查看投放数据")
    if case in ("ready", "expired", "invalid", "fetch_error", "api_expired", "sync_expired"):
        expect(banner).to_have_count(0)
        if case == "expired":
            expect(page.locator(".trial-alert")).to_contain_text("免费授权已到期")
        elif case in ("ready", "sync_expired"):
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
    page.set_viewport_size(dict(width=1280, height=800))
    if case in ("new", "connected", "subscribed"):
        create = page.locator(".toolbar").get_by_role("button", name="创建投放计划")
        dialog = page.locator(".campaign-create-check")
        title, cancel, links = {
            "new": ("创建投放计划前，请完成以下准备", "暂时不创建", ["/authorization", "/subscription"]),
            "connected": ("开通服务套餐，继续创建投放计划", "暂时不开通", ["/subscription"]),
            "subscribed": ("授权广告账户，继续创建投放计划", "暂时跳过", ["/authorization"]),
        }[case]
        for width in (1280, 320):
            page.set_viewport_size(dict(width=width, height=800))
            create.click()
            expect(dialog).to_be_visible()
            expect(dialog.locator(".el-dialog__title")).to_have_text(title)
            expect(dialog.locator("a")).to_have_count(len(links))
            for i, link in enumerate(links):
                expect(dialog.locator("a").nth(i)).to_have_attribute("href", link)
            if OUT:
                page.screenshot(path=OUT / f"dialog-{case}-{width}.png", animations="disabled")
            assert dialog.evaluate("el => el.getBoundingClientRect().right <= innerWidth && el.scrollWidth <= el.clientWidth")
            if width == 1280:
                dialog.get_by_role("button", name=cancel).click()
            else:
                dialog.locator(".el-dialog__headerbtn").click()
            expect(dialog).not_to_be_visible()
            expect(page).to_have_url(SITE + "/campaigns")
        page.set_viewport_size(dict(width=1280, height=800))
    if case in ("connected", "ready", "failed", "sync_expired"):
        assert len(pending) == 1
        payload = dict(code=409, message="同步失败") if case == "failed" else dict(code=0, data=dict(accounts=[]))
        if case == "sync_expired":
            payload["data"]["accounts"] = [dict(accountId="shop", plans=0, warnings=["计划同步：授权已失效，请重新授权"])]
        pending.pop().fulfill(json=payload)
        expect(page.locator(".square-button.is-loading")).to_have_count(0)
    if case in ("connected", "ready"):
        expect(empty).to_contain_text("没有符合条件的投放计划")
        if case == "ready":
            expect(banner).to_contain_text("投放准备已完成")
            if OUT:
                page.screenshot(path=OUT / "filtered.png", animations="disabled")
            search = page.locator(".search-input input")
            with page.expect_response("**/plans?*"):
                search.fill("找不到")
            assert queries[-1]["keyword"] == ["找不到"]
            with page.expect_response("**/plans?*"):
                empty.get_by_role("button", name="重置筛选", exact=False).click()
            expect(search).to_have_value("")
            expect(empty).to_contain_text("暂无投放计划")
            assert not queries[-1].get("keyword") and not queries[-1].get("platform")
            # A late authorization error for the first shop must not block the next shop.
            with page.expect_request("**/plans/sync?*"):
                page.get_by_role("button", name="刷新数据").click()
            header.locator(".campaign-account-select").click()
            page.get_by_role("option", name="第二家店").click()
            expect(header.locator(".campaign-account-select")).to_contain_text("第二家店")
            pending.pop().fulfill(json=dict(code=1211, message="授权失效"))
            expect(page.locator(".square-button.is-loading")).to_have_count(0)
            expect(empty).to_contain_text("暂无投放计划")
            expect(page.locator(".overview-heading")).not_to_contain_text("授权已失效")
            banner.get_by_role("button", name="创建投放计划").click()
            page.wait_for_url(SITE + "/campaigns/create")
            expect(page.locator(".campaign-create-check")).to_have_count(0)
    elif case in ("failed", "fetch_error"):
        expect(empty).to_contain_text("暂时无法获取投放计划")
        expect(page.locator(".overview-heading")).to_contain_text("数据获取失败，请重试")
        expect(banner).to_have_count(0)
        expect(page.locator(".el-alert, .el-message--error")).to_have_count(0)
        if OUT:
            page.screenshot(path=OUT / f"{case}.png", animations="disabled")
        empty.get_by_role("button", name="重新加载").click()
        if case == "failed":
            expect(page.locator(".square-button.is-loading")).to_be_visible()
            pending.pop().fulfill(json=dict(code=0, data=dict(accounts=[])))
        expect(empty).to_contain_text("没有符合条件的投放计划")
    elif case in ("invalid", "api_expired", "sync_expired"):
        expect(empty).to_contain_text("广告账户授权已失效")
        expect(page.locator(".overview-heading")).to_contain_text("账户授权已失效，请重新授权")
        expect(banner).to_have_count(0)
        if OUT:
            page.screenshot(path=OUT / f"{case}.png", animations="disabled")
        empty.locator("a").click()
        page.wait_for_url(SITE + "/authorization")
    assert not pending
    if case == "new":
        banner.get_by_role("button").click()
        expect(banner).to_have_count(0)
        header.locator(".authorize-account").click()
        page.wait_for_url(SITE + "/authorization")
    elif case in ("subscribed", "connected"):
        create.click()
        dialog.locator("a").click()
        page.wait_for_url(SITE + links[0])
    assert not errors, errors
    page.close()
    print(case, "OK", flush=True)


if OUT:
    OUT.mkdir(exist_ok=True, parents=True)
with sync_playwright() as engine:
    browser = engine.chromium.launch(headless=True, executable_path=os.getenv("BROWSER_EXECUTABLE"))
    for scenario in ("new", "connected", "subscribed", "ready", "expired", "failed", "invalid", "api_expired", "fetch_error", "sync_expired"):
        check(browser, scenario)
    browser.close()
