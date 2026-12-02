package com.lynx.ad.application.creative;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.application.AssetUploadService;
import com.lynx.ad.modules.creative.application.CreationAssetImporter;
import com.lynx.ad.modules.creative.domain.port.StoragePort;
import com.lynx.ad.modules.creative.infrastructure.adapter.EngineAssetStorage;
import com.lynx.ad.modules.creative.infrastructure.adapter.MediaFileInspector;
import com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository;
import com.lynx.ad.modules.identity.domain.port.OauthAccountRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GeneratedBatchTitleProvenanceTest {
    @Test void identicalUploadedTextAndGeneratedBatchNeitherShareOriginNorReview() throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:generated_titles_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        try(var connection=ds.getConnection()) {
            for(String script:List.of("V12__creative_asset_upload.sql","V14__asset_ai_review.sql","V15__creative_carousel.sql",
                    "V19__engine_asset_reference.sql"))
                ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/migration-mysql/"+script));
        }
        var db=new JdbcTemplate(ds);
        // H2 cannot parse V20's MySQL multi-action ALTER statement. Mirror the asset columns it adds.
        db.execute("ALTER TABLE creative_asset ALTER COLUMN object_key DROP NOT NULL");
        for(String column:List.of("bucket VARCHAR(128)","storage_endpoint VARCHAR(255)",
                "path_version VARCHAR(16) NOT NULL DEFAULT 'LEGACY'","origin VARCHAR(32) NOT NULL DEFAULT 'LOCAL_UPLOAD'",
                "duration_ms BIGINT","etag VARCHAR(128)","preview_asset_id VARCHAR(36)"))
            db.execute("ALTER TABLE creative_asset ADD COLUMN "+column);
        var repository=new AssetUploadRepository(db);
        var storage=mock(StoragePort.class);
        var service=new AssetUploadService(repository,storage,mock(OauthAccountRepository.class),new LynxAdProperties(),new ObjectMapper(),mock(MediaFileInspector.class));
        var importer=new CreationAssetImporter(service,mock(EngineAssetStorage.class));
        var tenant=new TenantId("title-scope-tenant");var user=new UserId("user");
        String text="训练篮球，传接球时看清深色沟槽";
        String upload=importer.ingest(tenant,user,"edited-title",text,"TEXT",null,false);
        String generated=importer.ingestGeneratedBatchTitles(tenant,user,"ordinary-title-batch",text);
        assertNotEquals(upload,generated);
        assertFalse(repository.isGeneratedBatchTitles(tenant.value(),upload));
        assertTrue(repository.isGeneratedBatchTitles(tenant.value(),generated));
        assertFalse(repository.isGeneratedBatchTitles("unrelated-tenant",generated));
        assertEquals("QUEUED",repository.aiReview(tenant.value(),upload).status());
        assertEquals("QUEUED",repository.aiReview(tenant.value(),generated).status());
        assertFalse(repository.approved(tenant.value(),generated));
        assertEquals(generated,importer.ingestGeneratedBatchTitles(tenant,user,"ordinary-title-batch",text));
        assertEquals(generated,importer.ingestGeneratedBatchTitles(tenant,user,"ordinary-title-batch-2",text));
        verifyNoInteractions(storage);
        assertEquals(upload,importer.ingest(tenant,user,"another-user-edit",text,"TEXT",null,false));
        assertThrows(BizException.class,()->importer.ingestGeneratedBatchTitles(tenant,user,"ordinary-title-batch",text+"不同"));
        var internalId=repository.require(tenant.value(),generated).requestId();
        assertThrows(BizException.class,()->service.init(tenant,new AssetUploadService.InitRequest(internalId,"titles.txt",200,true,List.of(),"TEXT")));
    }
}
