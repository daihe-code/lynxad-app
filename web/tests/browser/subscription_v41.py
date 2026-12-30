"""Offline visual regression: run after npm run build. No external requests are allowed."""
from playwright.sync_api import sync_playwright
from pathlib import Path
from datetime import datetime, timezone, timedelta
from urllib.parse import urlparse, urlencode
import sys, os, hashlib, json, re, subprocess, yaml
DIST = Path("dist").resolve()
OUT = Path(sys.argv[1])
OUT.mkdir(exist_ok=True,parents=True)
assert (DIST/'index.html').is_file(), "Run npm run build first"
FAILED=[]
resources=Path(__file__).resolve().parents[3]/'lynx-ad-app/src/main/resources'
terms=yaml.safe_load((resources/'billing/subscription-terms-personal.yml').read_text(encoding='utf-8'))['lynx']['ad']['billing']
billing=yaml.safe_load((resources/'application.yml').read_text(encoding='utf-8'))['lynx']['ad']['billing']
digest=billing['personal-rules-digest']
rules=dict(version='subscription-terms-v4.4-p',digest=digest,service=terms['personal-service-terms'],refund=terms['personal-refund-terms'])
prior_rules=dict(rules,version='subscription-terms-v4.3-p',digest=billing['v43-personal-rules-digest'],points=terms['personal-point-terms'])
assert all('暂不提供团队协作' in rules[k] for k in ('service','refund'))
assert hashlib.sha256('\n'.join(rules[k] for k in ('version','service','refund')).encode()).hexdigest()==digest
EXPECTED={
    1:'个人服务',2:'包年一次支付',3:'选择入门版',4:'包年一次支付',5:'¥799.00',6:'¥1,599.00',7:'¥20,389.80',
    8:'¥4,999.00',9:'¥99.00',10:'勾选协议后自动显示付款码',11:'购买 28,800 积分',12:'购买 96,000 积分',
    13:'20 秒商品视频',14:'积分详情',15:'退回未使用积分',16:'暂占不等于实际扣费',17:'支付账单',
    18:'修改或删除资料不会改变已提交的开票申请',19:'申请开票',20:'渠道正在确认付款',21:'+28,800 积分',
    22:'¥5,999.00',23:'增购需要有效正式订阅',24:'积分使用说明',25:'取消后续订阅',26:'购买 28,800 积分',
    27:'选择适合你的服务方案',28:'个人服务',29:'包年一次支付',30:'选择入门版',31:'包年一次支付',
    32:'确认自动扣分预算',33:'原票号 BLUE-1',34:'积分到账状态待核对',35:'确认下期方案',
    36:'原订单支付信息暂不可用',37:'请使用支付宝扫码支付',
    38:'个人高阶版 · 下期报价',39:'个人服务',40:'原订单号：original',41:'套餐权益',42:'高阶版',43:'确认下期方案',
    44:'选择适合你的服务方案',45:'订单已关闭',46:'订单已关闭',47:'支付成功',48:'订单已关闭',49:'订单已关闭',
    50:'选择适合你的服务方案',51:'取消处理中',52:'积分消耗记录',53:'确认取消',
    54:'关联订单：order',55:'20 秒商品视频',56:'历史测试抬头',57:'积分详情',58:'查看账单与发票',
    59:'确认套餐变更',60:'确认套餐变更',61:'个人服务',62:'当前没有自动续费',63:'生成中',64:'查看原因并重试',
    65:'查看进度',66:'增购需要有效正式订阅',67:'当前可用积分已用完',68:'订阅已到期',69:'确认到期取消',
    70:'886,101',71:'专业版',72:'确认套餐变更',73:'付款码已过期',74:'待结算，未扣分',75:'¥1,599.00',76:'¥5,999.00',77:'购买 28,800 积分',78:'请使用支付宝扫码支付',
    79:'暂时无法显示付款码',80:'暂时无法显示付款码',81:'支付成功',82:'支付宝暂不可用',83:'请使用支付宝扫码支付',
    84:'原订单号：existing',85:'原订单号：existing',86:'选择适合你的服务方案',
    87:'积分消耗记录',88:'积分消耗记录',89:'抵扣成功',90:'¥18,390.80',91:'支付成功',92:'选择适合你的服务方案',93:'选择适合你的服务方案',
    94:'原订单号：original',95:'选择适合你的服务方案'
}
NOW = "2026-12-20T01:00:00Z"
END = "2031-01-20T01:00:00Z"

def sku(code, name, standard, first, points, accounts):
    return dict(code=code, name=name, standardMonthFen=standard*100, monthFen=first*100,
                yearFen=standard*1020 if code!='P0' else 0, monthlyPoints=points, accounts=accounts,
                rank=int(code[1])+1, monitoring=True, spaces=1,
                series='PERSONAL', version='subscription-v4.1', termsVersion=rules['version'])

plans=[sku('P0','个人体验版',99,99,7500,2),sku('P1','个人入门版',899,799,20000,5),
       sku('P2','个人专业版',1999,1599,96000,10),sku('P3','个人高阶版',5999,4999,408000,20)]
PAGE_PAY=(6,11,22,35)  # start, top-up, upgrade, next term
GATEWAY='https://openapi.alipay.com/gateway.do?method=alipay.trade.page.pay&sign=offline'
def page_pay(order, mode, scene):
    attempt='ali_'+str(mode.get('codes',1)).zfill(32)
    biz=dict(out_trade_no=attempt,total_amount=f"{order['payableFen']/100:.2f}",product_code='FAST_INSTANT_TRADE_PAY',
             time_expire=order['paymentExpiresAt'])
    def link(**fields):
        return GATEWAY+'&'+urlencode(dict(app_id='offline',biz_content=json.dumps({**biz,**fields})))
    mode['full']=link(qr_pay_mode='2')
    mode['frame']=link(qr_pay_mode='4',qrcode_width=200)
    if scene==79:mode['frame']=mode['frame'].replace('alipay.com','alipay.com.invalid')
    if scene==80:mode['frame']=link(qr_pay_mode='4',qrcode_width=200,out_trade_no='different')
    return dict(order=order,confirming=False,alipayQrUrl=mode['frame'],
                payment=dict(channel='ALIPAY',paymentId=attempt,codeUrl=mode['full'],mockReady=False))

