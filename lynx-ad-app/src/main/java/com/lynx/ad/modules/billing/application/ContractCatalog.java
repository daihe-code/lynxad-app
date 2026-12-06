package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

public final class ContractCatalog {
    public static final String VERSION="subscription-v1.0";
    public static final String TERMS_VERSION="subscription-terms-v1.0";
    public static final int ANNUAL_BPS=9500;
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    public enum Term {
        MONTH(1), YEAR(12);
        final int months;
        Term(int months){this.months=months;}
    }
    public record Sku(PlanCode code,String name,String series,int rank,int standardMonthFen,int monthFen,int yearFen,int annualBps,
                      long monthlyPoints,int accounts,int members,int spaces,boolean monitoring,String version,String termsVersion) {}
    public record Upgrade(int amountFen,long bonusPoints) {}
    private static final List<Sku> SKUS=List.of(
            sku(PlanCode.P0,"PERSONAL",1,19900,19900,11000,1,1,1,false),
            sku(PlanCode.P1,"PERSONAL",2,99900,89900,35000,1,1,1,true),
            sku(PlanCode.P2,"PERSONAL",3,299900,249900,200000,2,1,1,true),
            sku(PlanCode.P3,"PERSONAL",4,799900,699900,600000,5,1,1,true),
            sku(PlanCode.E1,"TEAM",1,349900,349900,250000,5,3,5,true),
            sku(PlanCode.E2,"TEAM",2,649900,649900,450000,10,5,10,true),
            sku(PlanCode.E3,"TEAM",3,1199900,1199900,850000,25,10,25,true));
    private ContractCatalog() {}

    private static Sku sku(PlanCode code,String series,int rank,int standard,int price,long points,int accounts,int members,int spaces,boolean monitoring) {
        return new Sku(code,code.displayName(),series,rank,standard,price,(int)((long)price*12*ANNUAL_BPS/10000),ANNUAL_BPS,
                points,accounts,members,spaces,monitoring,VERSION,TERMS_VERSION);
    }
    public static List<Sku> items(){return SKUS;}
    public static Sku find(PlanCode code){return SKUS.stream().filter(s->s.code==code).findFirst().orElse(null);}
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
    static boolean canUpgrade(Sku from,Sku to) {
        return from.series.equals(to.series)&&to.rank>from.rank&&to.monthFen>from.monthFen
                &&to.monthlyPoints>=from.monthlyPoints&&to.accounts>=from.accounts&&to.members>=from.members&&to.spaces>=from.spaces;
    }
    static Upgrade upgrade(Sku from,Sku to,Term term,int annualBps,Instant start,Instant end,Instant at,int futureMonths) {
        long total=Duration.between(start,end).getSeconds(), remaining=Duration.between(at,end).getSeconds();
        if(total<=0||remaining<=0||remaining>total||!canUpgrade(from,to))
            throw new BizException(1607,"当前服务月不能使用本次升级报价");
        int bps=term==Term.YEAR?annualBps:10000;
        long numerator=remaining+(long)futureMonths*total;
        int cents=BigDecimal.valueOf(to.monthFen-from.monthFen).multiply(BigDecimal.valueOf(numerator))
                .multiply(BigDecimal.valueOf(bps)).divide(BigDecimal.valueOf(total*10000),0,RoundingMode.HALF_UP).intValueExact();
        long bonus=(to.monthlyPoints-from.monthlyPoints)*remaining/total;
        if(cents<=0)throw new BizException(1607,"当前服务月即将结束，请选择下期方案");
        return new Upgrade(cents,bonus);
    }
}
