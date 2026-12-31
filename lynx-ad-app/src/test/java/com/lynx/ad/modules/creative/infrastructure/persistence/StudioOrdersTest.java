package com.lynx.ad.modules.creative.infrastructure.persistence;

import static org.junit.jupiter.api.Assertions.*;
import com.lynx.ad.common.exception.BizException;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class StudioOrdersTest {
    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void interruptedSaveCannotBypassStudioAndRecheckIsDurable(String mode)throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:studio_"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1","sa","");
        try(var c=ds.getConnection()) {
            var folder="db/migration"+(mode.equals("MySQL")?"-mysql":"");
            ScriptUtils.executeSqlScript(c,new ClassPathResource(folder+"/V106__creative_studio.sql"));
            ScriptUtils.executeSqlScript(c,new ClassPathResource(folder+"/V107__studio_title_text.sql"));
        }
        var db=new JdbcTemplate(ds);
        db.execute("CREATE TABLE creative_engine_asset(tenant_id VARCHAR(64),asset_id VARCHAR(64) PRIMARY KEY,job_id VARCHAR(64),material_id VARCHAR(64),component VARCHAR(32))");
        db.execute("CREATE TABLE sys_tenant(id VARCHAR(64) PRIMARY KEY)");
        db.update("INSERT INTO sys_tenant VALUES('shop')");
        var orders=new StudioOrders(db);
        String id="std_"+"1".repeat(32);
        var o=new StudioOrders.Order(id,"shop","me","account","p","2".repeat(32),"{}",100,"uncertain","标题".repeat(110),null,null);
        orders.quote(o);
        assertEquals(o.title(),orders.find("shop","me",id,false).orElseThrow().title());
        assertTrue(orders.change(o,"rechecking"));
        assertFalse(orders.change(o,"rechecking"));
        var retry=orders.due(Long.MAX_VALUE).getFirst();
        assertEquals(Map.of(id,"rechecking"),orders.phases("shop","me","account",List.of(id)));
        assertTrue(orders.phases("shop","other","account",List.of(id)).isEmpty());
        assertTrue(orders.change(retry,"succeeded"));
        db.update("INSERT INTO creative_engine_asset VALUES('shop','legacy','ordinary','legacy','VIDEO'),('shop','film',?,?,'VIDEO')",id,id);
        assertTrue(orders.byVideo("shop","legacy").isEmpty());
        assertTrue(orders.byVideo("other","film").isEmpty());
        assertThrows(BizException.class,()->orders.byVideo("shop","film"));
        orders.saved(o,"film","poster");
        assertThrows(BizException.class,()->orders.byVideo("shop","film"));
        db.update("INSERT INTO creative_engine_asset VALUES('shop','poster',?,?,'COVER')",id,id);
        assertEquals("poster",orders.byVideo("shop","film").orElseThrow().cover());
    }
}
