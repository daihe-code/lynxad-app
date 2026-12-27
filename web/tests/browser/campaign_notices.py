"""Run from web after building. All plans and notifications are local fixtures."""
from datetime import datetime, timezone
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


reads = []
remake_id = "10000000-0000-0000-0000-000000000001"
remake_calls = []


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
    if path.endswith(("/password/login", "/sms/login")):
        data = dict(token="fixture")
    elif path.endswith("/me"):
        data = dict(userId="owner", tenantId="tenant", memberRole="OWNER", nickname="示例用户",
                    tenantName="个人服务", subscriptionStatus="ACTIVE", subscriptionPlanCode="P2",
                    periodStart="2020-01-01T00:00:00Z", periodEnd="2099-01-01T00:00:00Z")
    elif path.endswith("/welcome"):
        data = dict(acknowledged=True)
    elif path.endswith("/oauth/accounts"):
        data = [dict(accountId="shop", platform="QIANCHUAN", accountName="示例店铺", status="ACTIVE", authorizedByUserId="owner", awemes=[])]
    elif path.endswith("/notifications"):
        data = messages
    elif path.endswith("/creative/library"):
        data = dict(items=[], tabCounts=dict(video=0, image=0, carousel=0), statusCounts=dict(all=0),
                    pageInfo=dict(page=1, total=0), qianchuanBound=True)
    elif "/video-remakes" in path:
        remake_calls.append((route.request.method, path.rsplit("/", 1)[-1]))
        data = (dict(id=remake_id, product="复刻任务示例", phase="SUCCEEDED", createdAt="2026-12-23T01:00:00Z")
                if path.endswith("/" + remake_id) else {})
    elif path.endswith("/notifications/read-all"):
        reads.append("all")
        data = sum(item["unread"] for item in messages)
        for item in messages:
            item["unread"] = False
    elif "/notifications/" in path:
        mid = path.split("/notifications/")[1].split("/")[0]
        reads.append(mid)
        for item in messages:
            if item["id"] == mid:
                item["unread"] = False
        data = None
    elif path.endswith("/plans"):
        data = dict(records=plans, total=len(plans), summary={},
                    metricTemplate=parse_qs(url.query).get("metricTemplate", ["PAYMENT"])[0])
    elif path.endswith("/plans/sync"):
        data = dict(accounts=[])
    else:
        data = []
    route.fulfill(json=dict(code=0, data=data))