def fixture(p, req, scene, mode):
    active = scene not in (5,6,7,8,9,66,68,75,79,80,81,82,83)
    code = {23:'P0',30:'P1',31:'P3',39:'P3'}.get(scene,'P2')
    plan = next(x for x in plans if x['code']==code)
    tenant = '示例用户的个人服务'
    me=dict(tenantId='sample',userId='owner',nickname='示例用户',tenantName=tenant,
            memberRole='OWNER',displayPlanName=plan['name'],subscriptionPlanCode=code if active else None,
            subscriptionStatus='ACTIVE' if active else 'NONE',periodStart=NOW,periodEnd=END)
    summary=dict(name=tenant,tenantId='sample',role='OWNER',accountLimit=10,accountsUsed=2,
                 wallet=dict(available=46620 if mode.get('paid') else 17820,frozen=2600,consumed=2400))
    if scene==49 and p.endswith('/orders/order/check-payment') and mode.get('issued'):
        order=dict(orderId='order',status='PENDING_PAY',type='FIRST_SUBSCRIBE',planCode='P2',payableFen=mode['price'])
        if not mode.get('expiry'):
            mode['expiry']=datetime.now(timezone.utc)+timedelta(seconds=1)
            return dict(order,paymentExpiresAt=mode['expiry'].isoformat(),cancellationNotice='支付宝付款链接仍有效')
        assert (datetime.now(timezone.utc)-mode['expiry']).total_seconds()>=0.99
        return dict(order,status='CLOSED')
    if scene in (52,84,85):
        topup=dict(orderId='existing',status='PENDING_PAY',type='POINT_RECHARGE',payableFen=12000,payableYuan=120)
        if p.endswith('/recharge-catalog'):return dict(availability='AVAILABLE',options=[],pending=topup)
        if scene in (84,85) and p.endswith('/orders/existing/check-payment'):
            # Closed attempt, server clock ahead. The old API kept moving the deadline on every read.
            ahead=(datetime.now(timezone.utc)+timedelta(milliseconds=800)).isoformat()
            if scene==84:return dict(topup,paymentExpired=True,paymentExpiresAt=mode.setdefault('end',ahead))
            return dict(topup,paymentExpiresAt=ahead)
        if p.endswith('/orders/existing/check-payment'):return dict(topup,cancellationNotice='支付宝付款链接仍有效')
        if p.endswith('/points/orders/existing/close'):return dict(topup,status='CLOSED')
    if scene in (44,45,46,47,48,50,51,53,86,91,92,93,94,95):
        original=dict(orderId='original',status='PENDING_PAY',type='FIRST_SUBSCRIBE',planCode='P1',payableFen=79900,payableYuan=799)
        if scene==86:original.update(planCode='E2')
        if scene==53:original.update(planCode='P3',payableFen=499900,payableYuan=4999)
        if p.endswith('/orders/pending'):return original
        if p.endswith('/bills/orders/original'):
            mode['saved']=mode.get('saved',0)+1
            if scene==95 and mode.get('cancelling') and mode['saved']>=3:
                return dict(original,status='CLOSED')
            if scene==46 or scene in (45,50,91,92,93) and mode.get('cancelling'):
                return dict(original,status='PAID' if scene==91 else 'CLOSED')
            if mode.get('cancelling'):return dict(original,cancellationRequested=True)
            return original
        if p.endswith('/contracts/orders/original'):
            if scene==86:return dict(id='original',sku=dict(plans[1],code='E2',series='TEAM'),term='MONTH',action='START',expiresAt=END)
            return dict(id='original',sku=plans[3 if scene==53 else 1],amountFen=original['payableFen'],term='MONTH',action='START',expiresAt=END)
        if p.endswith('/orders/original/check-payment'):
            mode['checked']=mode.get('checked',0)+1
            if scene==45 and mode.get('cancelling'):return dict(original,status='CLOSED')
            if scene in (45,53):
                original.update(paymentExpiresAt=END,cancellationNotice='支付宝付款链接仍有效，将于 1月20日 09:00:00（北京时间）失效，届时可取消。')
            if scene==46 or scene==48 and mode.get('uncertain'):original.update(status='CLOSED')
            return original
        if p.endswith('/orders/original/close'):
            assert mode.get('saved')
            if scene in (45,50,51,91):
                mode['cancelling']=True
                return dict(original,cancellationRequested=True)
            return dict(original,status='PAID' if scene==47 else 'CLOSED')
    if scene==67:summary['wallet']['available']=0
    if scene==68 and p.endswith('/subscription'):
        return dict(hasPaidSubscription=False,planCode='P3',periodEnd='2020-01-01T00:00:00Z',status='EXPIRED')
    if scene==69 and p.endswith('/contracts'):
        return dict(workspaceSeries='PERSONAL',
            current=dict(sku=plan,term='MONTH',startsAt=NOW,endsAt=END,status='ACTIVE',id='c'),
            next=dict(sku=plans[1],term='MONTH',startsAt=END,status='SCHEDULED',id='next',scheduledChange=True))
    if scene==70:
        summary.update(accountLimit=3,accountsUsed=1)
        summary['wallet']['available']=886101
        if p.endswith('/subscription'):return dict(hasPaidSubscription=True,planName='专业版',planCode='pro',periodStart=NOW,periodEnd=END)
        if p.endswith('/contracts'):return dict(trialEligible=False,workspaceSeries='PERSONAL')
    if p.endswith('/retention-options'):
        if scene==89:
            return dict(target=plans[1],accounts=[dict(id=str(i),name='店铺'+str(i),advertiserId=str(11000000000000000000+i),required=False) for i in range(6)],spaces=[])
        return dict(target=plans[1],accounts=[dict(id='a',name='保留店铺',required=True)],spaces=[])
    if scene in (38,40,42,43):
        if scene==38 and p.endswith('/subscription'):
            return dict(hasPaidSubscription=True,planName='专业版',planCode='PROFESSIONAL',periodStart=NOW,periodEnd=END)
        if scene in (38,40) and p.endswith(('/orders/pending','/check-payment')):
            return dict(orderId='original',status='PENDING_PAY',type='FIRST_SUBSCRIBE',planCode='P1',payableFen=79900,payableYuan=799)
        if scene in (38,40) and p.endswith('/contracts/orders/original'):
            return dict(id='original',sku=plans[1],amountFen=79900,term='MONTH',action='START',expiresAt=END)
        if p.endswith('/contracts'):return dict(trialEligible=False,workspaceSeries='PERSONAL')
        if p.endswith('/contracts/catalog'):return [dict(x,monthFen=x['standardMonthFen']) for x in plans]
    if p.endswith('/me'): return me
    if p.endswith('/welcome'):return dict(acknowledged=True)
    if p.endswith('/workspaces'):return [summary]
    if p.endswith('/current'):return summary
    if p.endswith('/current/accounts'):return []
    if p.endswith('/subscription'):return dict(hasPaidSubscription=active,planName=plan['name'],planCode=code if active else None,
        remainingDays=7 if scene==23 else 21,periodStart=NOW,periodEnd=END,status='ACTIVE' if active else 'NONE')
    if p.endswith('/contracts/catalog'):return plans
    if scene==90 and p.endswith(('/contracts','/contracts/refresh')):
        return dict(renewalCreditable=True,
                    current=dict(sku=plan,term='MONTH',startsAt=NOW,endsAt=END,monthsGranted=1,status='ACTIVE',id='c'),
                    next=dict(sku=plan,term='MONTH',startsAt=END,endsAt='2031-02-20T01:00:00Z',monthsGranted=0,status='SCHEDULED',id='renewal',scheduledChange=True))
    if p.endswith(('/contracts','/contracts/refresh')):return dict(trialEligible=not active,workspaceSeries=plan['series'],
        current=dict(sku=plan,term='TRIAL' if code=='P0' else 'YEAR' if scene==89 else 'MONTH',startsAt=NOW,endsAt=END,monthsGranted=1,status='ACTIVE',id='c') if active else None)
    if p.endswith('/orders/pending'):return None
    if p.endswith('/contracts/quotes'):
        q=req.post_data_json
        target=next(x for x in plans if x['code']==q['planCode'])
        mode['price']=target['yearFen' if q['term']=='YEAR' else 'monthFen']
        if scene==90:
            mode['price']=1839080
            return dict(id='offer',sku=target,term=q['term'],action='SWITCH',amountFen=1839080,bonusPoints=0,
                        conversion=dict(creditFen=199900,unusedMonths=1,extraMonths=0,remainderFen=0,monthlyFen=169915,priceFen=2038980,
                                        points=dict(firstMonthEndMs=1897779600000,remainderPoints=0,balances=[dict(points=8000,expiresAtMs=1896138000000)]),
                                        renewal=dict(orderId='renewal',version=1,months=1,creditFen=199900)),
                        expiresAt=END,status='QUOTE')
        if scene==89:
            mode['price']=0
            return dict(id='offer',sku=target,term=q['term'],action='SWITCH',amountFen=0,bonusPoints=0,
                        conversion=dict(creditFen=1869065,unusedMonths=11,extraMonths=19,remainderFen=71065,monthlyFen=89900,priceFen=89900,
                                        points=dict(firstMonthEndMs=1897779600000,remainderPoints=56852,balances=[dict(points=123.25,expiresAtMs=1901000000000)])),
                        expiresAt=END,status='QUOTE')
        if scene in (22,59,60,72,76):
            price=target['yearFen' if q['term']=='YEAR' else 'standardMonthFen']
            mode['price']=price
            return dict(id='offer',sku=target,term=q['term'],action='SWITCH',amountFen=price,bonusPoints=0,
                        conversion=dict(creditFen=0,unusedMonths=0,extraMonths=0,remainderFen=0,monthlyFen=price,priceFen=price),
                        expiresAt=END,status='QUOTE')
        if scene in (35,38,40,43):
            mode['price']=target['standardMonthFen']
            target=dict(target,monthFen=mode['price'])
        return dict(id='offer',sku=target,term=q['term'],action='NEXT' if scene in (35,38,40,42,43,70) else 'START',amountFen=mode['price'],bonusPoints=0,
                    startsAt=NOW,endsAt=END,
                    expiresAt=END,status='QUOTE')
    recharge = scene in (11,12,20,21,34,73,77,78)
    if p.endswith('/points/orders'):mode['price']=int(req.post_data_json['code'].split('_')[1])*100
    order=dict(orderId='replacement' if mode.get('voided') else 'order',status='PENDING_PAY',type='POINT_RECHARGE' if recharge else 'SUBSCRIPTION',
               planCode='TOPUP_360_V41' if recharge else 'P2',payableFen=mode.get('price',0),payableYuan=mode.get('price',0)/100)
    if scene in (73,78) and p.endswith(('/check-payment','/prepare')):
        if p.endswith('/prepare') and not req.post_data_json['deferPagePay']:
            mode['codes']=mode.get('codes',0)+1
            mode['deadline']=(datetime.now(timezone.utc)+timedelta(seconds=2 if mode['codes']==1 else 295)).isoformat()
        if mode.get('deadline'):order['paymentExpiresAt']=mode['deadline']
    if scene in (*PAGE_PAY,7,8,9,12,75,76,77,79,80,81,83):
        order['paymentExpiresAt']=mode.setdefault('expires',(datetime.now(timezone.utc)+timedelta(minutes=15)).isoformat())
    if scene==81 and mode.get('loads') and p.endswith('/check-payment'):
        return dict(order,status='PAID')
    if p.endswith(('/checkout','/check-payment','/points/orders')):return order
    if scene in PAGE_PAY and p.endswith('/close'):
        mode.update(voided=True,codes=2)
        mode.pop('expires',None)
        return dict(order,status='CLOSED')
    if p.endswith('/prepare'):
        if scene==89:return dict(order=dict(order,status='PAID'),payment=None,confirming=False)
        if scene not in (20,21,34):
            defer=req.post_data_json['deferPagePay']
            mode.setdefault('prepare',[]).append(defer)
            if defer:return dict(order=order,confirming=False,pagePayReady=True,payment=None)
        if scene==49:
            mode['issued']=True
            mode['expiry']=datetime.now(timezone.utc)+timedelta(seconds=1)
            order.update(paymentExpiresAt=mode['expiry'].isoformat(),cancellationNotice='支付宝付款链接仍有效')
        if scene in (36,37,49):
            url={36:GATEWAY.replace('alipay.com','alipay.com.invalid'),37:'https://qr.alipay.com/old'}.get(scene,GATEWAY)
            return dict(order=order,confirming=False,payment=dict(channel='ALIPAY',codeUrl=url,mockReady=False))
        if scene in (21,34):order['status']='PAID'
        if scene==21:mode['paid']=True
        if scene in (20,21,34):return dict(order=order,confirming=scene==20,payment=None)
        return page_pay(order,mode,scene)
    if p.endswith('/after-sales'):return dict(orderId='order',fulfillment='FULFILLED' if scene==21 else 'RECORDED',cases=[])
    if scene==74 and p.endswith('/tasks/task/batches'):
        return dict(taskKey='video:1',taskId='task',state='HELD',charged=None,held='0',debt='0',heldWithoutBatch='0',
                    legacy=False,quoted='2600',reserved='0',released='0',rateVersion='usage',items=[],batches=[])
    if p.endswith('/tasks/task/batches'):
        return dict(taskKey='video:1',taskId='task',state='SETTLED',charged='2400',held='0',debt='0',heldWithoutBatch='0',chargedWithoutBatch='0',legacy=False,
                    quoted='2600',reserved='2600',released='200',requested=dict(video_second=20),rateVersion='cny-004-v4.1',
                    items=[dict(unit='video_second',quantity=20,unitPoints='120',points='2400')],
                    batches=[dict(batchId='monthly',source='SUBSCRIPTION',expiresAt=END,held='0',charged='2400',expiredReturn='0',repayment=False)])
    if p.endswith('/checkout/rules'):return dict(prior_rules if scene==84 else rules,channel='WECHAT' if scene==82 else 'ALIPAY')
    if p.endswith('/recharge-catalog'):return dict(availability='AVAILABLE',options=[dict(code='TOPUP_'+str(n)+'_V41',priceFen=n*100,points=n*80,validityMonths=12) for n in (120,360,1200)])
    if p.endswith('/points/summary'):return dict(scope='TENANT',held='2600',used='2400',snapshotAt=NOW,earliestExpiry=END)
    if p.endswith('/workflow-budgets'):return [dict(perTaskCap=10,scope='选品 · 智能组合推荐',workflow='RECOMMENDATION',month='2026-12',enabled=True,limitPoints=0,held=0,spent=0,revision=0,tariff='local')]
    if p.endswith('/points/tasks'):
        row=dict(id='task',taskKey='video:1',name='20 秒商品视频',bindingId='example',account='示例店铺',actor='示例用户',types=['VIDEO'],
                 status='COMPLETED',basis='POSTED',reportAt=NOW,postedAt=NOW,submittedAt=NOW,used='2400',held='0',returned='200')
        if scene==74:row.update(status='RUNNING',used='0',returned='0',basis='SUBMITTED',postedAt=None)
        return dict(items=[row],page=1,pageSize=10,accounts=[],actors=[],ownOnly=False,totals=dict(count=1,used='2400',held='0',returned='200'))
    bill=dict(id='order',title='个人专业版',project='SUBSCRIPTION',status='PAID',method='WECHAT',at=NOW,
              paymentTime=True,dueFen=159900,paidFen=159900,refundedFen=0,refundPendingFen=0)
    if p.endswith('/invoices/applications'):return dict(items=[dict(id='req',orderId='order',title='历史测试抬头',kind='COMPANY',amountFen=159900,reversedFen=0,status='ISSUED',requestedAt=NOW,documentId='doc')],page=1,count=1)
    if scene in (64,65) and p.endswith('/bills/history'):
        inv=dict(status='开票失败' if scene==64 else '开票中',availableFen=159900 if scene==64 else 0,
                 issuedFen=0,pendingFen=159900 if scene==65 else 0)
        return dict(items=[bill],invoices=dict(order=inv),page=1,pageSize=10,totals=dict(count=1,netFen=159900,paidFen=159900,refundedFen=0,refundPendingFen=0))
    if p.endswith('/bills/history'):return dict(items=[bill],invoices=dict(order=dict(status='未申请',availableFen=159900,issuedFen=0,pendingFen=0)),page=1,pageSize=10,totals=dict(count=1,netFen=159900,paidFen=159900,refundedFen=0,refundPendingFen=0))
    if p.endswith('/invoices/history'):return [
        dict(id='red',operation='REVERSE',status='SUCCESS',amountFen=30000,documentNo='RED-1',originalNo='BLUE-1',createdAt=NOW),
        dict(id='blue',operation='ISSUE',status='SUCCESS',amountFen=159900,documentNo='BLUE-1',createdAt=NOW)]
    if scene==33:
        bill['refundedFen']=30000
        if p.endswith('/invoices'):return dict(items=[dict(order=bill,invoice=dict(status='已开票',issuedFen=129900,pendingFen=0,availableFen=0))],profiles=[],enabled=True,more=False)
    if p.endswith('/invoices'):return dict(items=[dict(order=bill,invoice=dict(status='未申请',issuedFen=0,pendingFen=0,availableFen=159900))],
        profiles=[dict(id='p',kind='PERSONAL',title='示例用户',taxNo='',email='local@example.invalid',preferred=True,revision=1)],enabled=True,more=False)
    return []

