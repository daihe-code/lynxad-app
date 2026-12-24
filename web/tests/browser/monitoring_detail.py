"""Run from web after building. No calls to real advertising accounts."""
from pathlib import Path
import sys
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
                  daily_spend="17.18", daily_net_revenue="0", effective_monitoring=False, monitoring_active=True, recommendations=[])
    view = dict(accountId="shop", version=4, bidType="CONSERVATIVE", policy=dict(enabled=True, rules=rules), result=report)
    reason = "连续记录还没满 10 分钟，暂不判断跑飞。当日消耗仍按设定金额检查。"
    roi = "有效投放还没满 4 小时，先看是否有曝光和消耗，暂不判断 ROI。"
    coverage = [dict(code="OBJECTS", status="CHECKED", result="素材审核已通过；暂无进行中的调控任务"),
                dict(code="SPEND", status="PARTIAL", result=reason), dict(code="ROI", status="WAITING", result=roi)]
    limitations = [reason, roi]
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
            today = "today=true" in url.query
            days = [dict(day="2026-12-24", monitoredSeconds=0, seconds=0)]
            if not today:
                days.append(dict(day="2026-12-23", monitoredSeconds=8726, seconds=0))
            data = dict(planId="demo", view=view, accountStatus="ACTIVE", revisions=dict(active=dict(number=4)),
                        effectiveSeconds=0, monitoredSeconds=0 if today else 8726, durationDays=days,
                        pending=[], history=dict(records=[], total=0), coverage=coverage, limitations=limitations, operations=dict(configure=True))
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
    expect(drawer.locator(".focus")).to_contain_text(roi)
    expect(drawer.locator(".focus .limit")).to_contain_text(reason)
    expect(drawer.locator(".focus .limit")).not_to_contain_text("查看全部")
    expect(drawer.locator(".checks > div").filter(has_text="素材与调控任务")).to_contain_text("已检查")
    expect(drawer.locator(".rule-summary .title span")).to_have_text("已开启")
    live_report = report.copy()
    stamp = "2026-12-24T02:45:00Z"
    plan["status"] = "PAUSED"
    report.update(state="PAUSED", plan_status="PAUSED", platform_status="DISABLE", delivery_pause_source="PROTECTION",
                  daily_spend="0", daily_net_revenue=None, fetched_at=stamp, plan_checked_at=stamp)
    limitations.clear()
    coverage = [
        dict(code="DELIVERY", scope="投放可用性", status="PARTIAL", result="计划已暂停。本项不单独检查店铺和抖音号。"),
        dict(code="OBJECTS", scope="素材与调控任务", status="WAITING", result="暂停期间不查素材审核。独立任务请到调控工具查看。"),
        dict(code="DATA", scope="数据可靠性", status="PARTIAL", fetchedAt=stamp, result="已读到当日消耗，千川报表未返回净成交金额。"),
        dict(code="SPEND", scope="消耗保护", status="WAITING", result="暂停期间不记录每分钟消耗。恢复投放后重新收集 10 分钟的消耗和净成交数据，再判断是否跑飞。"),
        dict(code="ROI", scope="目标ROI保护", status="WAITING", result="恢复投放后，按整小时的消耗和净成交金额计算 ROI。"),
        dict(code="GROWTH", scope="增长机会洞察", status="WAITING", result="暂停期间不建议追加预算。"),
    ]
    page.reload()
    expect(drawer.locator(".focus")).to_contain_text("已因消耗保护暂停")
    expect(drawer.locator(".focus-title")).to_have_css("font-size", "14px")
    expect(drawer.locator(".focus p")).to_have_css("font-size", "13px")
    expect(drawer.locator(".focus .limit")).to_have_count(0)
    duration = drawer.locator(".metrics article").first
    expect(duration).to_contain_text("累计盯盘时长")
    expect(duration).to_contain_text("2小时25分")
    drawer.locator(".range").get_by_text("今日", exact=True).click()
    expect(duration).to_contain_text("0分钟")
    drawer.locator(".range").get_by_text("自开启以来", exact=True).click()
    expect(duration).to_contain_text("2小时25分")
    duration.get_by_text("查看时长 ›").click()
    expect(drawer.locator(".state-row").filter(has_text="2026-12-23")).to_contain_text("2小时25分")
    drawer.get_by_text("‹ 返回", exact=True).click()
    checks = drawer.locator(".checks")
    delivery = checks.locator(":scope > div").filter(has_text="投放条件")
    expect(delivery).to_contain_text("计划已暂停。本项不单独检查店铺和抖音号。")
    expect(delivery).not_to_contain_text("千川")
    expect(checks).to_contain_text("当日消耗 ¥0；报表未返回净成交金额")
    expect(checks).to_contain_text("重新收集 10 分钟")
    expect(checks).not_to_contain_text("不可用")
    if len(sys.argv) > 1:
        checks.scroll_into_view_if_needed()
        drawer.screenshot(path=sys.argv[1])
    drawer.get_by_role("button", name="查看检查详情 ›").click()
    expect(drawer.locator(".coverage")).to_contain_text("重新收集 10 分钟")
    plan["status"] = "DELIVERING"
    report = live_report
    view["result"] = report
    coverage = []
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
