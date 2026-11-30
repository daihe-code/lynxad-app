package com.lynx.ad.modules.billing.application;

import java.math.BigDecimal;
import java.util.Map;
import com.lynx.ad.common.exception.BizException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RemakeContinuationQuoteTest {
    private static final String VIDEO = WorkspacePricing.REMAKE_720P_SECOND;
    private static final String IMAGE = WorkspacePricing.IMAGE_UNIT;
    private static final GenerationCharges.Quote ORIGINAL = new GenerationCharges.Quote(null,
            Map.of(VIDEO, 60, IMAGE, 25), Map.of(VIDEO, BigDecimal.valueOf(40), IMAGE, BigDecimal.valueOf(15)));

    @Test void chargesOnlyUnstartedVideoAndNewBoardsAtOriginalRates() {
        var quote = GenerationCharges.remainingRemake(ORIGINAL, 60, 50, 5);
        assertEquals(Map.of(VIDEO, 50, IMAGE, 5), quote.requested());
        assertEquals(BigDecimal.valueOf(2075), quote.total());
        assertEquals(BigDecimal.valueOf(2775), ORIGINAL.total());
    }

    @Test void rejectsChangedTimelineAndInvalidRemainingWork() {
        assertThrows(BizException.class, () -> GenerationCharges.remainingRemake(ORIGINAL, 59, 50, 5));
        assertThrows(BizException.class, () -> GenerationCharges.remainingRemake(ORIGINAL, 60, 60, 5));
        assertThrows(BizException.class, () -> GenerationCharges.remainingRemake(ORIGINAL, 60, 50, 25));
    }
}