def check_plan_quotes(page,card,selected,n,calls):
    for sku in plans[1:4]:
        code=sku['code']
        card(code).locator('button').click()
        page.locator('.cashier-benefits').wait_for()
        selected(code)
        assert page.locator('.cashier-order h3').inner_text()==sku['name'].removeprefix('个人')
        assert page.locator('.cashier-amount').inner_text()==f"¥{sku['standardMonthFen']/100:,.2f}"
        assert page.locator('.cashier-benefits strong').all_inner_texts()==[f"{sku['accounts']} 个",f"{sku['monthlyPoints']:,}"]
        assert '原订单号' not in page.locator('.cashier-order').inner_text()
        if n==43:
            agreement=page.locator('.cashier-agreement input')
            agreement.wait_for()
            assert not agreement.is_checked()
        else:
            assert not page.locator('.cashier-agreement').count()
            assert page.locator('.modal__title').inner_text()==sku['name']+' · 下期报价'
        if n==38:
            page.locator('.modal__box').screenshot(path=OUT/f'quote-{code}.png',animations='disabled')
        if code!='P3':
            page.locator('.modal__close').click()
            page.locator('.cashier').wait_for(state='hidden')
            selected(code)
    assert not any(p.endswith(('/check-payment','/checkout','/prepare','/close')) for p in calls)
    assert sum(p.endswith('/contracts/quotes') for p in calls)==3
    if n==40:
        page.get_by_text('继续支付原订单',exact=True).click()
        page.get_by_text('原订单详情',exact=True).wait_for()
        page.get_by_text('原订单金额',exact=True).wait_for()
        page.locator('.cashier-amount').get_by_text('¥799.00').wait_for()
        page.locator('.cashier-plan h3').get_by_text('入门版',exact=True).wait_for()
        assert page.locator('.cashier-plan small').inner_text()=='个人服务 · 包月'
        assert page.locator('.cashier-order-id').inner_text()=='原订单号：original'
        assert not any(p.endswith(('/checkout','/prepare','/close')) for p in calls)

