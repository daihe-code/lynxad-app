"""Run from web after building. No calls to real advertising accounts."""
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
LIST = "https://local.test/campaigns"
PLAN = "/api/v1/delivery/plans/demo"


def check(browser):
    plan = dict(planId="demo", name="示例转投计划", status="DELIVERING", qcPlanId="456",
                accountId="shop", awemeId="101", products=[], budget=100, scheduleType="FROM_NOW",
                smartBidType="SMART_BID_CONSERVATIVE", settingsEdit=dict(status="IDLE", version="1"))
    rules = dict(roiFloor=5.08, spendReminder=17.5, spendProtection=17.5, protectionAction="AUTO_PAUSE",
                 runawayMinutes=10, runawaySpend=1, maxAddition=30, dailyAddition=50)
    report = dict(state="WAITING_DATA", plan_status="DELIVERING", platform_status="DELIVERY_OK", complete=True,
                  daily_spend="17.18", daily_net_revenue="0", effective_monitoring=False, recommendations=[])
    view = dict(accountId="shop", version=4, bidType="CONSERVATIVE", policy=dict(enabled=True, rules=rules), result=report)
    coverage = [dict(code="OBJECTS", status="CHECKED", result="素材审核已通过；暂无进行中的调控任务"),
                dict(code="SPEND", status="PARTIAL"), dict(code="ROI", status="WAITING")]
    errors = []
    saves = []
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
        elif path.endswith("/optimization/rules/intent"):
            data = dict(ticket="fixture")
        elif path.endswith("/optimization/rules"):
            if route.request.method == "PUT":
                saves.append(route.request.post_data_json)
                rules.update(saves[-1]["rules"])
            data = dict(view, available=True)
        elif path.endswith("/optimization/details"):
            data = dict(planId="demo", view=view, accountStatus="ACTIVE", revisions=dict(active=dict(number=4)),
                        pending=[], history=dict(records=[], total=0), coverage=coverage, operations=dict(configure=True))
        elif path == PLAN:
            data = plan
        elif path.endswith("/plans"):
            data = dict(records=[plan], total=1, summary={}, metricTemplate="PAYMENT")
        elif path.endswith("/plans/sync"):
            data = dict(accounts=[])
        route.fulfill(json=dict(code=0, data=data))

    page = browser.new_page(service_workers="block")
    page.context.route("**/*", serve)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.goto(LIST + "?tab=optimization&plan=demo")
    drawer = page.locator(".monitor-details")
    expect(drawer.locator(".heading .badge")).to_have_text("● 盯盘中")
    expect(drawer.locator(".focus")).to_contain_text("正在积累完整小时")
    expect(drawer.locator(".checks > div").filter(has_text="素材与调控任务")).to_contain_text("已检查")
    expect(drawer.locator(".rule-summary .title span")).to_have_text("已开启")
    view["policy"]["enabled"] = False
    page.reload()
    expect(drawer.locator(".heading .badge")).to_have_text("● 已暂停")
    view["policy"]["enabled"] = True
    page.goto(LIST + "?tab=optimization-setup&plan=demo")
    intercept = page.locator(".runaway")
    expect(intercept.locator("h4")).to_contain_text("跑飞拦截")
    expect(intercept.get_by_role("radio", name="提醒我确认暂停")).to_be_checked()
    daily = page.locator(".protection-action").first
    expect(daily.get_by_role("radio", name="允许小灵自动暂停本计划")).to_be_checked()
    daily.get_by_text("提醒我确认暂停").click()
    intercept.get_by_text("允许小灵自动暂停本计划").click()
    expect(intercept.locator("small")).to_contain_text("核实后自动暂停本计划")
    expect(daily.get_by_role("radio", name="提醒我确认暂停")).to_be_checked()
    page.get_by_role("button", name="保存修改").click()
    confirm = page.locator(".el-message-box")
    expect(confirm).to_contain_text("最近 10 分钟")
    expect(confirm).not_to_contain_text("当天消耗达到")
    with page.expect_response(lambda res: res.request.method == "PUT" and res.url.endswith("/optimization/rules")):
        confirm.get_by_text("确认并保存").click()
    assert len(saves) == 1
    assert saves[0]["rules"]["protectionAction"] == "CONFIRM"
    assert saves[0]["rules"]["runawayAction"] == "AUTO_PAUSE"
    assert not errors, errors
    page.close()
    print("Verified: patrol status, rules, legacy defaults and independent runaway authorization")


with sync_playwright() as engine:
    browser = engine.chromium.launch()
    check(browser)
    browser.close()
