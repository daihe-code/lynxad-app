package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.api.dto.OrderView;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.billing.domain.port.SubscriptionRepository;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import com.lynx.ad.modules.tenant.application.PersonalAccountScope;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static com.lynx.ad.modules.billing.application.ContractCatalog.*;

/** New orders opt in via an immutable catalog quote; carrier payment rows and legacy contracts stay unchanged. */
@Service
public class PlanContractService {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(PlanContractService.class);
    private final JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Autowired private PurchaseOffers offers;
    private final ObjectMapper json;
    private final WorkspaceFoundation workspace;
    private final PersonalAccountScope accountScope;
    private final PointWalletService wallet;
    private final OrderRepository orders;
    private final SubscriptionRepository subscriptions;
    private final ContractRetention retention;
    private final TransactionTemplate tx;

    public PlanContractService(JdbcTemplate jdbc,ObjectMapper json,WorkspaceFoundation workspace,PersonalAccountScope accountScope,PointWalletService wallet,
                               OrderRepository orders,SubscriptionRepository subscriptions,PlatformTransactionManager manager,ContractRetention retention) {
        this.jdbc=jdbc;this.json=json;this.workspace=workspace;this.accountScope=accountScope;this.wallet=wallet;this.orders=orders;this.subscriptions=subscriptions;
        this.retention=retention;
        tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public enum Action { START, UPGRADE, NEXT, SWITCH }
    public record Quote(String id,Sku sku,Term term,Action action,int amountFen,long bonusPoints,
                        Instant startsAt,Instant endsAt,Instant expiresAt,String status,Conversion conversion) {
        public Quote(String id,Sku sku,Term term,Action action,int amountFen,long bonusPoints,
                     Instant startsAt,Instant endsAt,Instant expiresAt,String status) {
            this(id,sku,term,action,amountFen,bonusPoints,startsAt,endsAt,expiresAt,status,null);
        }
    }
    public record ContractView(Sku sku,Term term,Instant startsAt,Instant endsAt,Instant nextGrantAt,
                               int monthsGranted,String status,String id,boolean scheduledChange) {}
    public record State(ContractView current,ContractView next,Quote outstanding,boolean trialEligible,boolean renewalCreditable) {}
    private record QuoteRow(Quote view,String tenant,String source,Integer anchor,boolean monthlyBatches,String teamOwner,String retentionJson) {}
    private record Contract(String id,String tenant,Sku sku,Term term,int annualBps,int anchor,Instant start,Instant end,
                            String status,int granted,Instant nextGrant,long version,int cash,String method,boolean monthlyBatches) {}
    private record Source(Contract contract,Subscription legacy) {
        String key() {
            if(contract!=null)return "contract:"+contract.id+":"+contract.version;
            if(legacy!=null)return "legacy:"+legacy.planCode()+":"+legacy.periodStart().toEpochMilli()+":"
                    +legacy.periodEnd().toEpochMilli()+":"+legacy.paidFenThisPeriod();
            return "NONE";
        }
        Instant end(){return contract!=null?contract.end:legacy==null?null:legacy.periodEnd();}
        int anchorDay(){return contract!=null?contract.anchor:anchor(legacy.periodStart());}
        PlanCode code(){return contract!=null?contract.sku.code():legacy==null?null:legacy.planCode();}
    }

    public Quote quote(TenantId tenant,String code,Term term) {
        var actor=jdbc.queryForObject("SELECT user_id FROM tenant_member WHERE tenant_id=? AND member_role='OWNER' AND status='ACTIVE'",String.class,tenant.value());
        return quoteForOwner(tenant,actor,code,term,null);
    }

    public List<Sku> catalog(TenantId tenant,String owner) {
        requirePersonal(tenant);
        boolean intro=owner!=null&&offers.available(owner,tenant.value(),PurchaseOffers.INTRO,now());
        return items().stream().map(s->intro?s:atPrice(s,s.standardMonthFen())).toList();
    }

    public Quote quoteForOwner(TenantId tenant,String actor,String code,Term term,ContractRetention.Choice keep) {
        Sku requested=require(code);
        if(term==null)throw new BizException(1601,"请选择包月或包年");
        return tx.execute(s->{
            if(!accountScope.lockActiveOwner(actor))throw new BizException(403,"购买人不可用");
            workspace.ensure(tenant.value());
            requirePersonal(tenant);
            if(!accountScope.owns(tenant.value(),actor))throw new BizException(403,"仅所有者可以购买");
            Instant now=now();
            Source source=source(tenant,now);
            boolean switching=source.contract!=null && (source.contract.term!=term||source.contract.sku.code()!=requested.code());
            RenewalCredit renewal=switching?renewalCredit(source.contract,now):null;
            requireNoPaidChangePending(tenant,renewal);
            boolean trial=requested.code()==PlanCode.P0;
            if(trial!=(term==Term.TRIAL))throw new BizException(1601,"体验版仅限一次购买 7 天");
            if(trial&&(source.end()!=null||!offers.available(actor,tenant.value(),PurchaseOffers.TRIAL,now)))
                throw new BizException(1607,"当前主体不可重复购买体验版");
            boolean first=term==Term.MONTH&&(source.end()==null||source.contract!=null&&source.contract.term==Term.TRIAL)
                    &&offers.available(actor,tenant.value(),PurchaseOffers.INTRO,now);
            Sku sku=first?requested:atPrice(requested,requested.standardMonthFen());
            String retained=null;
            if(isDowngrade(source,sku)) {
                retained=retention.validateSwitch(tenant.value(),sku,keep);
            } else {
                if(keep!=null)throw new BizException(409,"仅降级需要选择保留的账户");
                requireCapacity(tenant.value(),sku);
            }
            Instant start=null,end=null,expires=now.plus(PaymentCommandService.PAYMENT_WINDOW).truncatedTo(ChronoUnit.SECONDS);
            int amount=term==Term.YEAR?sku.yearFen():sku.monthFen();
            long bonus=0;
            Integer day=null;
            Action action=Action.START;
            Conversion conversion=null;
            if(source.end()!=null) {
                Contract active=source.contract;
                if(switching) {
                    action=Action.SWITCH;
                    int started=fullMonths(active.start,active.anchor,now)+1;
                    expires=earlier(expires,earlier(active.end,monthBoundary(active.start,active.anchor,started)));
                    conversion=conversion(active,sku,term,now,renewal);
                    conversion=conversion.withPoints(new SwitchPoints(monthBoundary(now,anchor(now),1).toEpochMilli(),
                            wallet.carryBalances(tenant.value(),now),conversion.convertedPoints()));
                    amount=conversion.due();
                } else {
                    action=Action.NEXT;
                    start=source.end();day=active!=null&&!start.equals(monthBoundary(active.start,active.anchor,
                            fullMonths(active.start,active.anchor,start)))?anchor(start):source.anchorDay();
                    end=coverageEnd(start,day,term);
                    expires=earlier(expires,start);
                }
            }
            if(!expires.isAfter(now))throw new BizException(409,"当前周期已变化，请重新报价");
            String id=UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO billing_contract_quote(id,tenant_id,action,sku_json,term,amount_fen,bonus_points,
                      source_fingerprint,coverage_start,coverage_end,anchor_day,status,created_at,expires_at,monthly_point_batches,retention_json)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,'QUOTE',?,?,TRUE,?)
                    """,id,tenant.value(),action.name(),encode(sku),term.name(),amount,bonus,source.key(),ts(start),ts(end),day,ts(now),ts(expires),retained);
            if(conversion!=null)jdbc.update("""
                    INSERT INTO billing_plan_switch(quote_id,tenant_id,source_id,conversion_json) VALUES(?,?,?,?)
                    """,id,tenant.value(),source.contract.id,encode(conversion));
            offers.bind(tenant.value(),actor,id,trial?PurchaseOffers.TRIAL:first?PurchaseOffers.INTRO:null,expires,now);
            return new Quote(id,sku,term,action,amount,bonus,start,end,expires,"QUOTE",conversion);
        });
    }

    private void requirePersonal(TenantId tenant) {
        if(accountScope.isShared(tenant.value()))throw new BizException(403,"仅支持个人账户");
    }

    private void requirePersonalQuote(QuoteRow row,TenantId tenant) {
        if(row.teamOwner!=null||row.view.sku.code().teamPlan())throw new BizException(409,"套餐已停售");
        requirePersonal(tenant);
    }

    public OrderView checkout(TenantId tenant,String id,String acceptedTerms) {
        return checkout(tenant,id,acceptedTerms,null);
    }
    public OrderView checkout(TenantId tenant,String id,String acceptedTerms,String actor) {
        return checkout(tenant,id,acceptedTerms,actor,null);
    }
    public OrderView checkout(TenantId tenant,String id,String acceptedTerms,String actor,Long confirmedPointsExpiryMs) {
        return tx.execute(s->{
            if(!workspace.lockForDispatch(tenant.value()))throw new BizException(403,"工作空间不可用");
            QuoteRow row=quoteRow(tenant.value(),id);
            requirePersonalQuote(row,tenant);
            workspace.ensure(tenant.value());
            Quote q=row.view;
            var existing=orders.findById(tenant,id);
            if(existing.isPresent())return OrderView.from(existing.get());
            if(!VERSION.equals(q.sku.version())||!TERMS_VERSION.equals(q.sku.termsVersion()))
                throw new BizException(409,"套餐版本已更新，请重新报价");
            offers.verify(tenant.value(),id,actor);
            if(!q.sku.termsVersion().equals(acceptedTerms))throw new BizException(400,"请先同意本次报价的订阅协议");
            var change=q.conversion==null?null:q.conversion.points();
            if(change!=null && (change.shortensExpiry()||change.remainderPoints()>0)
                    && !Long.valueOf(change.firstMonthEndMs()).equals(confirmedPointsExpiryMs))
                throw new BizException(409,"请先确认本次积分有效期及余款换分方案");
            var now=now();
            requireValidCheckout(row,tenant,now);
            requireNoPaidChangePending(tenant,q.conversion==null?null:q.conversion.renewal());
            orders.findPendingPay(tenant).ifPresent(o->{throw new BizException(1602,"请先处理原待支付订单");});
            verifyPlannedCapacity(row);
            var from=source(tenant,now).code();
            var order=new BillingOrder(id,tenant,q.sku.code(),from,q.action==Action.UPGRADE?OrderType.UPGRADE:OrderType.FIRST_SUBSCRIBE,
                    OrderStatus.PENDING_PAY,q.term==Term.YEAR?q.sku.yearFen():q.sku.monthFen(),q.amountFen,
                    q.term==Term.YEAR?"包年 · 积分逐月发放":q.term==Term.TRIAL?"体验 7 天":"包月",now,null);
            orders.save(order);
            setStatus(id,"AWAITING_PAYMENT");
            return OrderView.from(order);
        });
    }

    void verifyPaymentOrder(BillingOrder order) {
        if(!order.planCode().contractSku())return;
        var row=quoteRow(order.tenantId().value(),order.id());
        if(order.payableFen()!=row.view.amountFen||!"AWAITING_PAYMENT".equals(row.view.status))
            throw new BizException(1603,"支付单与套餐报价不一致");
        if(VERSION.equals(row.view.sku.version()))offers.verify(order.tenantId().value(),order.id(),null);
        requireValidCheckout(row,order.tenantId(),now());
        verifyPlannedCapacity(row);
    }

    void paymentRecorded(BillingOrder order,boolean afterClose) {
        if(!recordReceipt(order,afterClose))throw new BizException(1603,"套餐报价与支付单不一致");
    }

    boolean recordReceipt(BillingOrder order,boolean afterClose) {
        if(afterClose && order.cancellationRequestedAt()!=null) {
            // The money is real, but this voided quote can never be fulfilled or consume an offer.
            boolean voided=jdbc.update("""
                    UPDATE billing_contract_quote SET status='VOID_REVIEW' WHERE id=? AND tenant_id=? AND status='AWAITING_PAYMENT'
                    """,order.id(),order.tenantId().value())==1;
            if(voided && offers!=null)offers.releaseVoided(order.id());
            return voided;
        }
        if(offers!=null&&!order.planCode().teamPlan())offers.redeem(order.id());
        return jdbc.update("""
                UPDATE billing_contract_quote SET status=? WHERE id=? AND tenant_id=? AND status='AWAITING_PAYMENT'
                """,afterClose||order.planCode().teamPlan()?"REVIEW_REQUIRED":"PAYMENT_RECORDED",order.id(),order.tenantId().value())==1;
    }

    boolean prepareRecovery(BillingOrder order,Instant paid) {
        var tenant=order.tenantId();
        var row=jdbc.query("SELECT * FROM billing_contract_quote WHERE id=? AND tenant_id=?",this::mapQuote,
                order.id(),tenant.value()).stream().findFirst().orElse(null);
        if(row==null||!List.of("PAYMENT_RECORDED","REVIEW_REQUIRED","BLOCKED_CAPACITY").contains(row.view.status))return false;
        var q=row.view;
        if(q.amountFen!=order.payableFen()||!paid.isBefore(q.expiresAt))return false;
        if(row.teamOwner!=null||q.sku.code().teamPlan()||accountScope.isShared(tenant.value()))return false;
        if(!row.source.equals(source(tenant,paid).key()))return false;
        if("BLOCKED_CAPACITY".equals(q.status))return fits(tenant.value(),q.sku);
        if(count("SELECT COUNT(*) FROM billing_contract WHERE id=?",q.id)>0)return false;
        if(q.action==Action.UPGRADE&&(!row.source.equals(source(tenant,now()).key())||!fits(tenant.value(),q.sku)))return false;
        if(q.action==Action.START&&source(tenant,now()).end()!=null)return false;
        if(q.action==Action.NEXT&&!now().isBefore(q.endsAt))return false;
        setStatus(q.id,"PAYMENT_RECORDED");
        return true;
    }

    void holdRecovery(TenantId tenant,String id) {
        jdbc.update("""
                UPDATE billing_contract_quote SET status='REVIEW_REQUIRED' WHERE id=? AND tenant_id=? AND status='PAYMENT_RECORDED'
                """,id,tenant.value());
    }

    boolean lockUnfulfilledRefund(TenantId tenant,String id) {
        if(count("SELECT COUNT(*) FROM billing_contract_quote WHERE id=? AND tenant_id=? AND fulfilled_team_id IS NOT NULL",
                id,tenant.value())>0)return false;
        if(count("""
                SELECT COUNT(*) FROM billing_contract WHERE tenant_id=? AND id=?
                  AND (months_granted>0 OR status NOT IN ('SCHEDULED','BLOCKED_CAPACITY','REVIEW_REQUIRED'))
                """,tenant.value(),id)>0)return false;
        if(jdbc.update("""
                UPDATE billing_contract_quote SET status=CASE WHEN status='VOID_REVIEW' THEN 'VOID_REFUND' ELSE 'REFUND_LOCKED' END
                  WHERE id=? AND tenant_id=? AND status IN ('PAYMENT_RECORDED','REVIEW_REQUIRED','BLOCKED_CAPACITY','VOID_REVIEW')
                """,id,tenant.value())!=1)return false;
        jdbc.update("""
                UPDATE billing_contract SET status='REFUND_LOCKED',next_grant_at=NULL WHERE id=? AND tenant_id=?
                  AND status IN ('SCHEDULED','BLOCKED_CAPACITY','REVIEW_REQUIRED')
                """,id,tenant.value());
        return true;
    }

    void markRefunded(TenantId tenant,String id) {
        jdbc.update("UPDATE billing_contract_quote SET status='REFUNDED' WHERE id=? AND tenant_id=? AND status IN ('REFUND_LOCKED','VOID_REFUND')",id,tenant.value());
        jdbc.update("UPDATE billing_contract SET status='REFUNDED' WHERE id=? AND tenant_id=? AND status='REFUND_LOCKED'",id,tenant.value());
    }

    public State state(TenantId tenant,boolean includeOrder) {
        return state(tenant,includeOrder,null);
    }
    public State state(TenantId tenant,boolean includeOrder,String actor) {
        Instant asOf=now();
        var current=contractAt(tenant.value(),asOf);
        var next=jdbc.query("""
                SELECT * FROM billing_contract WHERE tenant_id=? AND status IN ('SCHEDULED','BLOCKED_CAPACITY') ORDER BY starts_at LIMIT 1
                """,this::mapContract,tenant.value()).stream().findFirst().orElse(null);
        var outstanding=includeOrder?jdbc.query("""
                SELECT q.* FROM billing_contract_quote q JOIN billing_order o ON o.id=q.id
                WHERE q.tenant_id=? AND o.status='PAID' AND q.status IN ('PAYMENT_RECORDED','REVIEW_REQUIRED','BLOCKED_CAPACITY','REFUND_LOCKED','CANCEL_REQUESTED')
                ORDER BY q.created_at DESC LIMIT 1
                """,this::mapQuote,tenant.value()).stream().findFirst().map(QuoteRow::view).orElse(null):null;
        return new State(view(current),view(next),outstanding,
                includeOrder&&actor!=null&&current==null&&next==null&&!accountScope.isShared(tenant.value())
                    &&offers.available(actor,tenant.value(),PurchaseOffers.TRIAL,asOf),
                includeOrder&&current!=null&&next!=null&&outstanding==null&&renewalCredit(current,asOf)!=null);
    }

    public Quote orderStatus(TenantId tenant,String id) {
        return jdbc.query("""
                SELECT q.* FROM billing_contract_quote q JOIN billing_order o ON o.id=q.id WHERE q.tenant_id=? AND q.id=?
                """,this::mapQuote,tenant.value(),id).stream().findFirst().map(QuoteRow::view).orElse(null);
    }

    String entitlementTenant(String purchaseTenant,String orderId) {
        return jdbc.queryForList("""
                SELECT fulfilled_team_id FROM billing_contract_quote WHERE id=? AND tenant_id=? AND fulfilled_team_id IS NOT NULL
                """,String.class,orderId,purchaseTenant).stream().findFirst().orElse(purchaseTenant);
    }

    public Sku activeSku(TenantId tenant) {
        var c=contractAt(tenant.value(),now());
        return c==null||!"ACTIVE".equals(c.status)?null:withAccountCapacity(c.sku);
    }

    public boolean hasOpenContract(String tenant) {
        return count("SELECT COUNT(*) FROM billing_contract WHERE tenant_id=? AND status IN ('ACTIVE','SCHEDULED','BLOCKED_CAPACITY') AND ends_at>?",
                tenant,ts(now()))>0||count("SELECT COUNT(*) FROM billing_contract_quote WHERE tenant_id=? AND status IN ('PAYMENT_RECORDED','CANCEL_REQUESTED')",tenant)>0;
    }

    public void refresh(TenantId tenant) {
        var asOf=now();
        // A delayed payment for a retired offer still needs an auditable receipt, never a new workspace.
        jdbc.update("""
                UPDATE billing_contract_quote SET status='REVIEW_REQUIRED' WHERE tenant_id=? AND status='PAYMENT_RECORDED'
                    AND new_team_owner_id IS NOT NULL
                """,tenant.value());
        fulfill(tenant,asOf);
    }

    @Scheduled(fixedDelayString="${lynx.ad.billing.contract-poll-ms:15000}")
    public void tick() {
        Instant asOf=now();
        var due=jdbc.queryForList("""
                SELECT t.id FROM sys_tenant t WHERE t.status='ACTIVE'
                  AND (EXISTS (SELECT 1 FROM billing_contract_quote q WHERE q.tenant_id=t.id AND q.status='PAYMENT_RECORDED')
                    OR EXISTS (SELECT 1 FROM billing_contract c WHERE c.tenant_id=t.id
                      AND ((c.status IN ('SCHEDULED','BLOCKED_CAPACITY') AND c.starts_at<=?)
                        OR (c.status='ACTIVE' AND (c.next_grant_at<=? OR c.ends_at<=?)))))
                ORDER BY CASE WHEN EXISTS (SELECT 1 FROM billing_contract c WHERE c.tenant_id=t.id AND c.status='BLOCKED_CAPACITY')
                    THEN 1 ELSE 0 END,t.id LIMIT 100
                """,String.class,ts(asOf),ts(asOf),ts(asOf));
        for(String tenant:due)try{refresh(new TenantId(tenant));}
        catch(RuntimeException e){LOG.warn("Contract fulfillment will retry for workspace {} ({})",tenant,e.getClass().getSimpleName());}
    }

    @Scheduled(fixedDelayString="${lynx.ad.billing.point-expiry-poll-ms:60000}")
    public void expireDuePoints() {
        var due=jdbc.queryForList("""
                SELECT b.tenant_id FROM point_batch b JOIN sys_tenant t ON t.id=b.tenant_id
                WHERE b.expires_at<=? AND b.available>0 AND t.status IN ('ACTIVE','TERMINATING','TERMINATED')
                GROUP BY b.tenant_id ORDER BY MIN(b.expires_at),b.tenant_id LIMIT 200
                """,String.class,ts(now()));
        for(String tenant:due)try{wallet.expire(tenant);}
        catch(RuntimeException e){LOG.warn("Point expiry will retry for workspace {} ({})",tenant,e.getClass().getSimpleName());}
    }

    // All payment processing, grant callbacks, expiry and custom-time integration fixtures share this lock.
    void fulfill(TenantId tenant,Instant asOf) {
        tx.executeWithoutResult(txStatus->{
            if(!workspace.lockForDispatch(tenant.value()))return;
            for(QuoteRow q:jdbc.query("""
                    SELECT q.* FROM billing_contract_quote q JOIN billing_order o ON o.id=q.id
                    WHERE q.tenant_id=? AND q.status='PAYMENT_RECORDED' AND o.status='PAID' AND q.new_team_owner_id IS NULL
                    ORDER BY o.paid_at,q.id
                    """,this::mapQuote,tenant.value()))applyPaid(q,tenant,asOf);
            for(Contract ending:contracts(tenant.value(),"ACTIVE","ends_at<=?",asOf)) {
                grantThrough(ending,ending.end.minusMillis(1),asOf);
                if(ending.monthlyBatches)wallet.expire(tenant.value(),asOf);
                jdbc.update("UPDATE billing_contract SET status='ENDED',next_grant_at=NULL WHERE id=?",ending.id);
            }
            for(Contract queued:contracts(tenant.value(),"SCHEDULED','BLOCKED_CAPACITY","starts_at<=?",asOf))activate(queued,tenant,asOf);
            for(Contract active:contracts(tenant.value(),"ACTIVE","starts_at<=?",asOf))if(asOf.isBefore(active.end))grantThrough(active,asOf,asOf);
        });
    }

    private void applyPaid(QuoteRow row,TenantId tenant,Instant asOf) {
        Quote q=row.view;
        if(q.sku.code().teamPlan()||accountScope.isShared(tenant.value())) {
            setStatus(q.id,"REVIEW_REQUIRED");return;
        }
        BillingOrder order=orders.findById(tenant,q.id).orElseThrow();
        Instant paid=order.paidAt();
        if(paid==null||!paid.isBefore(q.expiresAt)||!source(tenant,paid).key().equals(row.source)||q.amountFen!=order.payableFen()){
            setStatus(q.id,"REVIEW_REQUIRED");return;
        }
        String channel=q.action==Action.SWITCH&&q.amountFen==0?"CREDIT":jdbc.query("""
                SELECT channel FROM billing_payment_receipt WHERE tenant_id=? AND primary_order_id=?
                """,(r,i)->r.getString(1),tenant.value(),q.id).stream().findFirst().orElseGet(()->jdbc.query("""
                SELECT channel FROM billing_payment WHERE tenant_id=? AND order_id=? AND status='SUCCEEDED'
                ORDER BY completed_at DESC,id LIMIT 1
                """,(r,i)->r.getString(1),tenant.value(),q.id).stream().findFirst().orElseThrow());
        if(q.action==Action.SWITCH) {
            var active=source(tenant,paid).contract;
            var change=q.conversion.points();
            var firstEnd=monthBoundary(asOf,anchor(asOf),1);
            if(active==null||!"ACTIVE".equals(active.status)||!asOf.isBefore(active.end)
                    ||active.granted>fullMonths(active.start,active.anchor,paid)+1
                    ||!validSwitch(row,active,paid)
                    ||change!=null && !confirmedDeadlines(tenant.value(),change,asOf,firstEnd)) {
                setStatus(q.id,"REVIEW_REQUIRED");return;
            }
            // Settle earned batches through the paid instant. Never claw them back or
            // grant an unstarted month that was converted to the replacement plan.
            grantThrough(active,paid,asOf);
            if(q.conversion.renewal()!=null)consumeRenewal(row.tenant,q.conversion.renewal(),asOf);
            if(row.retentionJson!=null)retention.applySwitch(tenant.value(),q.sku,row.retentionJson);
            requireCapacity(tenant.value(),q.sku);
            if(jdbc.update("""
                    UPDATE billing_contract SET status='REPLACED',version=version+1,next_grant_at=NULL
                    WHERE id=? AND tenant_id=? AND status='ACTIVE' AND version=?
                    """,active.id,tenant.value(),active.version)!=1)throw new BizException(409,"原套餐已变更，请核对订单");
            insertContract(row,tenant.value(),asOf,q.conversion.end(asOf,q.term),anchor(asOf),channel);
            // Activate in the same transaction. The old subscription must not be left
            // replaced if the new one cannot be opened.
            activate(contract(q.id),tenant,asOf);
            if(!"ACTIVE".equals(contract(q.id).status))throw new BizException(409,"新套餐未开通，请核对原订单");
            // After the old month's catch-up and before fulfill() issues the new first month.
            if(change!=null)wallet.switchPoints(tenant.value(),q.id,asOf,firstEnd,change.remainderPoints());
            return;
        }
        if(q.action==Action.UPGRADE) {
            Contract active=source(tenant,paid).contract;
            if(active==null||!"ACTIVE".equals(active.status)||!asOf.isBefore(active.end)||!fits(tenant.value(),q.sku)){
                setStatus(q.id,"REVIEW_REQUIRED");return;
            }
            // Catch up the old contract through the paid service month before applying the immutable bonus.
            grantThrough(active,paid,asOf);
            if(q.bonusPoints>0) grantContractPoints(active,"contract-upgrade:"+q.id,q.bonusPoints,q.endsAt,asOf);
            jdbc.update("UPDATE billing_contract SET sku_json=?,version=version+1,paid_fen=paid_fen+?,pay_method=? WHERE id=?",
                    encode(q.sku),q.amountFen,channel,active.id);
            project(tenant,contract(active.id),asOf);
            setStatus(q.id,"FULFILLED");
            return;
        }
        Instant start=q.action==Action.NEXT?q.startsAt:asOf;
        int day=row.anchor!=null?row.anchor:anchor(start);
        Instant end=coverageEnd(start,day,q.term);
        if(!end.isAfter(asOf)) {setStatus(q.id,"REVIEW_REQUIRED");return;}
        insertContract(row,tenant.value(),start,end,day,channel);
        setStatus(q.id,"SCHEDULED");
    }

    private void insertContract(QuoteRow row,String tenant,Instant start,Instant end,int day,String channel) {
        var q=row.view;
        jdbc.update("""
                INSERT INTO billing_contract(id,tenant_id,sku_json,term,annual_bps,anchor_day,starts_at,ends_at,status,
                    months_granted,next_grant_at,version,paid_fen,pay_method,monthly_point_batches)
                VALUES(?,?,?,?,?,?,?,?,'SCHEDULED',0,?,1,?,?,?)
                """,q.id,tenant,encode(q.sku),q.term.name(),q.sku.annualBps(),day,ts(start),ts(end),ts(start),q.amountFen,channel,row.monthlyBatches);
    }

    private void activate(Contract contract,TenantId tenant,Instant asOf) {
        var current=contractAt(tenant.value(),asOf);
        if(current!=null&&"ACTIVE".equals(current.status)&&!current.id.equals(contract.id))return;
        var legacy=subscriptions.findByTenant(tenant).filter(s->!s.planCode().contractSku()&&s.paidFenThisPeriod()>0&&s.isEffective(asOf));
        if(legacy.isPresent())return; // A paid legacy term can never be displaced by a queued contract.
        var quote=jdbc.query("SELECT retention_json FROM billing_contract_quote WHERE id=?",
                (r,i)->r.getString(1),contract.id);
        if(!fits(tenant.value(),contract.sku)||(!quote.isEmpty()&&!retention.ready(tenant.value(),contract.sku,quote.getFirst()))) {
            jdbc.update("UPDATE billing_contract SET status='BLOCKED_CAPACITY',next_grant_at=NULL WHERE id=?",contract.id);
            setStatus(contract.id,"BLOCKED_CAPACITY");return;
        }
        boolean delayed="BLOCKED_CAPACITY".equals(contract.status);
        Instant start=delayed?asOf:contract.start;
        int anchorDay=delayed?anchor(start):contract.anchor;
        Instant end=delayed?coverageEnd(start,anchorDay,contract.term):contract.end;
        if(!asOf.isBefore(end)) {
            jdbc.update("UPDATE billing_contract SET status='REVIEW_REQUIRED',next_grant_at=NULL WHERE id=?",contract.id);
            setStatus(contract.id,"REVIEW_REQUIRED");return;
        }
        jdbc.update("UPDATE billing_contract SET status='ACTIVE',starts_at=?,ends_at=?,anchor_day=?,next_grant_at=? WHERE id=?",
                ts(start),ts(end),anchorDay,ts(start),contract.id);
        project(tenant,contract(contract.id),asOf);
        setStatus(contract.id,"FULFILLED");
    }

    private void grantThrough(Contract c,Instant through,Instant asOf) {
        if(through.isBefore(c.start))return;
        int i=c.granted;
        Instant next=monthBoundary(c.start,c.anchor,i);
        while(next.isBefore(c.end)&&!through.isBefore(next)) {
            var boundary=monthBoundary(c.start,c.anchor,i+1);
            long points=c.sku.monthlyPoints();
            if(i>=c.term.months&&boundary.isAfter(c.end))
                points=points*ChronoUnit.MILLIS.between(next,c.end)/ChronoUnit.MILLIS.between(next,boundary);
            if(points>0)grantContractPoints(c,"contract-month:"+c.id+":"+(i+1),points,earlier(c.end,boundary),asOf);
            next=boundary;
            i++;
        }
        if(i!=c.granted)jdbc.update("UPDATE billing_contract SET months_granted=?,next_grant_at=? WHERE id=?",i,
                next.isBefore(c.end)?ts(next):null,c.id);
    }

    private void grantContractPoints(Contract c,String event,long points,Instant expires,Instant asOf) {
        var value=BigDecimal.valueOf(points);
        if(c.monthlyBatches)wallet.creditServiceMonth(c.tenant,event,value,expires,asOf);
        else wallet.credit(c.tenant,event,value);
    }

    private void project(TenantId tenant,Contract c,Instant asOf) {
        subscriptions.save(new Subscription(tenant,c.sku.code(),SubStatus.ACTIVE,c.start,c.end,false,c.method,c.cash,null,asOf));
    }

    private void requireValidCheckout(QuoteRow q,TenantId tenant,Instant now) {
        requirePersonalQuote(q,tenant);
        if(!now.isBefore(q.view.expiresAt)||!q.source.equals(source(tenant,now).key()))
            throw new BizException(409,"套餐报价已过期或权益已变化，请关闭未付款订单后重新报价");
    }
    private void requireNoPaidChangePending(TenantId tenant,RenewalCredit renewal) {
        if(count("""
                SELECT COUNT(*) FROM billing_approved_refund r
                LEFT JOIN billing_contract_quote q ON q.id=r.order_id AND q.tenant_id=r.tenant_id
                WHERE COALESCE(q.fulfilled_team_id,r.tenant_id)=? AND r.kind='ANNUAL_TERMINATION' AND r.active_payment_id IS NOT NULL
                """,tenant.value())>0)throw new BizException(409,"年付原订单的终止退款正在处理，请先核对原退款单");
        if(count("""
                SELECT COUNT(*) FROM billing_contract_quote WHERE tenant_id=?
                AND status IN ('PAYMENT_RECORDED','SCHEDULED','BLOCKED_CAPACITY','REVIEW_REQUIRED','REFUND_LOCKED','CANCEL_REQUESTED')
                AND NOT (status='SCHEDULED' AND id=?)
                """,tenant.value(),renewal==null?"":renewal.orderId())>0)throw new BizException(409,"已有生效中的付款或下期方案，请先核对原订单");
    }
    private boolean fits(String tenant,Sku sku) {
        return count("""
                SELECT COUNT(*) FROM ad_account_binding WHERE tenant_id=? AND status IN
                  ('ACTIVE','REVIEW_REQUIRED','MEMBER_SUSPENDED','RELEASING','HANDOFF_PENDING')
                """,tenant)<=accountCapacity(sku.code(),sku.accounts())&&count("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND status='ACTIVE'",tenant)<=1
                &&count("SELECT COUNT(*) FROM client_space WHERE tenant_id=?",tenant)<=sku.spaces();
    }
    private void requireCapacity(String tenant,Sku sku) {
        if(!fits(tenant,sku))throw new BizException(409,"现有广告账户或客户空间超过目标套餐容量，请先调整后再确认");
    }
    private void verifyPlannedCapacity(QuoteRow row) {
        if(row.view.action==Action.SWITCH) {
            Instant now=now();
            var active=contractAt(row.tenant,now);
            if(active==null||!validSwitch(row,active,now))throw new BizException(409,"原套餐或保留账户已变化，请重新报价");
            var change=row.view.conversion.points();
            if(change!=null&&!change.balances().equals(wallet.carryBalances(row.tenant,now)))
                throw new BizException(409,"可迁移积分已变化，请重新报价并确认");
            return;
        }
        if(row.retentionJson==null)requireCapacity(row.tenant,row.view.sku);
        else retention.validate(row.tenant,row.view.sku,retention.decode(row.retentionJson));
    }
    // Only one future term can be booked. Bind its identity, version and actual receipt
    // into the signed conversion snapshot, then re-read it at checkout and fulfillment.
    private RenewalCredit renewalCredit(Contract active,Instant at) {
        if(!"ACTIVE".equals(active.status)||!active.end.isAfter(at))return null;
        var eligible=jdbc.query("""
                SELECT c.* FROM billing_contract c
                JOIN billing_contract_quote q ON q.id=c.id AND q.tenant_id=c.tenant_id
                JOIN billing_order o ON o.id=c.id AND o.tenant_id=c.tenant_id
                JOIN billing_payment_receipt r ON r.primary_order_id=c.id AND r.order_id=c.id AND r.tenant_id=c.tenant_id
                WHERE c.tenant_id=? AND c.status='SCHEDULED' AND c.starts_at=? AND c.months_granted=0
                  AND q.action='NEXT' AND q.status='SCHEDULED' AND q.term=c.term AND c.term IN ('MONTH','YEAR')
                  AND q.new_team_owner_id IS NULL AND q.fulfilled_team_id IS NULL
                  AND q.coverage_start=c.starts_at AND q.coverage_end=c.ends_at
                  AND o.status='PAID' AND o.paid_at IS NOT NULL AND o.payable_fen=c.paid_fen
                  AND c.paid_fen>0 AND q.amount_fen=c.paid_fen AND r.amount_fen=c.paid_fen
                  AND r.status IN ('RECORDED','FULFILLED') AND r.refund_id IS NULL AND r.refunded_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM billing_approved_refund f WHERE f.tenant_id=c.tenant_id
                      AND f.order_id=c.id AND (f.active_payment_id IS NOT NULL OR f.status='SUCCEEDED'))
                """,this::mapContract,active.tenant,ts(active.end));
        if(eligible.size()!=1)return null;
        var next=eligible.getFirst();
        if(next.sku.code().teamPlan()||!coverageEnd(next.start,next.anchor,next.term).equals(next.end))return null;
        return new RenewalCredit(next.id,next.version,next.term.months,next.cash);
    }

    private void consumeRenewal(String tenant,RenewalCredit renewal,Instant asOf) {
        // Shares the workspace lock and transaction with replacement and first-month grants.
        if(jdbc.update("""
                UPDATE billing_contract_quote SET status='CREDITED'
                WHERE tenant_id=? AND id=? AND action='NEXT' AND status='SCHEDULED' AND amount_fen=?
                """,tenant,renewal.orderId(),renewal.creditFen())!=1 || jdbc.update("""
                UPDATE billing_contract SET status='CREDITED',next_grant_at=NULL,version=version+1
                WHERE tenant_id=? AND id=? AND status='SCHEDULED' AND version=? AND paid_fen=?
                  AND months_granted=0 AND starts_at>?
                """,tenant,renewal.orderId(),renewal.version(),renewal.creditFen(),ts(asOf))!=1)
            throw new BizException(409,"预约续订已变化，请核对原订单");
    }

    private Conversion conversion(Contract c,Sku target,Term term,Instant at,RenewalCredit renewal) {
        int unused=Math.max(0,fullMonths(c.start,c.anchor,c.end)-fullMonths(c.start,c.anchor,at)-1);
        return convert(c.sku,c.term,unused,target,term,renewal);
    }
    private boolean validSwitch(QuoteRow row,Contract active,Instant at) {
        Quote q=row.view;
        var expected=conversion(active,q.sku,q.term,at,renewalCredit(active,at));
        var change=q.conversion.points();
        if(!expected.withPoints(change).equals(q.conversion)
                ||change!=null&&change.remainderPoints()!=expected.convertedPoints()
                ||q.amountFen!=q.conversion.due())return false;
        if(row.retentionJson==null)return fits(row.tenant,q.sku)&&active.sku.rank()<=q.sku.rank();
        return retention.canApply(row.tenant,q.sku,row.retentionJson);
    }

    // Spending after QR issuance must not recreate points or silently shorten an unquoted balance.
    private boolean confirmedDeadlines(String tenant,SwitchPoints change,Instant at,Instant until) {
        return wallet.carryBalances(tenant,at).stream().filter(b->b.expiresAtMs()>until.toEpochMilli())
                .allMatch(b->change.balances().stream().anyMatch(quoted->quoted.expiresAtMs()==b.expiresAtMs()
                        && quoted.expiresAtMs()>change.firstMonthEndMs() && quoted.points().compareTo(b.points())>=0));
    }

    // Called under the same workspace + order lock and agreement check as cash payments.
    void settleCredit(BillingOrder order,String actor,CheckoutRules.Evidence evidence) {
        var tenant=order.tenantId();
        var q=quoteRow(tenant.value(),order.id()).view;
        var at=now();
        if(q.action!=Action.SWITCH||q.amountFen!=0||q.conversion.due()!=0||order.payableFen()!=0
                ||evidence.rules()==null||evidence.quote()==null||!at.isBefore(q.expiresAt)
                ||!accountScope.owns(tenant.value(),actor))throw new BizException(409,"抵扣条件已变化，请核对报价");
        if(jdbc.update("""
                UPDATE billing_plan_switch SET accepted_by=?,accepted_at=?,agreement_version=?,rules_digest=?,quote_digest=?
                WHERE tenant_id=? AND quote_id=? AND accepted_at IS NULL
                """,actor,ts(at),evidence.version(),evidence.rules(),evidence.quote(),tenant.value(),order.id())!=1)
            throw new BizException(409,"抵扣订单已处理，请刷新");
        order.markPaid(at);
        orders.save(order);
        paymentRecorded(order,false);
        fulfill(tenant,at);
        if(!"FULFILLED".equals(orderStatus(tenant,order.id()).status))
            throw new BizException(409,"本次抵扣未完成，请核对订单");
    }
    private static boolean isDowngrade(Source source,Sku sku) {
        return source.contract!=null&&source.contract.sku.series().equals(sku.series())&&source.contract.sku.rank()>sku.rank();
    }
    public ContractRetention.Options retentionOptions(TenantId tenant,String code) {
        requirePersonal(tenant);
        var sku=require(code);
        if(!isDowngrade(source(tenant,now()),sku))throw new BizException(409,"仅降级需要选择保留的账户");
        return retention.options(tenant.value(),sku,null);
    }
    public ContractRetention.Options scheduledRetention(TenantId tenant,String order) {
        var row=retentionOrder(tenant,order);
        return retention.options(tenant.value(),row.view.sku,retention.decode(row.retentionJson));
    }
    public void updateRetention(TenantId tenant,String order,String actor,ContractRetention.Choice keep) {
        tx.executeWithoutResult(txStatus->{
            if(!workspace.lockForDispatch(tenant.value())||!accountScope.owns(tenant.value(),actor))
                throw new BizException(403,"只有当前工作空间所有者可以调整保留名单");
            var row=retentionOrder(tenant,order);
            String saved=retention.validate(tenant.value(),row.view.sku,keep);
            jdbc.update("UPDATE billing_contract_quote SET retention_json=? WHERE id=? AND tenant_id=?",saved,order,tenant.value());
        });
    }
    private QuoteRow retentionOrder(TenantId tenant,String order) {
        var row=quoteRow(tenant.value(),order);
        requirePersonalQuote(row,tenant);
        if(row.view.action!=Action.NEXT||!List.of("SCHEDULED","BLOCKED_CAPACITY").contains(row.view.status))
            throw new BizException(409,"原订单不是尚未开通的下期方案");
        return row;
    }
    private int count(String sql,Object... vals){return jdbc.queryForObject(sql,Integer.class,vals);}
    private Source source(TenantId tenant,Instant time) {
        var c=contractAt(tenant.value(),time);
        if(c!=null)return new Source(c,null);
        var legacy=subscriptions.findByTenant(tenant).filter(s->!s.planCode().contractSku()&&s.paidFenThisPeriod()>0
                &&!time.isBefore(s.periodStart())&&time.isBefore(s.periodEnd())).orElse(null);
        return new Source(null,legacy);
    }
    private Contract contractAt(String tenant,Instant time) {
        return jdbc.query("""
                SELECT * FROM billing_contract WHERE tenant_id=? AND starts_at<=? AND ends_at>?
                  AND status IN ('ACTIVE','ENDED') ORDER BY starts_at DESC LIMIT 1
                """,this::mapContract,tenant,ts(time),ts(time)).stream().findFirst().orElse(null);
    }
    private Contract contract(String id){return jdbc.queryForObject("SELECT * FROM billing_contract WHERE id=?",this::mapContract,id);}
    private List<Contract> contracts(String tenant,String statuses,String condition,Instant time) {
        return jdbc.query("SELECT * FROM billing_contract WHERE tenant_id=? AND status IN ('"+statuses+"') AND "+condition+" ORDER BY starts_at,id",
                this::mapContract,tenant,ts(time));
    }
    private ContractView view(Contract c){
        if(c==null)return null;
        boolean scheduledChange=c.granted==0&&List.of("SCHEDULED","BLOCKED_CAPACITY").contains(c.status)
                &&count("SELECT COUNT(*) FROM billing_contract_quote WHERE tenant_id=? AND id=? AND action='NEXT'",c.tenant,c.id)==1;
        var sku = "ENDED".equals(c.status) ? c.sku : withAccountCapacity(c.sku);
        return new ContractView(sku,c.term,c.start,c.end,c.nextGrant,c.granted,c.status,c.id,scheduledChange);
    }
    private QuoteRow quoteRow(String tenant,String id) {
        return jdbc.query("SELECT * FROM billing_contract_quote WHERE id=? AND tenant_id=?",this::mapQuote,id,tenant).stream().findFirst()
                .orElseThrow(()->new BizException(1604,"报价不存在或不属于当前工作空间"));
    }
    private QuoteRow mapQuote(ResultSet r,int i)throws SQLException {
        Conversion conversion=null;
        if("SWITCH".equals(r.getString("action"))) {
            var raw=jdbc.queryForObject("SELECT conversion_json FROM billing_plan_switch WHERE quote_id=? AND tenant_id=?",
                    String.class,r.getString("id"),r.getString("tenant_id"));
            try {conversion=json.readValue(raw,Conversion.class);}
            catch(Exception e){throw new IllegalStateException("Invalid plan conversion",e);}
        }
        return new QuoteRow(new Quote(r.getString("id"),decode(r.getString("sku_json")),Term.valueOf(r.getString("term")),
                Action.valueOf(r.getString("action")),r.getInt("amount_fen"),r.getLong("bonus_points"),
                instant(r,"coverage_start"),instant(r,"coverage_end"),instant(r,"expires_at"),r.getString("status"),conversion),
                r.getString("tenant_id"),r.getString("source_fingerprint"),(Integer)r.getObject("anchor_day"),r.getBoolean("monthly_point_batches"),
                r.getString("new_team_owner_id"),r.getString("retention_json"));
    }
    private Contract mapContract(ResultSet r,int i)throws SQLException {
        return new Contract(r.getString("id"),r.getString("tenant_id"),decode(r.getString("sku_json")),Term.valueOf(r.getString("term")),
                r.getInt("annual_bps"),r.getInt("anchor_day"),instant(r,"starts_at"),instant(r,"ends_at"),r.getString("status"),
                r.getInt("months_granted"),instant(r,"next_grant_at"),r.getLong("version"),r.getInt("paid_fen"),r.getString("pay_method"),
                r.getBoolean("monthly_point_batches"));
    }
    private void setStatus(String id,String status){jdbc.update("UPDATE billing_contract_quote SET status=? WHERE id=?",status,id);}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(java.io.IOException e){throw new IllegalStateException(e);}}
    private Sku decode(String sku){try{return json.readValue(sku,Sku.class);}catch(java.io.IOException e){throw new IllegalStateException(e);}}
    private static Timestamp ts(Instant value){return value==null?null:Timestamp.from(value);}
    private static Instant instant(ResultSet r,String col)throws SQLException{Timestamp result=r.getTimestamp(col);return result==null?null:result.toInstant();}
    private static Instant now(){return Instant.now().truncatedTo(ChronoUnit.MILLIS);}
    private static Instant earlier(Instant a,Instant b){return a.isBefore(b)?a:b;}
}