def check_selected_plan(page,code):
    item=page.locator('[data-plan='+code+']')
    item.locator('.subscription-plan__choice:checked').wait_for(state='attached')
    assert page.locator('.subscription-catalog').get_by_text('当前套餐',exact=True).count()==0
    assert page.locator('.subscription-plan--selected').count()==1
    assert 'subscription-plan--selected' in item.get_attribute('class')
    assert page.locator('thead .subscription-table__current').inner_text()==item.locator('h3').inner_text().strip()
    assert item.locator('button.subscription-button--primary').count()==1

def check_selection(page,n,calls):
    def card(code):return page.locator('[data-plan='+code+']')
    def selected(code):check_selected_plan(page,code)
    def switch(text):page.locator('.subscription-selectors').get_by_text(text,exact=True).click()
    selected('P3' if n==39 else 'P2')
    card('P0').locator('h3').click()
    selected('P0')
    assert page.locator('.subscription-plan__action').all_inner_texts()==['购买7天体验','选择入门版','选择专业版','选择高阶版']
    card('P0').locator('button').click()
    page.get_by_text('体验版限首次体验',exact=True).wait_for()
    page.locator('.modal__close').click()
    card('P1').locator('.subscription-plan__points').click()
    selected('P1')
    assert card('P2').get_by_text('推荐·持续经营投放',exact=True).is_visible()
    switch('包年')
    selected('P1')
    assert page.locator('[data-plan]').count()==4
    switch('包月')
    selected('P1')
    assert not any(p.endswith(('/quotes','/check-payment','/checkout','/prepare')) for p in calls)
    if n in (39,41):
        card('P1').locator('input').press('ArrowRight')
        selected('P2')
        card('P2').locator('input').press('ArrowLeft')
        selected('P1')
        card('P1').evaluate('el=>el.scrollIntoView({block:"center"})')
        return
    if n==42:
        switch('包年')
        card('P3').locator('button').click()
        page.locator('.cashier-agreement').wait_for()
        assert page.locator('.cashier-amount').inner_text()==f"¥{plans[3]['yearFen']/100:,.2f}"
        assert not page.locator('.cashier-agreement input').is_checked()
        page.locator('.modal__close').click()
        page.locator('.cashier').wait_for(state='hidden')
        selected('P3')
        switch('包月')
        selected('P3')
        assert not any(p.endswith(('/checkout','/prepare')) for p in calls)
        return
    check_plan_quotes(page,card,selected,n,calls)

# The embedded gateway draws its 200px code at the top left, not at the center of a larger viewport.
QR_PAGE="""<!doctype html><style>
body { margin:0 }
svg { display:block }
</style>""" + subprocess.check_output(['node','-e',
    "require('qrcode').toString('offline checkout fixture only',{type:'svg',width:200,margin:0}).then(s=>process.stdout.write(s))"
],cwd=DIST.parent,text=True)

def assert_qr_layout(page):
    assert page.locator('.alipay-frame').evaluate("""frame=>{
        const code=frame.firstElementChild;
        const outer=frame.getBoundingClientRect(), inner=code.getBoundingClientRect();
        const gaps=[inner.left-outer.left, outer.right-inner.right, inner.top-outer.top, outer.bottom-inner.bottom];
        return frame.offsetWidth===232 && frame.offsetHeight===232 &&
          code.offsetWidth===200 && code.offsetHeight===200 &&
          gaps.every(gap=>Math.abs(gap-16)<0.5);
    }"""), 'Expected a centered 200px QR with 16px on each side'

def assert_complete_qr(page):
    code=page.frame_locator('.cashier-code iframe').locator('svg')
    code.wait_for()
    assert_qr_layout(page)
    # Check actual edges and document dimensions, not just scrollbar visibility.
    assert code.evaluate("""svg=>{
        const r=svg.getBoundingClientRect(), doc=document.scrollingElement;
        return r.width===200 && r.height===200 && r.left>=0 && r.top>=0 &&
          r.right<=innerWidth && r.bottom<=innerHeight &&
          doc.scrollWidth<=innerWidth && doc.scrollHeight<=innerHeight;
    }"""), 'QR exceeds embedded viewport'
    assert page.locator('.cashier-code iframe').evaluate("""el=>{
        const r=el.getBoundingClientRect(), panel=el.closest('.modal__body').getBoundingClientRect();
        const amount=el.closest('.cashier-payment').querySelector('.cashier-amount').getBoundingClientRect();
        return r.left>=panel.left && r.top>=panel.top && r.right<=panel.right && r.bottom<=panel.bottom &&
          (panel.height<440 || amount.top>=panel.top);
    }"""), 'QR not fully visible in checkout'

def check_payment_buttons(page):
    footer=page.locator('.checkout-modal .modal__foot')
    assert footer.get_by_role('button').all_inner_texts()==['关闭','核对支付结果','取消原订单']
    assert footer.evaluate("""el=>{
        const [close,check,cancel]=Array.from(el.querySelectorAll('button'),b=>b.getBoundingClientRect());
        const box=el.getBoundingClientRect();
        return Math.abs(check.top-cancel.top)<1 && close.right<check.left
            && cancel.left>check.right && cancel.left-check.right<=12
            && box.right-cancel.right<=32 && cancel.right<=innerWidth;
    }"""), 'payment buttons not grouped on the right'

def check_document(article, source):
    article.locator('h1').wait_for()
    expected = re.sub(r'(?m)^(?:#{1,3} |[| :\-]+$)', '', source)
    expected = expected.replace('**','').replace('|','').replace('<','').replace('>','')
    visible = article.locator('h1,h2,h3,p,th,td').all_inner_texts()
    assert ''.join(''.join(visible).split()) == ''.join(expected.split()), 'incomplete agreement'
    assert article.locator('strong').count() == source.count('**') // 2, 'incorrect emphasis'
    assert article.locator('a[href^="mailto:"]').count() == source.count('@'), 'missing email link'
    assert article.evaluate('el => el.scrollWidth <= el.clientWidth + 1'), 'agreement overflow'

