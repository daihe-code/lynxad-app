package com.lynx.ad.modules.delivery.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.model.ProductGeneration;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CreationProductWorkerTest {
    private CreationState batch() {
        var root=new CreationState();
        root.planId="plan";root.tenantId="tenant";root.productBatchKey="batch";
        root.productRunsActive=true;root.generationStatus="RUNNING";
        for(String id:List.of("one","two","three","four"))root.productRuns.put(id,new ProductGeneration());
        return root;
    }

    @Test void newJobsUseFreeSlotsAndUnknownReceiptsAreOnlyPolled() {
        var s=batch();
        assertEquals(List.of("one","two","three"),ProductGeneration.runnable(s));
        s.productRuns.get("one").status="IMPORTING";
        s.productRuns.get("two").status="SUBMITTING";
        s.productRuns.get("three").status="RUNNING";
        assertFalse(ProductGeneration.runnable(s).contains("four"));
        s.productRuns.get("two").status="UNCERTAIN";
        assertEquals(List.of("one","two","three","four"),ProductGeneration.runnable(s));
        s.productRuns.get("one").status="SUCCEEDED";
        assertEquals(List.of("two","three","four"),ProductGeneration.runnable(s));
    }

    @Test void slowProductDoesNotHoldUpNextTickOrCauseDuplicateSubmission() throws Exception {
        var store=mock(CreationStore.class);
        var service=mock(CreationWorkflowService.class);
        var worker=new CreationWorker(store,service);
        var s=batch();
        when(store.due()).thenReturn(List.of(s),List.of());
        when(store.claim(s)).thenReturn(true);
        var current=batch();
        current.productRuns.get("one").status="SUBMITTING";
        current.productRuns.get("two").status="SUCCEEDED";
        current.productRuns.get("three").status="FAILED";
        when(store.get("tenant","plan")).thenReturn(current);
        var slow=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        doAnswer(call->{slow.countDown();release.await(10,TimeUnit.SECONDS);return null;})
                .when(service).processProduct(s,"one");
        try {
            worker.poll();
            assertTrue(slow.await(3,TimeUnit.SECONDS));
            verify(service,timeout(3000)).processProduct(s,"two");
            verify(service,timeout(3000)).processProduct(s,"three");
            verify(service,never()).processProduct(s,"four");
            worker.poll();
            verify(service,timeout(3000)).processProduct(s,"four");
            verify(store,never()).release(s);
            release.countDown();
            verify(store,timeout(3000)).release(s);
            verify(service).processProduct(s,"one");
        } finally {release.countDown();worker.stop();}
    }
}
