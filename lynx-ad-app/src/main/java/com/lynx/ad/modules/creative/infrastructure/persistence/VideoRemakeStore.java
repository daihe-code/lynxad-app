package com.lynx.ad.modules.creative.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class VideoRemakeStore {
    public record Task(String tenant, String id, String actor, String binding, String product, String engine,
                       String phase, String request, String confirmation, String asset, String error,
                       String lease, Instant createdAt) {}

    private final JdbcTemplate jdbc;

    public VideoRemakeStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Task> find(String tenant, String id, boolean lock) {
        return jdbc.query("SELECT * FROM creative_video_remake WHERE tenant_id=? AND id=?"
                + (lock ? " FOR UPDATE" : ""), this::task, tenant, id).stream().findFirst();
    }

    public void lockWorkspace(String tenant) {
        jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? FOR UPDATE", String.class, tenant);
    }

    public void recordUpload(String tenant, String actor, String binding, String id, String kind) {
        try {
            jdbc.update("""
                    INSERT INTO creative_video_remake_upload (tenant_id,upload_id,actor_id,binding_id,media_type)
                    VALUES (?,?,?,?,?)
                    """, tenant, id, actor, binding, kind);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            if (!ownsUpload(tenant, actor, binding, id)) throw ex;
        }
    }

    /** 记录链接导入视频的来源：原始链接、来源平台与下载方式（H5 路由或备用下载接口）。 */
    public void recordUploadSource(String tenant, String uploadId, String sourceUrl, String platform,
            String method) {
        jdbc.update("""
                UPDATE creative_video_remake_upload
                SET source_url=?, source_platform=?, download_method=?
                WHERE tenant_id=? AND upload_id=?
                """, sourceUrl, platform, method, tenant, uploadId);
    }

    public boolean ownsUpload(String tenant, String actor, String binding, String id) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM creative_video_remake_upload
                WHERE tenant_id=? AND upload_id=? AND actor_id=? AND binding_id=?
                """, Integer.class, tenant, id, actor, binding) == 1;
    }

    public void finishUpload(String tenant, String id, String asset) {
        jdbc.update("UPDATE creative_video_remake_upload SET asset_id=? WHERE tenant_id=? AND upload_id=?",
                asset, tenant, id);
    }

    public void recordDigest(String tenant, String id, String asset, String digest) {
        jdbc.update("""
                UPDATE creative_video_remake_upload SET content_sha256=?
                WHERE tenant_id=? AND upload_id=? AND asset_id=? AND content_sha256 IS NULL
                """, digest, tenant, id, asset);
    }

    public Map<String, String> assetKeys(String tenant, String actor, String binding, Set<String> ids) {
        Map<String, String> keys = new HashMap<>();
        if (ids.isEmpty()) return keys;
        new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT asset_id,content_sha256,source_url FROM creative_video_remake_upload
                WHERE tenant_id=:tenant AND actor_id=:actor AND binding_id=:binding AND asset_id IN (:ids)
                """, Map.of("tenant", tenant, "actor", actor, "binding", binding, "ids", ids), row -> {
            var digest = row.getString("content_sha256");
            var url = row.getString("source_url");
            if (digest != null) keys.put(row.getString("asset_id"), "sha256:" + digest);
            else if (url != null && !url.isBlank()) keys.put(row.getString("asset_id"), "url:" + url);
        });
        return keys;
    }

    /** Only a previously imported variant of this exact link within the current user's binding. */
    public Optional<String> matchingVideo(String tenant, String actor, String binding, String asset) {
        return jdbc.queryForList("""
                SELECT other.asset_id FROM creative_video_remake_upload src
                JOIN creative_video_remake_upload other ON other.tenant_id=src.tenant_id
                    AND other.actor_id=src.actor_id AND other.binding_id=src.binding_id
                    AND other.source_platform=src.source_platform AND other.source_url=src.source_url
                    AND other.media_type='video' AND other.asset_id<>src.asset_id
                    AND other.content_sha256<>src.content_sha256
                WHERE src.tenant_id=? AND src.actor_id=? AND src.binding_id=? AND src.asset_id=?
                    AND src.media_type='video' AND src.source_platform='douyin' AND src.source_url<>''
                ORDER BY other.asset_id LIMIT 1
                """, String.class, tenant, actor, binding, asset).stream().findFirst();
    }

    public List<Task> inProgress(String tenant, String actor, String binding) {
        return jdbc.query("""
                SELECT * FROM creative_video_remake WHERE tenant_id=? AND actor_id=? AND binding_id=?
                AND phase IN ('CREATING','PLANNING','REVIEW','CONFIRMING','SENDING','GENERATING')
                ORDER BY created_at DESC,id DESC
                """, this::task, tenant, actor, binding);
    }

    public boolean ownsAsset(String tenant, String actor, String binding, String asset, String kind) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM creative_video_remake_upload
                WHERE tenant_id=? AND asset_id=? AND actor_id=? AND binding_id=? AND media_type=?
                """, Integer.class, tenant, asset, actor, binding, kind) == 1;
    }

    public void create(String tenant, String id, String actor, String binding, String product, String request) {
        jdbc.update("""
                INSERT INTO creative_video_remake (tenant_id,id,actor_id,binding_id,product_name,phase,request_json)
                VALUES (?,?,?,?,?,'CREATING',?)
                """, tenant, id, actor, binding, product, request);
    }

    public List<Task> history(String tenant, String actor) {
        return jdbc.query("""
                SELECT * FROM creative_video_remake WHERE tenant_id=? AND actor_id=?
                ORDER BY created_at DESC,id DESC LIMIT 30
                """, this::task, tenant, actor);
    }

    public List<Task> due() {
        return jdbc.query("""
                SELECT * FROM creative_video_remake WHERE next_check_at<=CURRENT_TIMESTAMP
                  AND phase IN ('CREATING','PLANNING','REVIEW','CONFIRMING','SENDING','GENERATING','NEEDS_ATTENTION')
                ORDER BY next_check_at,created_at LIMIT 4
                """, this::task);
    }

    public boolean claim(Task task, String token) {
        return jdbc.update("""
                UPDATE creative_video_remake SET lease_token=?,next_check_at=?
                WHERE tenant_id=? AND id=? AND phase=? AND next_check_at<=CURRENT_TIMESTAMP
                """, token, Timestamp.from(Instant.now().plusSeconds(180)), task.tenant(), task.id(), task.phase()) == 1;
    }

    public boolean update(Task task, String token, String phase, String engine, String error, long delaySeconds) {
        return jdbc.update("""
                UPDATE creative_video_remake SET phase=?,engine_id=?,error_message=?,next_check_at=?,lease_token=NULL
                WHERE tenant_id=? AND id=? AND lease_token=?
                """, phase, engine, error, Timestamp.from(Instant.now().plusSeconds(delaySeconds)),
                task.tenant(), task.id(), token) == 1;
    }

    public void queueConfirmation(Task task, String confirmation) {
        jdbc.update("""
                UPDATE creative_video_remake SET phase='CONFIRMING',confirmation_json=?,next_check_at=CURRENT_TIMESTAMP,
                  lease_token=NULL,error_message=NULL
                WHERE tenant_id=? AND id=?
                """, confirmation, task.tenant(), task.id());
    }

    public void saved(Task task, String asset) {
        jdbc.update("UPDATE creative_video_remake SET asset_id=? WHERE tenant_id=? AND id=?",
                asset, task.tenant(), task.id());
    }

    private Task task(ResultSet row, int index) throws SQLException {
        return new Task(row.getString("tenant_id"), row.getString("id"), row.getString("actor_id"),
                row.getString("binding_id"), row.getString("product_name"), row.getString("engine_id"),
                row.getString("phase"), row.getString("request_json"), row.getString("confirmation_json"),
                row.getString("asset_id"), row.getString("error_message"), row.getString("lease_token"),
                row.getTimestamp("created_at").toInstant());
    }
}