def check_overview_points(page):
    overview='https://local.test/accounts?tab=workspace'
    page.goto(overview)
    for entry in ('17,820','查看用量'):
        link=page.locator('.overview-metrics a').filter(has_text=entry)
        link.wait_for()
        page.evaluate('window.scrollTo(0, 160)')
        link.click()
        page.wait_for_url('https://local.test/subscription#subscription-points')
        page.locator('.acct-menu [aria-current="page"]').filter(has_text='订阅与积分').wait_for()
        page.locator('.billing-tabs [aria-current="page"]').filter(has_text='积分明细').wait_for()
        page.locator('.usage-records .task-name').wait_for()
        page.wait_for_function('window.scrollY === 0')
        if entry=='17,820':
            page.go_back()
            page.wait_for_url(overview)

def run(browser,n,cancel_after_issue=False):
    case=f'{n}-cancel' if cancel_after_issue else n
    mobile=n in (26,27,39,45,57,83,88)
    viewport=dict(width=390,height=844) if mobile else dict(width=1600,height=1100)
    if n==22:viewport=dict(width=1016,height=680)
    page=browser.new_page(viewport=viewport,timezone_id="Asia/Shanghai",locale="zh-CN",service_workers='block')
    page.set_default_timeout(5000)
    errors=[]
    calls=[]
    mode={}
    def route(r):
        parsed=urlparse(r.request.url)
        if r.request.url==mode.get('frame'):
            mode['loads']=mode.get('loads',0)+1
            if not r.request.frame.parent_frame:errors.append('unexpected top-level QR')
            r.fulfill(content_type='text/html',body=QR_PAGE)
            return
        if r.request.url in (GATEWAY,mode.get('full')):
            r.fulfill(content_type='text/html',body='<title>offline cashier</title>')
            return
        if parsed.hostname!='local.test':
            r.abort()
            return
        p=parsed.path
        if '/api/' in p:
            calls.append(p)
            if n in (92,93,95) and p.endswith('/orders/original/close'):
                mode['cancelling']=True
                if n==93:mode['held_close']=r  # Hold until the cashier times out.
                else:r.abort('failed')
                return
            if p.endswith('/prepare') and r.request.post_data_json.get('version')!=rules['version']+':'+digest:
                errors.append('incorrect checkout agreement version')
            if n==51 and p.endswith('/orders/original/check-payment'):
                r.fulfill(json={'code':1610,'message':'暂时无法核对支付宝订单'})
                return
            if n==48 and p.endswith('/orders/original/close'):
                mode['uncertain']=True
                r.fulfill(json={'code':1610,'message':'渠道尚未确认取消结果，请稍后核对原订单'})
                return
            if p.endswith('/contracts/quotes'):mode['quote']=r.request.post_data_json
            if p.endswith('/checkout'):mode['checkout']=r.request.post_data_json
            result=fixture(p,r.request,n,mode)
            r.fulfill(json={'code':0,'data':result})
        elif (DIST/p.lstrip('/')).is_file():
            asset=(DIST/p.lstrip('/')).resolve()
            if not asset.is_relative_to(DIST):return r.abort()
            r.fulfill(path=asset)
        else:r.fulfill(path=DIST/'index.html')
    page.context.route('**/*',route)
    page.add_init_script("localStorage.setItem('lynx.token','fixture');")
    page.on('pageerror',lambda e:errors.append(str(e)[:90]))
    product={5:'P1',6:'P2',7:'P2',8:'P3',9:'P0',22:'P3',35:'P2',36:'P2',37:'P2',49:'P2',75:'P2',76:'P3'}
    if n in (79,80,81,82,83):product[n]='P2'
    def click(t):page.get_by_text(t,exact=True).first.click()
    try:
        if n in (5,26):
            footer = page.get_by_role('navigation', name='页脚导航')
            for path, label, name in [('/', '用户服务协议', 'terms'), ('/subscription', '用户服务协议', 'terms'),
                                      ('/', '隐私政策', 'privacy'), ('/subscription', '服务指南', 'guide')]:
                page.goto('https://local.test'+path)
                footer.get_by_role('link', name=label, exact=True).click()
                page.wait_for_url('https://local.test/legal/'+name)
                check_document(page.locator('.legal-document'), Path(f'src/pages/legal/{name}.md').read_text(encoding='utf-8'))
        params='?plan='+product[n] if n in (36,37,49) else '?source=test'
        if n in (87,88):
            check_overview_points(page)
        else:
            page.goto('https://local.test/subscription'+params+'&term='+('YEAR' if n in (2,4,7,29,31) else 'MONTH'))
        page.locator('.billing-tabs').wait_for()
        page.wait_for_timeout(270)
        defaults={23:'P0',28:'P2',29:'P2',30:'P1',31:'P3',66:'P2',68:'P2',69:'P2',70:'P2'}
        if n in defaults:check_selected_plan(page,defaults[n])
        if n in product and n not in (36,37,49):
            page.locator('[data-plan='+product[n]+'] button').click()
        if n==23:page.locator('#subscription-recharge').get_by_role('button',name='增购积分',exact=True).click()
        if n in (38,39,40,41,42,43):check_selection(page,n,calls)
        if n==54:
            page.locator('.finance-entry button').click()
            page.locator('.subscription-bills__table').get_by_text('申请开票').click()
            page.get_by_text('关联订单：order').wait_for()
            assert not any(p.endswith('/applications') for p in calls)
        if n in (55,57):
            page.locator('.billing-tabs').get_by_text('积分明细',exact=True).click()
            page.locator('.usage-records .task-name').wait_for()
            assert page.url.endswith('#subscription-points')
            if n==55:
                page.locator('.usage-records .link-act').get_by_text('积分详情',exact=True).click()
                page.get_by_text('0 / 200 积分').wait_for()
        if n==56:
            click('账单与发票')
            click('发票管理')
            app=page.locator('.applications')
            app.get_by_text('历史测试抬头').wait_for()
            app.locator('select').select_option('ISSUED')
            app.locator('input[type=search]').fill('历史测试')
            with page.expect_request(lambda req:'/invoices/applications?' in req.url) as filtered:
                app.get_by_text('查询',exact=True).click()
            assert 'status=ISSUED' in filtered.value.url and 'search=' in filtered.value.url
            app.get_by_text('历史测试抬头').wait_for()
            with page.expect_request(lambda req:'/invoices/applications?' in req.url) as reset:
                app.get_by_text('重置',exact=True).click()
            assert 'status=' not in reset.value.url and 'search=' not in reset.value.url
        if n==90:
            page.locator('.subscription-selectors').get_by_text('包年',exact=True).click()
            click('选择专业版')
            facts=page.locator('.cashier-facts').inner_text()
            assert all(t in facts for t in ('续费折抵','¥1,999.00','合计折抵','8,000 积分','2030-02-01','2030-02-20','首月另发'))
            assert '原有积分有效期不变' not in facts and not page.locator('.points-confirm').count()
            assert '不再单独生效' in page.locator('.cashier-notice').inner_text()
            assert page.locator('.cashier-amount').inner_text()=='¥18,390.80'
            assert not any(p.endswith(('/checkout','/prepare')) for p in calls)
        if n==89:
            click('选择入门版')
            items=page.locator('.retention-picker input[type=checkbox]')
            items.first.wait_for(state='attached')
            assert page.get_by_text('核对保留名单并报价').is_disabled()
            for i in range(5):page.locator('.retention-picker label').nth(i).click()
            assert items.nth(5).is_disabled()
            click('核对保留名单并报价')
            facts=page.locator('.cashier-facts').inner_text()
            assert all(t in facts for t in ('19 个整月','¥710.65','56,852 积分','123.25 积分','预计新到期时间'))
            assert '有效期将缩短' in page.locator('.points-confirm').inner_text()
            assert page.locator('.terms-confirm input').is_disabled()
            page.locator('.points-confirm input').check()
            page.locator('.terms-confirm input').check()
            assert mode['quote']['retention']['accounts']==['0','1','2','3','4']
            assert not any(p.endswith(('/checkout','/prepare')) for p in calls)
            click('确认抵扣并生效')
            page.get_by_text('抵扣成功').wait_for()
            assert mode['checkout']['confirmedPointsExpiryMs']==1897779600000
            assert sum(p.endswith('/prepare') for p in calls)==1
            assert page.locator('.cashier-code').count()==0
        if n==59:
            click('选择入门版')
            page.get_by_text('选择保留的千川账户').wait_for()
            page.get_by_text('保留店铺').wait_for()
            click('核对保留名单并报价')
            page.get_by_text('确认套餐变更').wait_for()
            assert mode['quote']['retention']['accounts']==['a']
            assert page.locator('.cashier-amount').inner_text()=='¥899.00'
        if n in (60,72):
            click('包年')
            click('选择高阶版')
            page.locator('.cashier-agreement').wait_for()
            assert mode['quote']['term']=='YEAR'
            assert mode['quote']['planCode']=='P3'
            assert page.locator('.cashier-amount').inner_text()=='¥61,189.80'
        if n==61:
            assert page.locator('[data-plan]').evaluate_all('(els)=>els.map(el=>el.dataset.plan)')==['P0','P1','P2','P3']
            assert 'quote' not in mode
        if n in (62,69):
            click('管理订阅')
            click('取消后续订阅')
            if n==69:assert page.get_by_role('button',name='确认到期取消').is_enabled()
            else:assert not page.get_by_role('button',name='确认到期取消').count()
        if n==63:
            click('积分明细')
            click('暂占是什么？')
            with page.expect_request(lambda r:'/points/tasks?' in r.url) as running:
                click('查看相关记录')
            assert 'status=RUNNING' in running.value.url
        if n in (64,65):
            click('账单与发票')
            selector=page.locator('#payment-bill-filters select').first
            for project in ('PURCHASE','RENEWAL'):
                selector.select_option(project)
                with page.expect_request(lambda r:'/bills/history?' in r.url) as filtered:
                    click('查询')
                assert 'project='+project in filtered.value.url
            click('查看原因并重试' if n==64 else '查看进度')
            page.get_by_text('关联订单：order').wait_for()
        if n in (1,66):
            actions=page.locator('.subscription-overview__actions')
            topup=actions.get_by_role('button',name='增购积分',exact=True)
            colors='el=>[getComputedStyle(el).backgroundColor,getComputedStyle(el).color]'
            primary=actions.get_by_role('link').evaluate(colors)
            assert topup.evaluate(colors)==primary
            assert page.locator('#subscription-recharge').get_by_role('button',name='增购积分',exact=True).evaluate(colors)==primary
            if n==66:topup.click()
        if n==67:
            click('按需增购')
            page.locator('.options .el-radio').first.wait_for()
        if n==68:
            click('查看续订方案')
            page.locator('#subscription-plans').wait_for()
        if n==70:
            assert page.locator('.subscription-plan__action').all_inner_texts()==['购买7天体验','选择入门版','选择专业版','选择高阶版']
            page.set_viewport_size(dict(width=1920,height=1080))
            page.screenshot(path=OUT/'legacy-overview.png',animations='disabled')
            page.locator('#subscription-plans').screenshot(path=OUT/'legacy-plans.png',animations='disabled')
        if n==71:
            click('选择专业版')
            page.locator('.cashier-agreement').wait_for()
            assert mode['quote']['planCode']=='P2'
            assert page.locator('.cashier-plan h3').inner_text()=='专业版'
        if 59<=n<=72:
            assert not any(p.endswith(('/checkout','/prepare','/points/orders','/cancellation')) for p in calls)
        if n==58:
            for cycle in ('包月','包年'):
                page.locator('.subscription-selectors').get_by_text(cycle,exact=True).click()
                for width in (1920,1600,1440,1366,1280,1152,1024,768,390,360):
                    page.set_viewport_size(dict(width=width,height=900))
                    check_selected_plan(page,'P2')
                    assert page.locator('body').evaluate('el=>el.scrollWidth<=innerWidth+1'),width
                    if width>=1280:
                        ys=page.locator('.subscription-plan__action').evaluate_all('(els)=>els.map(e=>e.getBoundingClientRect().top)')
                        assert max(ys)-min(ys)<2,(width,cycle,ys)
            page.set_viewport_size(dict(width=1600,height=1050))
        if n==49:
            page.locator('.cashier-agreement input').check()
            page.locator('.cashier-alipay a').wait_for()
            click('取消原订单')
            page.get_by_text('取消后可重新下单',exact=False).wait_for()
            page.get_by_role('button',name='确认取消',exact=True).wait_for()
            assert not page.locator('.cashier-alipay a').count()
            page.get_by_text('订单已关闭').wait_for()
            assert not any(p.endswith('/close') for p in calls)
            assert mode['prepare']==[False]
        if n==94:
            page.locator('.account-pending-order').get_by_text('取消订单').click()
            click('返回付款')
            page.locator('.cashier-agreement input:enabled').wait_for()
            assert mode['saved']==1 and mode['checked']==1
            assert not any(p.endswith(('/prepare','/close','/checkout')) for p in calls)
        if n==53:
            page.locator('.account-pending-order').get_by_text('取消订单').click()
            page.get_by_role('button',name='确认取消',exact=True).wait_for()
            page.get_by_text('¥4,999.00',exact=True).wait_for()
            assert not page.get_by_text('核对支付结果',exact=True).count()
            assert not any(p.endswith(('/close','/prepare')) for p in calls)
        if n in (84,85):
            page.locator('.billing-tabs').get_by_text('积分明细').click()
            page.locator('.subscription-page-links').get_by_role('button',name='增购积分',exact=True).click()
            consent=page.locator('.cashier-agreement input')
            consent.wait_for()
            page.locator('.modal__box').evaluate('el=>Promise.all(el.getAnimations().map(a=>a.finished))')
            # Check the layout throughout expiry, not just after it has settled.
            seen=consent.evaluate("""input=>new Promise(resolve=>{
                const start=performance.now(), positions=new Set(), visibility=[];
                function sample(){
                    positions.add(Math.round(input.getBoundingClientRect().top));
                    const visible=!!document.querySelector('.cashier-expiry small');
                    if(visible!==visibility.at(-1))visibility.push(visible);
                    if(performance.now()-start<1900)requestAnimationFrame(sample);
                    else resolve({positions:[...positions],visibility});
                }
                sample();
            })""")
            assert len(seen['positions'])==1,seen
            assert seen['visibility']==([False] if n==84 else [True,False]),seen
            assert sum(p.endswith('/check-payment') for p in calls)==(1 if n==84 else 2),calls
            assert not any(p.endswith(('/prepare','/checkout','/points/orders','/close')) for p in calls)
            assert consent.is_enabled() and not consent.is_checked()
            assert page.get_by_role('button',name='取消原订单',exact=True).is_enabled()
            if n==84:
                click('《付费服务协议》')
                assert page.locator('.legacy-appendix').text_content()==prior_rules['points']
                page.locator('.el-dialog__headerbtn').click()
                assert not consent.is_checked()
        if n in (50,51,52,95):
            if n==52:
                page.locator('.billing-tabs').get_by_text('积分明细').click()
                page.locator('.subscription-page-links').get_by_role('button',name='增购积分',exact=True).click()
                click('取消原订单')
            else:
                page.locator('.account-pending-order').get_by_text('取消订单').click()
            click('确认取消')
            if n in (50,95):
                page.get_by_text('取消结果待确认' if n==95 else '取消处理中',exact=True).wait_for()
                page.locator('.modal__foot').get_by_text('关闭',exact=True).click()
                if n==95:page.locator('.account-pending-order').get_by_text('查看取消进度').wait_for()
                page.locator('.account-pending-order').wait_for(state='hidden',timeout=3000)
                assert any(p.endswith('/bills/orders/original') for p in calls)
                assert not any(p.endswith('/check-payment') for p in calls)
            if n==52:assert any(p.endswith('/points/orders/existing/close') for p in calls)
            assert sum(p.endswith('/close') for p in calls)==1
            assert not any(p.endswith(('/prepare','/checkout','/points/orders')) for p in calls)
        if n==86:
            pending=page.locator('.account-pending-order')
            assert '已停售' in pending.inner_text()
            assert not pending.get_by_text('继续支付',exact=True).count()
        if n in (44,45,46,47,48,86,91,92,93):
            page.locator('.account-pending-order').get_by_text('取消订单').click()
            if n==86:
                page.get_by_role('button',name='确认取消',exact=True).wait_for()
                assert not page.locator('.cashier-agreement, .cashier-code iframe').count()
                assert not page.get_by_text('返回付款',exact=True).count()
            if n in (45,91,92,93):
                click('确认取消')
                page.get_by_text('取消结果待确认' if n in (92,93) else '取消处理中',exact=True).wait_for()
                if n==93:mode.pop('held_close').abort('timedout')
                assert page.locator('.modal__foot').get_by_text('关闭',exact=True).is_enabled()
                assert not page.get_by_text('返回付款',exact=True).count()
                assert not page.get_by_text('确认取消',exact=True).count()
                if n not in (92,93):
                    assert not page.get_by_text('继续支付',exact=True).count()
                    page.locator('.account-pending-order').get_by_text('查看取消进度').wait_for()
            elif n!=46:
                click('确认取消')
                if n==48:
                    page.locator('.cashier-error').wait_for()
                    assert not page.get_by_text('确认取消',exact=True).count()
                    click('核对支付结果')
            if n in (44,86,92,93):page.locator('.cashier').wait_for(state='hidden')
            page.get_by_text(EXPECTED[n],exact=False).last.wait_for()
            assert sum(p.endswith('/close') for p in calls)==(0 if n==46 else 1)
            assert mode['saved']>=1
            assert sum(p.endswith('/check-payment') for p in calls)==(1 if n==48 else 0)
            assert not any(p.endswith(('/prepare','/checkout','/points/orders')) for p in calls)
            page.locator('.account-pending-order').wait_for(state='hidden')
            assert not page.locator('.cashier-error').count()
            assert not page.get_by_text('确认取消',exact=True).count()
        if n in (10,11,12,13,14,15,16,20,21,26,32,34,73,74,77,78):
            page.locator('.billing-tabs').get_by_text('积分明细').click()
            if n in (10,11,12,20,21,26,34,73,77,78):
                page.locator('.subscription-page-links').get_by_role('button',name='增购积分',exact=True).click()
                page.locator('.pack-options .is-checked').first.wait_for(state='attached')
                assert '28,800' in page.locator('.pack-options .el-radio.is-checked').inner_text()
                if n==10:
                    page.locator('.options .el-radio').first.click()
                    page.locator('.cashier-amount').get_by_text('¥120.00').wait_for()
                    page.locator('.options .el-radio').nth(1).click()
                if n==12:page.locator('.options .el-radio').nth(2).click()
            if n==16:click('暂占是什么？')
            if n in (15,74):click('20 秒商品视频')
            if n==32:
                click('设置预算')
                dialog=page.get_by_role('dialog',name='确认自动扣分预算')
                dialog.get_by_text('可用积分大于 0 时即可发起任务，不预扣、不冻结积分',exact=False).wait_for()
                consent=dialog.get_by_role('checkbox',name='我同意按实际用量自动扣分，欠分由后续充值抵扣')
                confirm=dialog.get_by_role('button',name='确认授权')
                limit=dialog.get_by_role('spinbutton')
                limit.fill('1')
                limit.blur()
                if consent.is_checked() or confirm.is_enabled():errors.append('missing explicit budget consent')
                consent.check()
                if not confirm.is_enabled():errors.append('one-point budget rejected')
                consent.uncheck()
                limit.fill('')
                limit.blur()
        if n in (17,18,19,33):
            click('账单与发票')
            if n==18:click('管理开票资料')
            if n in (19,33):click('发票管理')
            if n==33:page.get_by_role('button',name='查看详情',exact=True).last.click()
        if n in (5,10,26):
            assert page.locator('.cashier-agreement button').all_inner_texts()==['《付费服务协议》','《订阅与退款规则》']
            for key,title in [('service','付费服务协议'),('refund','订阅与退款规则')]:
                click('《'+title+'》')
                dialog=page.get_by_role('dialog',name=title,exact=True)
                dialog.wait_for()
                check_document(dialog.locator('.legal-document'), rules[key])
                assert not dialog.locator('.legacy-appendix').count()
                if key == 'refund':
                    assert dialog.locator('tbody tr').count() == 4
                else:
                    assert dialog.locator('a[href^="https:"]').get_attribute('href') == 'https://qianchuan.jinritemai.com/'
                dialog.locator('.el-dialog__headerbtn').click()
                dialog.wait_for(state='hidden')
            if page.locator('.cashier-agreement input').is_checked():errors.append('implicit consent')
        if n==82:
            page.get_by_text('支付宝暂不可用').wait_for()
            assert not page.locator('.cashier-agreement, .cashier-code').count()
            assert not any(p.endswith(('/prepare','/checkout')) for p in calls)
        if n in (6,7,8,9,11,12,20,21,22,34,35,36,37,73,75,76,77,78,79,80,81,83):
            consent=page.locator('.cashier-agreement input')
            assert not consent.is_checked()
            assert not mode.get('loads') and not any(p.endswith('/prepare') for p in calls)
            consent.click()  # A successful response can unmount the checkbox immediately.
            if n not in (20,21,34,36,37,79,80):
                assert_complete_qr(page)
                if n in (*PAGE_PAY,8,83):check_payment_buttons(page)
                assert mode['prepare']==[False] and mode['loads']==1
                assert not page.get_by_role('button',name='显示付款码',exact=True).count()
        if n in (79,80):
            page.locator('.cashier-alipay a').wait_for()
            assert page.locator('.cashier-alipay a').get_attribute('href')==mode['full']
            assert not mode.get('loads') and not page.locator('.cashier-code iframe').count()
        if n in (81,83):
            if n==81:
                page.get_by_text('支付成功',exact=True).wait_for()
                assert not page.locator('.cashier-code, .cashier-alipay').count()
            else:
                assert page.locator('.alipay-frame').evaluate('el=>el.scrollWidth<=el.clientWidth && el.getBoundingClientRect().right<=innerWidth')
            assert mode['loads']==1 and mode['prepare']==[False]
        if n in (73,78):
            page.locator('.cashier-code iframe').wait_for()
            page.get_by_text('付款码已过期',exact=True).wait_for()
            assert not page.locator('.cashier-code, .cashier-alipay a').count()
            assert mode['prepare']==[False]
            if n==78:
                click('重新获取付款码')
                page.locator('.cashier-code iframe').wait_for()
                assert_complete_qr(page)
                assert mode['prepare']==[False,False]
                assert page.locator('.cashier-code [role=timer] b').inner_text().startswith('04:')
            assert sum(p.endswith('/points/orders') for p in calls)==1
        if n==25:
            click('管理订阅')
            assert '按实付分摊退款' in page.locator('.subscription-current-details').inner_text()
        if n==1:
            benefits = page.locator('#subscription-benefits').inner_text()
            assert '7,500 / 7天' in benefits
            assert not any(label in benefits for label in ('约3条','约150张','约30套','纯输出'))
            assert page.locator('.subscription-faq b').count()==4
            assert '付款记录、退款进度及开票申请' in page.locator('.finance-entry').inner_text()
        if n in (13,14):
            assert page.locator('.usage-records th').count()==5
            assert page.locator('.usage-records').get_by_text('积分详情',exact=True).count()
        if n==17:
            page.locator('.subscription-bills__table').get_by_text('申请开票').wait_for()
            assert page.locator('.subscription-bills__table th').count()==7
        if n==19:
            page.locator('.applications').get_by_text('历史测试抬头').wait_for()
            assert page.locator('.applications').get_by_text('下载发票').count()
        if n==26:
            page.get_by_text('购买 28,800 积分').wait_for()
            assert '¥360.00' in page.locator('.cashier-amount').inner_text()
            assert not page.locator('.cashier-agreement input').is_checked()
            assert page.locator('.cashier').evaluate('el=>el.scrollWidth<=el.clientWidth+1')
            page.get_by_role('button',name='核对付款信息 ↓').click()
            assert page.locator('.cashier-agreement input').evaluate('el=>el===document.activeElement && !el.checked && el.getBoundingClientRect().bottom < innerHeight')
            assert not any(p.endswith(('/checkout','/prepare','/points/orders')) for p in calls)
        if n==24:
            page.get_by_text('积分使用说明').first.click()
            page.locator('.modal__title').filter(has_text='积分使用说明').wait_for()
            assert not any(term in page.locator('body').text_content() for term in ('积分/秒','积分/张','元/积分','纯输出','HappyWan'))
        if n in (27,28,29,30,31):page.locator('#subscription-plans').evaluate('el=>el.scrollIntoView()')
        page.get_by_text(EXPECTED[n]).last.wait_for(state='attached')
        if n==21:
            page.locator('.usage-summary .balance-number').filter(has_text='46,620').wait_for()
        if n in (21,55,57,70):
            assert '积分' not in page.locator('.topbar').inner_text(), 'unexpected points in navigation'
        if n in (5,7,8,9,10,12,15,21,23,24,25,73,74,75,76,77,78):
            dialog=page.locator('.billing-dialog .modal__box')
            expected_width=650 if n in (23,25) else 820 if n in (15,24,74) else 1020
            # The entrance animation scales the box. Test layout width independently of animation frames.
            assert dialog.evaluate('el=>el.offsetWidth')==expected_width,dialog.bounding_box()
            assert dialog.locator('.modal__body').evaluate('el=>el.scrollWidth<=el.clientWidth+1')
            if expected_width==1020:
                assert dialog.locator('.cashier-payment').evaluate('el=>el.offsetWidth')==350
                assert '设计评审' not in dialog.inner_text()
        if n in (10,12,21,26,77):
            assert page.locator('.pack-options .option-points').evaluate_all('els=>els.length===3 && els.every(el=>el.scrollWidth<=el.clientWidth+1)')
        if n in (7,8,9,12,75,76,77):
            assert '剩余' in page.locator('.cashier-code').inner_text()
            assert page.locator('.cashier-agreement input').is_disabled()
            assert '支付宝扫码支付' in page.locator('.cashier-payment').inner_text()
        if n==76:
            assert '立即生效' in page.locator('.cashier-facts').inner_text()
            assert '408,000 积分' in page.locator('.cashier-facts').inner_text()
        if n==7:assert page.locator('.cashier-facts').inner_text().count('¥20,389.80')==2
        if n==8:assert page.locator('.cashier-benefits strong').all_inner_texts()==['20 个','408,000']
        if n==9:assert '体验退款' in page.locator('.cashier-notice').inner_text()
        if n==74:
            assert '预留' not in page.locator('.point-timeline').inner_text()
        if n==15:
            page.get_by_text('0 / 200 积分').wait_for()
            assert '20秒视频' not in page.locator('.dialog-facts.usage').inner_text()
            assert page.locator('.point-timeline li').count()==3
            assert page.locator('.point-breakdown').count()==0
        if n==37:
            page.locator('.cashier-code img').wait_for()
            assert_qr_layout(page)
        if n in (7,8,9,12,75,76,77):page.locator('.cashier-code iframe').wait_for()
        if n in PAGE_PAY:
            timer=page.locator('.cashier-code [role=timer] b')
            assert timer.inner_text().startswith(('15:', '14:'))
            if cancel_after_issue:
                checks=sum(p.endswith('/check-payment') for p in calls)
                click('取消原订单')
                click('确认取消')
                page.locator('.cashier').wait_for(state='hidden')
                assert mode['prepare']==[False]
                assert sum(p.endswith('/check-payment') for p in calls)==checks
                assert not page.get_by_text('取消处理中',exact=True).count()
                assert not page.locator('.account-pending-order, .cashier-alipay').count()
                expected='/points/orders/order/close' if n==11 else '/billing/orders/order/close'
                assert [p.endswith(expected) for p in calls if p.endswith('/close')]==[True]
                if n==11:
                    page.locator('.subscription-page-links').get_by_role('button',name='增购积分',exact=True).click()
                    page.locator('.options .el-radio').first.click()
                else:
                    page.locator('[data-plan='+('P1' if n==6 else product[n])+'] button').click()
                page.locator('.cashier-agreement input').wait_for()
                assert not page.locator('.cashier-agreement input').is_checked()
                assert mode['prepare']==[False]
                if n in (6,11):
                    page.locator('.cashier-agreement input').check()
                    page.locator('.cashier-code iframe').wait_for()
                    assert mode['prepare']==[False,False] and mode['price']==(12000 if n==11 else 79900)
                    assert '/replacement/prepare' in next(p for p in reversed(calls) if p.endswith('/prepare'))
                    assert sum(p.endswith('/orders/order/check-payment') for p in calls)==checks
            else:
                assert len(page.context.pages)==1 and mode['loads']==1
                assert page.locator('.cashier-code iframe').get_attribute('src')==mode['frame']
                assert page.locator('.cashier-code a').get_attribute('href')==mode['full']
                with page.expect_popup() as popup:click('无法扫码？去支付宝付款')
                popup.value.wait_for_url(mode['full'])
                popup.value.close()
                click('核对支付结果')
                assert mode['prepare']==[False]
            expected_orders=2 if cancel_after_issue and n in (6,11) else 1
            if sum(p.endswith(('/checkout','/points/orders')) for p in calls)!=expected_orders:errors.append('unexpected order count')
        if n==36 and page.locator('.cashier-alipay a').count():errors.append('untrusted gateway')
        page.wait_for_timeout(360)
    except Exception as e:errors.append(str(e)[:96])
    content=page.locator('body').inner_text()
    if page.locator('.cashier-payment').count() and '微信' in page.locator('.cashier-payment').inner_text():errors.append('unexpected payment channel')
    expected_text='我已阅读并同意' if cancel_after_issue else EXPECTED[n]
    if expected_text not in content:errors.append('missing '+expected_text)
    if n in (5,10,23) and any(p.endswith(('/checkout','/prepare','/points/orders')) for p in calls):errors.append('premature checkout')
    if n==34 and '积分已到账' in content:errors.append('premature credit')
    if n==23 and page.locator('.cashier, .options .el-radio').count():errors.append('trial topup')
    if n in (20,21,34) and sum(p.endswith('/prepare') for p in calls)!=1:errors.append('invalid prepare count')
    if n in (20,21,34) and sum(p.endswith('/points/orders') for p in calls)!=1:errors.append('invalid order count')
    if any(label in content for label in ('团队协作','团队名称','成员管理','开通独立团队')):errors.append('retired controls')
    if 'NaN' in content or 'undefined' in content:errors.append('invalid text')
    width=page.locator('body').evaluate('(el)=>el.scrollWidth - window.innerWidth')
    if width>1:errors.append('overflow '+str(width))
    (OUT/f'{case}.txt').write_text(content+'\n'+str(calls),encoding='utf-8')
    region=page.locator('#subscription-plans') if 28<=n<=31 or n==42 else page
    if region!=page and not region.count():region=page
    if region==page:page.screenshot(path=OUT/f'{case}.png',full_page=n in (1,2,3,4,13,14,17,19,26,27),animations='disabled')
    else:region.screenshot(path=OUT/f'{case}.png',animations='disabled')
    if errors:FAILED.append(case)
    print(case,errors or 'OK',flush=True)
    page.close()

with sync_playwright() as engine:
    browser=engine.chromium.launch(headless=True,executable_path=os.getenv('BROWSER_EXECUTABLE'))
    for n in (list(map(int,sys.argv[2:])) or sorted(EXPECTED)):
        run(browser,n)
        if n in PAGE_PAY:run(browser,n,cancel_after_issue=True)
    browser.close()
    if FAILED:raise SystemExit('Failed: '+str(FAILED))
