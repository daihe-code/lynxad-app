package com.lynx.ad.modules.creative.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class StudioOrders {
    private final JdbcTemplate db;
    public StudioOrders(JdbcTemplate db) { this.db = db; }

    public record Order(String job, String tenant, String actor, String binding, String product, String approval,
                        String payload, int points, String phase, String title, String video, String cover) {
        public String charge() { return "studio:" + job; }
    }

    private static final org.springframework.jdbc.core.RowMapper<Order> ROW = (r,i) -> new Order(
            r.getString("job_id"),r.getString("tenant_id"),r.getString("actor_id"),r.getString("binding_id"),
            r.getString("product_id"),r.getString("approval"),r.getString("payload"),r.getInt("points"),
            r.getString("phase"),r.getString("title"),r.getString("video_asset"),r.getString("cover_asset"));

    public Optional<Order> find(String tenant,String actor,String job,boolean lock) {
        return db.query("SELECT * FROM creative_studio_order WHERE tenant_id=? AND actor_id=? AND job_id=?"
                + (lock?" FOR UPDATE":""),ROW,tenant,actor,job).stream().findFirst();
    }

    public Optional<Order> byVideo(String tenant,String video) {
        return db.query("SELECT * FROM creative_studio_order WHERE tenant_id=? AND video_asset=?",
                ROW,tenant,video).stream().findFirst();
    }

    public void quote(Order order) {
        db.queryForList("SELECT id FROM sys_tenant WHERE id=? FOR UPDATE",String.class,order.tenant());
        var old=find(order.tenant(),order.actor(),order.job(),true);
        if(old.isPresent()) {
            if(!old.get().phase().equals("quoted"))throw new com.lynx.ad.common.exception.BizException(1404,"该创意已经提交");
            db.update("DELETE FROM creative_studio_order WHERE job_id=? AND phase='quoted'",order.job());
        }
        db.update("""
                INSERT INTO creative_studio_order(job_id,tenant_id,actor_id,binding_id,product_id,approval,payload,points,phase,title)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """,order.job(),order.tenant(),order.actor(),order.binding(),order.product(),order.approval(),
                order.payload(),order.points(),order.phase(),order.title());
    }

    public List<Order> due(long now) {
        return db.query("""
                SELECT * FROM creative_studio_order WHERE phase IN ('pending','running') AND next_check<=?
                ORDER BY next_check LIMIT 12
                """,ROW,now);
    }

    public boolean claim(Order o,long now) {
        return db.update("UPDATE creative_studio_order SET next_check=? WHERE job_id=? AND phase=? AND next_check<=?",
                now+120,o.job(),o.phase(),now)==1;
    }

    public boolean change(Order o,String phase) {
        return db.update("""
                UPDATE creative_studio_order SET phase=?,next_check=? WHERE job_id=? AND approval=? AND phase=?
                """,phase,java.time.Instant.now().getEpochSecond()+4,o.job(),o.approval(),o.phase())==1;
    }

    public void saved(Order o,String video,String cover) {
        db.update("UPDATE creative_studio_order SET video_asset=?,cover_asset=? WHERE job_id=? AND phase='succeeded'",
                video,cover,o.job());
    }
}
