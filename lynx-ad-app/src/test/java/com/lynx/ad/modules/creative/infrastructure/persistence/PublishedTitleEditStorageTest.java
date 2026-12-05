package com.lynx.ad.modules.creative.infrastructure.persistence;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class PublishedTitleEditStorageTest {
    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void storesFormatCheckedCopyWithoutReusingOrQueuingAModelReview(String mode) throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:published_copy_"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1","sa","");
        var jdbc=new JdbcTemplate(ds);
        var path=mode.equals("MySQL")?"db/migration-mysql/":"db/migration/";
        if(mode.equals("PostgreSQL"))jdbc.execute("CREATE DOMAIN TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE");
        try(var conn=ds.getConnection()) {
            for(var file:List.of("V12__creative_asset_upload.sql","V14__asset_ai_review.sql","V19__engine_asset_reference.sql"))
                ScriptUtils.executeSqlScript(conn,new ClassPathResource(path+file));
        }
        // H2 does not support the combined ALTER statement in V20.
        jdbc.execute("ALTER TABLE creative_asset ALTER COLUMN object_key DROP NOT NULL");
        for(var column:List.of("bucket VARCHAR(128)","storage_endpoint VARCHAR(255)","path_version VARCHAR(16) DEFAULT 'LEGACY'",
                "origin VARCHAR(32) DEFAULT 'LOCAL_UPLOAD'","duration_ms BIGINT","etag VARCHAR(128)","preview_asset_id VARCHAR(36)"))
            jdbc.execute("ALTER TABLE creative_asset ADD COLUMN "+column);
        var repo=new AssetUploadRepository(jdbc);var now=Instant.now();var title="温感变色润唇膏，秋冬随身补涂";
        var a=new AssetUploadRepository.Asset("new-copy","tenant","user","published-title-edit:request","TEXT","titles.txt","text/plain",
                title.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,null,"STORED","oss",null,null,"md5",false,
                null,null,title,null,null,now,now);
        repo.insertPublishedTitleEdit(a,"TEXT:PUBLISHED_TITLE_EDIT:hash");
        assertFalse(repo.require("tenant",a.id()).isAigc());assertEquals(title,repo.require("tenant",a.id()).textContent());
        assertEquals("PUBLISHED_TITLE_EDIT",repo.storageMetadata("tenant",a.id()).origin());
        assertTrue(repo.approved("tenant",a.id()));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM creative_asset_review WHERE status <> 'APPROVED'",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM creative_asset_platform",Integer.class));
        jdbc.execute("SHUTDOWN");
    }
}