def check_creative_bell(browser):
    original = messages[:]
    notices = [dict(id=f"old-{i}", bizType="SYSTEM", title="历史通知", body="通知详情",
                    sentAt="2026-12-21T10:00:00Z", unread=True) for i in range(51)]
    messages[:] = notices
    page = browser.new_page(viewport=dict(width=1420, height=720), device_scale_factor=4/3, service_workers="block")
    page.clock.install(time=datetime(2026, 12, 23, 10, tzinfo=timezone.utc))
    page.context.route("**/*", serve)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    page.goto("https://local.test/creatives")
    bell = page.locator(".ntc-anchor .el-button")
    card = page.locator(".ntc-alert")
    expect(bell).to_have_attribute("aria-label", "消息通知，51 条未读")
    expect(card).to_contain_text("你有 51 条未读消息")
    if len(sys.argv) > 1:
        page.screenshot(path=Path(sys.argv[1]).with_name("creative-unread.png"), animations="disabled",
                        clip=dict(x=840, y=0, width=580, height=235))
    page.clock.fast_forward(3100)
    expect(card).to_have_count(0)
    page.reload()
    expect(bell).to_have_attribute("aria-label", "消息通知，51 条未读")
    expect(card).to_have_count(0)
    messages.append(dict(notices[0], id="new", title="新消息", bizType="BUDGET_EXHAUST"))
    page.evaluate("window.dispatchEvent(new Event('lynx:inbox-changed'))")
    expect(card).to_contain_text("新消息")
    for width in (1420, 1896, 740, 375, 320):
        page.set_viewport_size(dict(width=width, height=720))
        anchor, box = bell.bounding_box(), card.bounding_box()
        assert 0 <= box["x"] and box["x"] + box["width"] <= width, (anchor, box)
        assert 0 < box["y"] - anchor["y"] - anchor["height"] <= 18, (anchor, box)
        tip = card.evaluate("""el => {
            const style = getComputedStyle(el, '::before');
            return el.getBoundingClientRect().right - el.clientLeft - parseFloat(style.right) - parseFloat(style.width) / 2;
        }""")
        assert abs(tip - (anchor["x"] + anchor["width"] / 2)) < 1, (anchor, box, tip)
        if len(sys.argv) > 1:
            page.screenshot(path=Path(sys.argv[1]).with_name(f"notice-{width}.png"), animations="disabled",
                            clip=dict(x=max(width-580, 0), y=0, width=min(580, width), height=235))
    card.get_by_label("关闭提醒").click()
    expect(card).to_have_count(0)
    expect(bell).to_have_attribute("aria-label", "消息通知，52 条未读")
    # A notification arriving while away can be older than one minute on return.
    messages.append(dict(notices[0], id="away"))
    page.reload()
    expect(card).to_contain_text("你有 53 条未读消息")
    expect(page.locator('.ntc-alert[data-kind="risk"]')).to_have_count(0)
    messages.append(dict(notices[0], id="live", title="实时消息"))
    page.evaluate("window.dispatchEvent(new Event('lynx:inbox-changed'))")
    expect(bell).to_have_attribute("aria-label", "消息通知，54 条未读")
    page.clock.fast_forward(3100)
    expect(card).to_contain_text("实时消息")
    card.get_by_text("查看消息").click()
    expect(page.locator(".ntc__hd span")).to_have_text("小灵")
    expect(page.locator(".ntc__item.is-highlighted")).to_contain_text("实时消息")
    assert not reads
    page.close()
    messages[:] = original


