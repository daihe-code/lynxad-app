package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static com.lynx.ad.modules.billing.application.ContractCatalog.*;
import com.lynx.ad.common.exception.BizException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContractCatalogTest {
    @Test void publishedPricesAndPointsMatchAllSevenTiers() {
        assertEquals(List.of(9900,79900,159900,499900,249900,499900,999900),items().stream().map(Sku::monthFen).toList());
        assertEquals(List.of(0,916980,2038980,6118980,3058980,6118980,12238980),items().stream().map(Sku::yearFen).toList());
        assertEquals(List.of(7500L,20000L,96000L,408000L,120000L,288000L,600000L),items().stream().map(Sku::monthlyPoints).toList());
        assertEquals(List.of(1,1,1,1,3,5,10),items().stream().map(Sku::members).toList());
        assertTrue(require("P0").monitoring());
        assertEquals(List.of(2,5,10,20,20,50,100),items().stream().map(Sku::accounts).toList());
        assertEquals(9*169915,require("P2").yearFen()-3*annualUnit(require("P2")));
        assertEquals(Instant.EPOCH.plusSeconds(604800),coverageEnd(Instant.EPOCH,1,Term.TRIAL));
        assertFalse(canUpgrade(require("P2"),require("E2")));
    }

    @Test void originalCalendarAnchorSurvivesFebruaryAndTheAnnualBoundary() {
        Instant jan31=Instant.parse("2028-01-31T06:00:00Z");
        assertEquals(Instant.parse("2028-02-29T06:00:00Z"),monthBoundary(jan31,31,1));
        assertEquals(Instant.parse("2028-03-31T06:00:00Z"),monthBoundary(jan31,31,2));
        assertEquals(Instant.parse("2029-01-31T06:00:00Z"),monthBoundary(jan31,31,12));
        assertEquals(Instant.parse("2028-03-31T06:00:00Z"),monthBoundary(monthBoundary(jan31,31,1),31,1));
    }

    @Test void upgradeChargesActualRemainingTimeAndOnlyAddsCurrentMonthProratedPoints(){
        Instant start=Instant.parse("2026-04-01T00:00:00Z"),at=start.plusSeconds(18*86400L),end=start.plusSeconds(30*86400L);
        var first=require("P2");
        var standard=atPrice(first,first.standardMonthFen());
        assertEquals(new Upgrade(176000,124800),upgrade(first,require("P3"),Term.MONTH,8500,start,end,at,0));
        assertEquals(new Upgrade(160000,124800),upgrade(standard,require("P3"),Term.MONTH,8500,start,end,at,0));
        assertEquals(new Upgrade(3196000,124800),upgrade(standard,require("P3"),Term.YEAR,8500,start,end,at,9));
        assertThrows(BizException.class,()->upgrade(standard,require("P3"),Term.YEAR,9500,start,end,at,9));
        assertFalse(canUpgrade(require("P0"),require("P1")));
    }
}
