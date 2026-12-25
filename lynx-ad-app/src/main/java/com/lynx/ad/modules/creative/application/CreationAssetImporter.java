package com.lynx.ad.modules.creative.application;

import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.infrastructure.adapter.EngineAssetStorage;
import com.lynx.ad.modules.creative.infrastructure.adapter.DouyinLinkVideoDownloader;
import com.lynx.ad.modules.delivery.application.MaterialPointUsage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

@Component
public class CreationAssetImporter {
    private final AssetUploadService assets;
    private final EngineAssetStorage engine;
    @Value("${lynx.ad.remake-link.ffprobe-path:ffprobe}") private String ffprobePath="ffprobe";
    private static final int PROBE_VIDEO_LIMIT=200*1024*1024;
    public CreationAssetImporter(AssetUploadService assets,EngineAssetStorage engine){this.assets=assets;this.engine=engine;}

    public String cachedGeneratedAt(TenantId tenant,String job,String material) {
        return engine.cachedGeneratedAt(tenant,job,material);
    }

    /** Register engine-owned OSS files and text without downloading, copying or reviewing them. */
    public String reference(TenantId tenant,UserId user,String key,String job,String material,String component,String kind,String account,boolean composite) {
        String request=UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        var asset=engine.register(tenant,user,request,job,material,component,kind,composite);
        if(account!=null)assets.ensureTarget(tenant,asset.id(),account);
        return asset.id();
    }

    /** Use the stored image's own header, not planned size or the dimensions of another frame. */
    public Integer imageUnits(TenantId tenant, String id) {
        try (var file = engine.open(tenant, id);
             var header = new MemoryCacheImageInputStream(new ByteArrayInputStream(file.readNBytes(256 * 1024)))) {
            var readers = ImageIO.getImageReaders(header);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(header, true, true);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                return width>0&&height>0?MaterialPointUsage.imageUnits(width,height):null;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }

    public Integer videoSeconds(TenantId tenant,String id) {
        Path temp=null;
        try(var file=engine.open(tenant,id)) {
            temp=Files.createTempFile("lynx-meter-", ".mp4");
            try(var output=Files.newOutputStream(temp)) {
                byte[] chunk=new byte[64*1024];
                long copied=0;
                for(int read;(read=file.read(chunk))!=-1;) {
                    copied+=read;
                    if(copied>PROBE_VIDEO_LIMIT)return null;
                    output.write(chunk,0,read);
                }
            }
            return MaterialPointUsage.verifiedSeconds(
                    DouyinLinkVideoDownloader.probeMedia(temp,ffprobePath,new com.fasterxml.jackson.databind.ObjectMapper()).durationSeconds());
        } catch(IOException | RuntimeException unavailable) {
            return null;
        } finally { AssetUploadService.remove(temp); }
    }

    /** User-entered titles still follow the uploaded text path, rather than gaining engine provenance. */
    public String ingest(TenantId tenant,UserId user,String key,String value,String kind,String account,boolean component) {
        if(!"TEXT".equals(kind))throw new BizException(1521,"生成文件请直接登记引擎 OSS 引用");
        Path temp=null;
        try {
            temp=Files.createTempFile("lynx-title-", ".txt");Files.writeString(temp,value,StandardCharsets.UTF_8);
            String request=UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
            return assets.ingest(tenant,user,request,temp,"titles.txt",false,account,component).id();
        }catch(BizException e){throw e;}catch(Exception e){throw new BizException(1521,"文案保存失败");}
        finally{AssetUploadService.remove(temp);}
    }

    /** Only the server's ordinary-generation workflow may register a pure engine title batch. */
    public String ingestGeneratedBatchTitles(TenantId tenant,UserId user,String key,String value) {
        String request="ordinary-titles:"+UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        return assets.storeGeneratedBatchTitles(tenant,user,request,value);
    }
    public String storePublishedTitleEdit(TenantId tenant,UserId user,String key,String value) {
        String request="published-title-edit:"+UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        return assets.storePublishedTitleEdit(tenant,user,request,value);
    }
}