with sync_playwright() as engine:
    browser = engine.chromium.launch()
    check_creative_bell(browser)
    page = browser.new_page(viewport=dict(width=1920, height=1080), service_workers="block")
    page.clock.install(time=datetime(2026, 12, 23, 10, tzinfo=timezone.utc))
    page.set_default_timeout(5000)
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
    # Start with an old unread backlog, then deliver new messages through the normal refresh event.
    alerts = page.locator(".ntc-alert")
    expect(alerts).to_have_count(0)
    center.get_by_role("tab", name="未读", exact=False).click()
    center.get_by_label("消息类别").select_option("approval")
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()
    page.set_viewport_size(dict(width=1280, height=672))

    def notify(*new):
        messages.extend(new)
        with page.expect_response("**/api/v1/tenant/notifications") as response:
            page.evaluate("window.dispatchEvent(new Event('lynx:inbox-changed'))")
        response.value.finished()
        count = sum(item["unread"] for item in messages)
        expect(page.get_by_role("button", name=f"消息通知，{count} 条未读")).to_be_visible()

    def snapshot(name):
        if len(sys.argv) > 1:
            page.screenshot(path=Path(sys.argv[1]).with_name(name + ".png"), animations="disabled")

    def message(mid, kind, title, body, sent="2026-12-23T00:00:00Z"):
        return dict(id=mid, bizType=kind, title=title, body=body, sentAt=sent, unread=True, bizId="draft-1")

    risk = page.locator('.ntc-alert[data-kind="risk"]')
    notify(message("risk", "BUDGET_EXHAUST", "有 1 个计划消耗异常", "消耗增长较快，建议及时查看。"))
    expect(risk).to_be_visible()
    snapshot("risk")
    page.clock.fast_forward(6000)
    risk.get_by_text("收起").click()
    expand = risk.get_by_role("button", name="展开提醒")
    expect(expand).to_be_visible()
    expect(risk.get_by_text("消耗增长较快", exact=False)).not_to_be_visible()
    expect(risk.get_by_text("查看 ›", exact=True)).to_be_visible()
    expect(risk.locator("strong")).to_have_css("color", "rgb(235, 41, 67)")
    for width, height, name in [(1640, 800, "quiet-risk"), (375, 740, "collapsed-mobile"), (1280, 672, "collapsed")]:
        page.set_viewport_size(dict(width=width, height=height))
        snapshot(name)
        chip = risk.bounding_box()
        anchor = page.locator(".ntc-anchor .el-button").bounding_box()
        dates = page.locator(".statistics-picker").bounding_box()
        assert chip["width"] < 260 and chip["height"] <= 40, chip
        assert 0 <= chip["x"] and abs(chip["x"] + chip["width"] - anchor["x"] - anchor["width"] / 2) < 1, (chip, anchor)
        assert chip["y"] >= anchor["y"] + anchor["height"], (chip, anchor)
        assert chip["y"] + chip["height"] <= dates["y"], (chip, dates)
    notify()
    expand.click()
    expect(risk.get_by_text("收起")).to_be_visible()
    assert reads == [], reads
    notify(dict(messages[2], id="success"))
    success = page.locator('.ntc-alert[data-kind="success"]')
    expect(success).to_contain_text("视频已生成")
    snapshot("stack")
    page.clock.fast_forward(3100)
    expect(success).to_be_visible()
    notify()
    page.clock.fast_forward(2000)
    expect(success).not_to_be_visible()
    expect(risk).to_be_visible()
    risk.get_by_label("关闭提醒").click()
    notify()
    expect(alerts).to_have_count(0)

    notify(message("regular", "SYSTEM", "系统提醒", "普通消息"))
    expect(alerts).to_contain_text("系统提醒")
    page.clock.fast_forward(3100)
    expect(alerts).to_have_count(0)

    # Same plan, older timestamp. Opening the card must reset both filters and scroll by message ID.
    advice = message("advice", "OPTIMIZATION_ADVICE", "小灵发现新的放量机会", "有 1 个计划表现较好，等你确认。", "2026-12-21T00:00:00Z")
    advice["decision"] = dict(planName="运动装备 · 直播全域", kind="BUDGET", pending=True)
    notify(advice)
    expect(alerts).to_contain_text("待确认")
    snapshot("decision")
    alerts.get_by_text("查看消息").click()
    expect(center).to_be_visible()
    expect(center.get_by_label("消息类别")).to_have_value("all")
    target = center.locator(".ntc__item.is-highlighted")
    expect(target).to_contain_text(advice["title"])
    expect(target).to_contain_text("待确认 · 未读")
    expect(target).to_be_in_viewport(ratio=0.95)
    expect(target).to_be_focused()
    assert not reads, reads
    snapshot("panel")
    target.get_by_role("button", name=advice["title"] + "，标为已读").click()
    detail = center.locator(".ntc-detail")
    expect(detail).to_contain_text("待确认 · 已读")
    expect(detail).to_contain_text("运动装备 · 直播全域")
    expect(detail).to_contain_text("仍待确认 · 阅读消息不会追加预算")
    snapshot("read-pending")
    detail.get_by_role("button", name="返回消息列表").click()
    expect(target).not_to_contain_text("未读")
    expect(target).to_contain_text("待确认")
    expect(target).to_contain_text("查看优化建议")
    assert reads == ["advice"], reads
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()

    page.set_viewport_size(dict(width=375, height=740))
    notify(dict(advice, id="advice2", unread=True, title=advice["title"] * 5))
    expect(alerts).to_be_visible()
    box = alerts.bounding_box()
    assert box["x"] >= 0 and box["x"] + box["width"] <= 375, box
    snapshot("mobile")
    page.clock.fast_forward(3100)
    expect(alerts).to_have_count(0)
    assert reads == ["advice"], reads
    page.set_viewport_size(dict(width=1280, height=672))
    notify(message("second", "BUDGET_EXHAUST", "预算耗尽", "请检查当日预算"),
           message("third", "QC_ABNORMAL_PAUSE", "计划异常暂停", "请查看计划"))
    expect(risk).to_contain_text("预算耗尽")
    risk.get_by_text("下一条", exact=False).click()
    expect(risk).to_contain_text("计划异常暂停")
    risk.get_by_label("关闭提醒").click()
    risk.get_by_text("收起").click()
    page.reload()
    expect(risk).to_contain_text("预算耗尽")
    expect(expand).to_be_visible()
    expect(risk.get_by_text("下一条", exact=False)).to_have_count(0)
    risk.get_by_text("预算耗尽").click()
    expect(center.locator(".is-highlighted")).to_contain_text("预算耗尽")
    assert reads == ["advice"], reads
    center.get_by_role("button", name="全部标为已读", exact=True).click()
    expect(page.get_by_role("button", name="消息通知，0 条未读")).to_be_visible()
    expect(center.locator(".is-unread")).to_have_count(0)
    center.get_by_role("tab", name="未读", exact=False).click()
    expect(center).to_contain_text("暂无未读消息")
    expect(center.locator(".ntc__ft")).to_contain_text("共 0 条消息")
    expect(page.locator(".ntc-anchor .el-badge__content")).not_to_be_visible()
    page.clock.fast_forward(4000)
    snapshot("no-unread")
    assert reads == ["advice", "all"], reads
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()

    # Card text is a short summary; the panel retains the detailed result and original action.
    page.clock.fast_forward(4000)
    expect(page.get_by_text("已全部标为已读", exact=True)).not_to_be_visible()
    digest = page.locator('.ntc-alert[data-kind="digest"]')
    growth = message("growth", "OPTIMIZATION_ADVICE", "小灵发现新的放量机会", "等你确认。")
    rejected = message("audit", "AUDIT_REJECT", "计划审核未通过", "请查看审核原因。")
    notify(growth, rejected, message("report", "DAILY_REPORT", "日报", ""),
           message("passed", "AUDIT_PASS", "广告已通过审核", ""), dict(messages[2], id="generated", unread=True))
    expect(alerts).to_have_count(1)
    expect(digest).to_contain_text("你有 5 条新消息")
    expect(digest).to_contain_text("其中 2 条需要你处理。")
    expect(digest).to_contain_text("消息汇总")
    expect(digest.locator(".notice-icon rect")).to_have_count(1)
    snapshot("message-digest")
    notify()
    digest.get_by_text("查看消息").click()
    expect(center.get_by_role("tab", name="未读", exact=False)).to_have_attribute("aria-selected", "true")
    expect(target).to_have_count(5)
    expect(target.first).to_be_focused()
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()
    notify()
    expect(alerts).to_have_count(0)
    assert reads == ["advice", "all"], reads

    notify(message("protected", "OPTIMIZATION_EXECUTION", "消耗保护：已暂停投放",
                   "计划「测试计划」已暂停投放，平台已核实。当天消耗 ¥125，保护金额 ¥120.00。这次暂停的是广告投放，不是盯盘规则。"))
    expect(success).to_contain_text("小灵已按规则暂停 1 个计划")
    expect(success).to_contain_text("当天消耗已达到保护金额 ¥120。")
    expect(success.locator(".notice-icon g path")).to_have_count(2)
    snapshot("protection-success")
    page.clock.fast_forward(3100)
    expect(success).to_be_visible()
    page.clock.fast_forward(2000)
    expect(alerts).to_have_count(0)

    notify(message("denied", "OPTIMIZATION_EXECUTION", "消耗保护暂停未成功", "计划「测试计划」未执行暂停投放。平台拒绝写入。"))
    expect(risk).to_contain_text("重要风险")
    expect(risk).to_contain_text("计划可能仍在消耗，请立即核对。")
    expect(risk.locator(".notice-icon g path")).to_have_count(2)
    snapshot("protection-failure")
    page.clock.fast_forward(10000)
    risk.get_by_text("收起").click()
    expand.click()
    risk.get_by_text("查看消息").click()
    expect(target).to_contain_text("重要风险 · 未读")
    expect(target).to_contain_text("平台拒绝写入")
    expect(target).to_contain_text("查看盯盘")
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()

    notify(message("roi", "OPTIMIZATION_ADVICE", "净成交 ROI 低于预期", "测试计划：净成交ROI低于本计划要求。"))
    expect(alerts).to_have_attribute("data-kind", "attention")
    expect(alerts).to_contain_text("小灵发现 1 个计划需要关注。")
    expect(alerts).to_contain_text("投放风险")
    expect(alerts.get_by_text("收起")).to_have_count(0)
    snapshot("roi-alert")
    page.clock.fast_forward(3100)
    expect(alerts).to_have_count(0)
    assert reads == ["advice", "all"], reads

    failure = dict(messages[3], id="failed", unread=True, result=dict(messages[3]["result"], failed=1))
    notify(failure)
    expect(alerts).to_have_attribute("data-kind", "attention")
    expect(alerts).to_contain_text("有 1 条视频生成失败")
    snapshot("material-failure")
    page.clock.fast_forward(3100)
    expect(alerts).to_have_count(0)
    notify(message("rejected", "AUDIT_REJECT", "计划审核未通过", "请查看计划详情中的审核原因。"))
    expect(alerts).to_contain_text("有 1 条广告未通过审核")
    snapshot("audit-rejection")
    alerts.get_by_text("查看消息").click()
    expect(target).to_contain_text("查看审核原因")
    expect(target).to_contain_text("广告审核 · 未读")
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()

    done = message("remake", "VIDEO_REMAKE_COMPLETED", "你的爆款复刻视频已生成", "新视频已生成，可查看复刻效果。")
    notify(dict(done, bizId=remake_id))
    expect(alerts).to_have_attribute("data-kind", "notice")
    expect(alerts).to_contain_text("爆款复刻")
    snapshot("remake-completed")
    page.clock.fast_forward(3100)
    alerts.get_by_text("查看消息").click()
    expect(target).to_contain_text("爆款复刻 · 未读")
    expect(target).to_be_in_viewport()
    assert reads == ["advice", "all"] and not remake_calls
    snapshot("remake-notice")
    target.get_by_role("button", name="查看复刻效果", exact=True).click()
    expect(page.locator(".remake-result")).to_be_visible()
    expect(page.locator(".remake-dialog")).to_contain_text(remake_id)
    assert reads == ["advice", "all", "remake"], reads
    assert [call for call in remake_calls if call != ("GET", "capability")] == [("GET", remake_id)], remake_calls
    page.keyboard.press("Escape")
    expect(page.locator(".remake-dialog")).not_to_be_visible()
    expect(page).to_have_url("https://local.test/creatives")
    assert not errors, errors
    page.close()

    # Re-enter through the real login form. Only the HTTP responses are simulated.
    messages[:] = [dict(advice, unread=False, sentAt="2026-12-23T01:00:00Z"), rejected, message("done", "AUDIT_PASS", "审核成功", ""),
                   message("info", "SYSTEM", "系统消息", "")]
    page = browser.new_page(viewport=dict(width=1280, height=672), service_workers="block")
    page.clock.install(time=datetime(2026, 12, 23, 10, tzinfo=timezone.utc))
    page.set_default_timeout(5000)
    page.context.route("**/*", serve)
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.goto("https://local.test/login")
    page.get_by_text("使用密码登录", exact=False).first.click()
    page.locator("#pwd-phone").fill("13800000000")
    page.locator("#pwd-password").fill("fixture1234")
    page.locator('label[for="pwd-agree"]').click()
    page.locator('button[type="submit"]').click()
    digest = page.locator('.ntc-alert[data-kind="digest"]')
    expect(digest).to_contain_text("你有 2 项待处理事项")
    expect(digest).to_contain_text("包括放量确认和广告审核反馈。")
    expect(digest).to_contain_text("待办汇总")
    snapshot("login-digest")
    page.clock.fast_forward(1500)
    notify()
    digest.get_by_text("查看消息").click()
    center = page.get_by_role("dialog", name="通知中心")
    expect(center.get_by_role("tab", name="全部", exact=False)).to_have_attribute("aria-selected", "true")
    expect(center.locator(".is-highlighted")).to_have_count(2)
    expect(center.locator(".is-highlighted:not(.is-unread)")).to_contain_text(advice["title"])
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()
    page.reload()
    expect(page.get_by_role("button", name="消息通知，3 条未读")).to_be_visible()
    expect(page.locator(".ntc-alert")).to_have_count(0)
    auth = page.locator('.ntc-alert[data-kind="attention"]')
    notify(message("expired", "TOKEN_EXPIRED", "授权已失效", "请重新授权巨量千川"))
    expect(auth).to_contain_text("店铺广告账户授权已失效")
    expect(auth).to_contain_text("部分盯盘检查受限，请重新授权。")
    expect(auth).to_contain_text("账户授权")
    expect(auth.get_by_text("收起")).to_have_count(0)
    snapshot("account-authorization")
    auth.get_by_text("查看消息").click()
    center = page.get_by_role("dialog", name="通知中心")
    target = center.locator(".ntc__item.is-highlighted")
    expect(target).to_contain_text("账户授权 · 未读")
    expect(target).to_contain_text("请重新授权巨量千川")
    expect(target.get_by_role("button", name="重新授权", exact=True)).to_be_visible()
    center.get_by_role("button", name="关闭消息面板").click()
    expect(center).not_to_be_visible()
    expect(page.get_by_role("button", name="消息通知，4 条未读")).to_be_visible()
    snapshot("closed-unread")
    notify(message("hold", "OPTIMIZATION_ACCOUNT_HOLD", "盯盘优化受限：广告账户授权", "广告账户授权不可用，恢复后请重新核对盯盘规则。"))
    expect(auth).to_contain_text("账户授权")
    page.clock.fast_forward(3100)
    expect(page.locator(".ntc-alert")).to_have_count(0)
    expect(page.get_by_role("button", name="消息通知，5 条未读")).to_be_visible()
    # An old, collapsed red alert must not return as a truncated authorization card on reload.
    page.evaluate("""sessionStorage.setItem('lynx.inbox.reminders:' + JSON.stringify(['tenant', 'owner']),
        JSON.stringify({pinned: ['hold'], collapsed: 'hold'}))""")
    page.reload()
    expect(page.get_by_role("button", name="消息通知，5 条未读")).to_be_visible()
    expect(page.locator(".ntc-alert")).to_have_count(0)
    notify(message("close", "SYSTEM", "可以关闭的消息", "不标为已读"))
    page.locator(".ntc-alert").get_by_label("关闭提醒").click()
    notify()
    expect(page.locator(".ntc-alert")).to_have_count(0)
    expect(page.get_by_role("button", name="消息通知，6 条未读")).to_be_visible()
    notify(message("a", "SYSTEM", "新消息一", ""), message("b", "SYSTEM", "新消息二", ""))
    expect(digest).to_contain_text("你有 2 条新消息")
    page.clock.fast_forward(1500)
    notify()
    page.clock.fast_forward(1600)
    expect(page.locator(".ntc-alert")).to_have_count(0)
    assert reads == ["advice", "all", "remake"], reads
    assert not errors, errors
    browser.close()
