package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

public final class ContractCatalog {
    public static final String VERSION="subscription-v4.1";
    public static final String PREVIOUS_TERMS_VERSION="subscription-terms-v4.1";
    public static final String PERSONAL_TERMS="subscription-terms-v4.1-p";
    public static final String V42_PERSONAL_TERMS="subscription-terms-v4.2-p";
    public static final String V43_PERSONAL_TERMS="subscription-terms-v4.3-p";
    public static final String TERMS_VERSION="subscription-terms-v4.4-p";
    public static final int ANNUAL_BPS=8500;
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    public enum Term {
        MONTH(1), YEAR(12), TRIAL(1);
        final int months;
        Term(int months){this.months=months;}
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("members") // Historic contract snapshots.
    public record Sku(PlanCode code,String name,String series,int rank,int standardMonthFen,int monthFen,int yearFen,int annualBps,
                      long monthlyPoints,int accounts,int spaces,boolean monitoring,String version,String termsVersion) {}
    public record Upgrade(int amountFen,long bonusPoints) {}
    public record RenewalCredit(String orderId, long version, int months, int creditFen) {}
    public record CarryBalance(long expiresAtMs, BigDecimal points) {}
    public record SwitchPoints(long firstMonthEndMs, List<CarryBalance> balances, long remainderPoints) {
        public boolean shortensExpiry() {
            return balances.stream().anyMatch(b -> b.expiresAtMs > firstMonthEndMs);
        }
    }
    public record Conversion(int unusedMonths, int creditFen, int priceFen, int extraMonths,
                             int remainderFen, int monthlyFen, RenewalCredit renewal, SwitchPoints points) {
        int due() { return Math.max(0, priceFen-creditFen); }
        Conversion withPoints(SwitchPoints change) {
            return new Conversion(unusedMonths,creditFen,priceFen,extraMonths,remainderFen,monthlyFen,renewal,change);
        }
        long convertedPoints() { return Math.ceilDiv(80L * remainderFen, 100L); }
        Instant end(Instant start, Term term) {
            int day=anchor(start), n=term.months+extraMonths;
            var full=monthBoundary(start,day,n);
            // Only historical quotes without a point settlement promised a fractional service month.
            if(points!=null)return full;
            long monthMillis=Duration.between(full,monthBoundary(start,day,n+1)).toMillis();
            // Keep the millisecond representation from cutting a whole point off
            // a fractional month's grant when the credit ratio is exact.
            return full.plusMillis(Math.ceilDiv(monthMillis*remainderFen,monthlyFen));
        }
    }

    // Count only prepaid, complete service months. A previous conversion may have
    // extended a monthly or annual contract beyond its nominal term.
    static int fullMonths(Instant start,int day,Instant end) {
        int n=Math.toIntExact(ChronoUnit.MONTHS.between(java.time.YearMonth.from(start.atZone(ZONE)),
                java.time.YearMonth.from(end.atZone(ZONE))));
        return n>0 && monthBoundary(start,day,n).isAfter(end) ? n-1 : Math.max(n,0);
    }
    static Conversion convert(Sku old, Term prior, int unused, Sku target, Term term, RenewalCredit renewal) {
        if (term==Term.TRIAL || unused<0 || prior==Term.TRIAL && unused!=0)
            throw new BizException(409,"请核对原套餐服务周期");
        if (unused>0 && (!VERSION.equals(old.version) || prior==Term.YEAR && old.yearFen%12!=0))
            throw new BizException(409,"历史套餐的实付单价需要人工核对");
        int credit=Math.multiplyExact(unused,prior==Term.YEAR?annualUnit(old):old.monthFen);
        // An unstarted renewal has its own paid price, independent of the active term's discounts.
        if (renewal!=null) {
            unused=Math.addExact(unused,renewal.months);
            credit=Math.addExact(credit,renewal.creditFen);
        }
        int unit=term==Term.YEAR?annualUnit(target):target.monthFen;
        int price=term==Term.YEAR?target.yearFen:target.monthFen;
        int excess=Math.max(0,credit-price);
        return new Conversion(unused,credit,price,excess/unit,excess%unit,unit,renewal,null);
    }
    private static final List<Sku> SKUS=List.of(
            sku(PlanCode.P0,"PERSONAL",1,9900,9900,7500,2,1,true),
            sku(PlanCode.P1,"PERSONAL",2,89900,79900,20000,5,1,true),
            sku(PlanCode.P2,"PERSONAL",3,199900,159900,96000,10,1,true),
            sku(PlanCode.P3,"PERSONAL",4,599900,499900,408000,20,1,true));
    private ContractCatalog() {}

    private static Sku sku(PlanCode code,String series,int rank,int standard,int price,long points,int accounts,int spaces,boolean monitoring) {
        return new Sku(code,code.displayName(),series,rank,standard,price,code==PlanCode.P0?0:(int)((long)standard*12*ANNUAL_BPS/10000),code==PlanCode.P0?0:ANNUAL_BPS,
                points,accounts,spaces,monitoring,VERSION,TERMS_VERSION);
    }
    public static List<Sku> items(){return SKUS;}
    public static Sku find(PlanCode code){return SKUS.stream().filter(s->s.code==code).findFirst().orElse(null);}

    // Expand just the live account entitlement, not the signed price, points or other benefits.
    static int accountCapacity(PlanCode code, int included) {
        Sku tier = switch (code) {
            case BASIC, P1 -> find(PlanCode.P1);
            case PROFESSIONAL, P2 -> find(PlanCode.P2);
            case FLAGSHIP, P3 -> find(PlanCode.P3);
            default -> null;
        };
        return tier == null ? included : Math.max(included, tier.accounts());
    }

    static Sku withAccountCapacity(Sku sku) {
        int capacity = accountCapacity(sku.code, sku.accounts);
        if (capacity == sku.accounts) return sku;
        return new Sku(sku.code, sku.name, sku.series, sku.rank, sku.standardMonthFen, sku.monthFen,
                sku.yearFen, sku.annualBps, sku.monthlyPoints, capacity, sku.spaces, sku.monitoring,
                sku.version, sku.termsVersion);
    }

    static Sku require(String raw) {
        try {
            var sku=find(PlanCode.parse(raw));if(sku!=null)return sku;
        } catch(IllegalArgumentException ignored) { }
        throw new BizException(1601,"套餐不存在");
    }
    static Instant monthBoundary(Instant starts,int anchorDay,int months) {
        if(months==0)return starts;
        var origin=starts.atZone(ZONE);
        LocalDate month=origin.toLocalDate().withDayOfMonth(1).plusMonths(months);
        return month.withDayOfMonth(Math.min(anchorDay,month.lengthOfMonth())).atTime(origin.toLocalTime()).atZone(ZONE).toInstant();
    }
    static int anchor(Instant start){return start.atZone(ZONE).getDayOfMonth();}
    static int monthIndex(Instant starts,int anchor,int months,Instant now) {
        int index=0;
        while(index+1<months&&!now.isBefore(monthBoundary(starts,anchor,index+1)))index++;
        return index;
    }
    static Instant coverageEnd(Instant start,int day,Term term) {
        return term==Term.TRIAL ? start.plus(Duration.ofDays(7)) : monthBoundary(start,day,term.months);
    }
    static Sku atPrice(Sku sku,int price) {
        return new Sku(sku.code,sku.name,sku.series,sku.rank,sku.standardMonthFen,price,sku.yearFen,sku.annualBps,
                sku.monthlyPoints,sku.accounts,sku.spaces,sku.monitoring,sku.version,sku.termsVersion);
    }
    static int annualUnit(Sku sku) {
        return VERSION.equals(sku.version) ? sku.yearFen/12 : sku.monthFen;
    }
    static boolean canUpgrade(Sku from,Sku to) {
        return !(VERSION.equals(from.version)&&from.code==PlanCode.P0)&&from.series.equals(to.series)&&to.rank>from.rank
                &&(VERSION.equals(to.version)?to.standardMonthFen:to.monthFen)>from.monthFen
                &&to.monthlyPoints>=from.monthlyPoints&&to.accounts>=from.accounts&&to.spaces>=from.spaces;
    }
    static Upgrade upgrade(Sku from,Sku to,Term term,int annualBps,Instant start,Instant end,Instant at,int futureMonths) {
        long total=Duration.between(start,end).getSeconds(), remaining=Duration.between(at,end).getSeconds();
        if(total<=0||remaining<=0||remaining>total||!canUpgrade(from,to))
            throw new BizException(1607,"当前服务月不能使用本次升级报价");
        int bps=term==Term.YEAR?annualBps:10000;
        boolean v41=VERSION.equals(to.version);
        int delta=v41 ? to.standardMonthFen-from.monthFen : to.monthFen-from.monthFen;
        if(v41&&term==Term.YEAR) {
            if(annualBps!=from.annualBps || annualBps!=to.annualBps || from.yearFen%12!=0 || to.yearFen%12!=0)
                throw new BizException(1607,"原年付折扣或分期金额需要人工核价，请联系支持");
            delta=to.yearFen/12-from.yearFen/12;
            bps=10000;
        }
        long numerator=remaining+(long)futureMonths*total;
        int cents=BigDecimal.valueOf(delta).multiply(BigDecimal.valueOf(numerator))
                .multiply(BigDecimal.valueOf(bps)).divide(BigDecimal.valueOf(total*10000),0,RoundingMode.HALF_UP).intValueExact();
        long bonus=(to.monthlyPoints-from.monthlyPoints)*remaining/total;
        if(cents<=0)throw new BizException(1607,"当前服务月即将结束，请选择下期方案");
        return new Upgrade(cents,bonus);
    }
}
