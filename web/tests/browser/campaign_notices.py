"""Run from web after building. All plans and notifications are local fixtures."""
from pathlib import Path
from urllib.parse import parse_qs, urlparse
import sys
from playwright.sync_api import sync_playwright, expect

DIST = Path("dist").resolve()
cases = [
    ("revision:failed", "FAILED", "素材重新生成失败"),
    ("version-id", "NEW_VERSION", "新版本已生成，待确认"),
    ("addition:success", "GENERATED", "视频已生成"),
    ("addition:failed", "FAILED", "视频生成失败"),
    ("batch", "PARTIAL", "部分素材生成完成"),
]
plans = []
messages = []
for i, (operation, outcome, title) in enumerate(cases):
    pid = f"draft-{i}"
    name = f"商品全域投放_{i}"
    plans.append(dict(planId=pid, name=name, status="DRAFT", accountId="shop", budget=300,
                      smartBidType="SMART_BID_CUSTOM", roi2Goal=5.07, startDate="2026-12-21",
                      products=[dict(id=f"item-{i}", name="示例商品")],
                      materialCoverUrl="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='40' height='40'%3E%3Crect width='40' height='40' fill='lavender'/%3E%3Cpath d='M16 12L28 20L16 28Z' fill='slateblue'/%3E%3C/svg%3E"))
    messages.append(dict(id=f"notice-{i}", bizId=pid, bizType="CREATION_GENERATED", title=title,
                         body="", unread=True, sentAt=f"2026-12-22T00:00:0{i}Z",
                         result=dict(creationPlanId=pid, planName=name, operationId=operation,
                                     materialType="VIDEO", materialId=f"video-{i}", outcome=outcome,
                                     produced=0 if outcome == "FAILED" else 1)))


def serve(route):
    url = urlparse(route.request.url)
    if url.hostname != "local.test":
        return route.abort()
    path = url.path
    if "/api/" not in path:
        asset = (DIST / path.lstrip("/")).resolve()
        if not asset.is_relative_to(DIST):
            return route.abort()
        return route.fulfill(path=asset if asset.is_file() else DIST / "index.html")
    if path.endswith("/me"):
        data = dict(userId="owner", tenantId="tenant", memberRole="OWNER", nickname="示例用户",
                    tenantName="个人服务", subscriptionStatus="ACTIVE", subscriptionPlanCode="P2",
                    periodStart="2020-01-01T00:00:00Z", periodEnd="2099-01-01T00:00:00Z")
    elif path.endswith("/welcome"):
        data = dict(acknowledged=True)
    elif path.endswith("/oauth/accounts"):
        data = [dict(accountId="shop", accountName="示例店铺", status="ACTIVE", authorizedByUserId="owner", awemes=[])]
    elif path.endswith("/notifications"):
        data = messages
    elif path.endswith("/plans"):
        data = dict(records=plans, total=len(plans), summary={},
                    metricTemplate=parse_qs(url.query).get("metricTemplate", ["PAYMENT"])[0])
    elif path.endswith("/plans/sync"):
        data = dict(accounts=[])
    else:
        data = []
    route.fulfill(json=dict(code=0, data=data))


with sync_playwright() as engine:
    browser = engine.chromium.launch()
    page = browser.new_page(viewport=dict(width=1920, height=1080), service_workers="block")
    page.context.route("**/*", serve)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    errors = []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.goto("https://local.test/campaigns")
    rows = page.locator(".plan-info-cell")
    expect(rows).to_have_count(len(plans))
    bell = page.get_by_role("button", name=f"消息通知，{len(messages)} 条未读")
    expect(bell).to_be_visible()
    if len(sys.argv) > 1:
        page.screenshot(path=sys.argv[1])
    expect(page.get_by_text("继续编辑", exact=True)).to_have_count(len(plans))
    for row in rows.all():
        expect(row.locator("a.content-entry", has_text="商品")).to_be_visible()
        expect(row.locator("a.content-entry", has_text="素材")).to_be_visible()
        expect(row.locator(".plan-name")).to_be_visible()
        expect(row.locator(".plan-id")).to_be_visible()
        assert "查看结果" not in row.inner_text(), row.inner_text()
        for _, _, title in cases:
            assert title not in row.inner_text()
    bell.click()
    center = page.get_by_role("dialog", name="通知中心")
    for _, _, title in cases:
        expect(center.get_by_text(title, exact=True).first).to_be_visible()
    assert not errors, errors
    browser.close()
