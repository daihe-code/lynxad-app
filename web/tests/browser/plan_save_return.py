"""Run from web after building. No calls to real advertising accounts."""
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
EDIT = "https://local.test/campaigns/demo/edit?step=2"
LIST = "https://local.test/campaigns"
PLAN = "/api/v1/delivery/plans/demo"
BLOCKED = "当前计划状态不支持调整商品与素材"


def check(browser, outcome):
    plan = dict(planId="demo", name="示例转投计划", status="DELIVERING", qcPlanId="456",
                accountId="shop", awemeId="101", products=[], budget=100, scheduleType="FROM_NOW",
                smartBidType="SMART_BID_CONSERVATIVE", settingsEdit=dict(status="IDLE", version="1"))
    paused = outcome in ("paused-adjust", "paused-blocked")
    if paused:
        plan.update(status="PAUSED", qcStatus="DISABLE", products=[dict(id="123", name="示例商品")])
        original = dict(productId="123", qcProductId="123", name="示例商品")
        added = dict(productId="789", qcProductId="789", name="可新增商品", stock=10, price=10)
        draft = dict(plan, planId="draft", revision=1, step=1, reachedStep=4, publishStatus="NONE",
                     products=[original], materials=[], contentEdit=dict(planStatus="PAUSED", status="DRAFT"))
    writes, errors = [], []
    confirmed = False

    def serve(route):
        url = urlparse(route.request.url)
        path = url.path
        if url.hostname != "local.test":
            return route.abort()
        if "/api/" not in path:
            asset = (DIST / path.lstrip("/")).resolve()
            if not asset.is_relative_to(DIST):
                return route.abort()
            return route.fulfill(path=asset if asset.is_file() else DIST / "index.html")
        path = path[path.index("/api/"):]
        data = []
        if path.endswith("/me"):
            data = dict(userId="owner", tenantId="tenant", memberRole="OWNER", nickname="示例", subscriptionStatus="ACTIVE",
                        subscriptionPlanCode="P2", periodStart="2020-01-01T00:00:00Z", periodEnd="2099-01-01T00:00:00Z")
        elif path.endswith("/welcome"):
            data = dict(acknowledged=True)
        elif path.endswith("/oauth/accounts"):
            data = [dict(accountId="shop", platform="QIANCHUAN", accountName="示例店铺", status="ACTIVE",
                         authorizedByUserId="owner", awemes=[dict(awemeId="101", name="示例", authTypes=[])])]
        elif path.endswith("/creation/demo"):
            data = dict(planId="demo", publishStatus="CREATED", products=[original], materials=[]) if paused else None
        elif path.endswith("/creation/demo/content-edit"):
            writes.append(route.request.method)
            if outcome == "paused-blocked":
                return route.fulfill(json=dict(code=1403, message=BLOCKED))
            data = draft
        elif paused and path.endswith("/creation/draft"):
            data = draft
        elif paused and path.endswith("/creation/products"):
            data = dict(items=[original, added], total=2, hasMore=False)
        elif path in (PLAN, PLAN + "/sync-detail"):
            data = plan
        elif path == PLAN + "/settings":
            writes.append(route.request.post_data_json)
            if outcome == "failed":
                return route.fulfill(json=dict(code=1402, message="本次未保存"))
            if outcome == "pending":
                plan["settingsEdit"] = dict(status="UNCERTAIN", version="2")
                return route.fulfill(json=dict(code=1406, message="等待核查"))
            plan.update(budget=200, settingsEdit=dict(status="IDLE", version="2"))
            data = plan
        elif path == PLAN + "/settings/reconcile":
            if confirmed:
                plan.update(budget=200, settingsEdit=dict(status="IDLE", version="3"))
            data = dict(plan=plan, status="CONFIRMED" if confirmed else "UNCERTAIN", canAcceptCurrent=False)
        elif path.endswith("/plans"):
            data = dict(records=[plan], total=1, summary={}, metricTemplate="PAYMENT")
        elif path.endswith("/plans/sync"):
            data = dict(accounts=[])
        route.fulfill(json=dict(code=0, data=data))

    page = browser.new_page(service_workers="block")
    page.context.route("**/*", serve)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    page.on("pageerror", lambda err: errors.append(str(err)))
    if paused:
        page.goto(EDIT.replace("step=2", "step=1"))
        adjust = page.get_by_role("button", name="调整商品", exact=True)
        adjust.click()
        page.get_by_role("button", name="去调整商品 →").click()
        if outcome == "paused-blocked":
            expect(page.locator(".el-message--error")).to_have_text([BLOCKED])
            expect(adjust).to_be_enabled()
        else:
            product = page.get_by_role("option", name="可新增商品")
            expect(product).to_be_enabled()
            product.click()
            expect(product).to_have_attribute("aria-selected", "true")
            expect(page.locator(".el-message--error")).to_have_count(0)
        assert writes == ["POST"], writes
        assert not errors, errors
        page.close()
        print("Verified:", outcome)
        return
    page.goto(EDIT)
    budget = page.locator("#in-budget")
    expect(budget).to_have_value("100")
    budget.fill("200")
    save = page.get_by_role("button", name="保存修改", exact=True)
    save.click()
    if outcome == "saved":
        expect(page).to_have_url(LIST)
        expect(page.locator(".plan-info-cell")).to_contain_text(plan["name"])
    else:
        expect(page.locator(".workspace-settings-feedback")).to_be_visible()
        expect(page).to_have_url(EDIT)
        expect(budget).to_have_value("200")
        if outcome == "pending":
            expect(save).to_be_disabled()
            query = page.get_by_role("button", name="查询结果", exact=True)
            expect(query).to_be_enabled()
            confirmed = True
            query.click()
            expect(page).to_have_url(LIST)
        else:
            expect(save).to_be_enabled()
    assert writes == [dict(budget=200, expectedVersion="1")], writes
    assert not errors, errors
    page.close()
    print("Verified:", outcome)


with sync_playwright() as engine:
    browser = engine.chromium.launch()
    for scenario in ("saved", "failed", "pending", "paused-blocked", "paused-adjust"):
        check(browser, scenario)
    browser.close()
