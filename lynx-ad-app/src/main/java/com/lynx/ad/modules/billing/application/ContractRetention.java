package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.ContractCatalog.Sku;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** A local allow-list. Never revokes OAuth, deletes history or writes to the ad platform. */
@Service
public class ContractRetention {
    private static final String OCCUPIED="'ACTIVE','REVIEW_REQUIRED','MEMBER_SUSPENDED','RELEASING','HANDOFF_PENDING'";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public ContractRetention(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties({"members","pause"}) // Accept old personal orders.
    public record Choice(List<String> accounts,List<String> spaces) {}
    private record Selection(List<String> accounts,List<String> spaces,List<String> pause) {}
    public record Item(String id,String name,boolean required,String spaceId,String advertiserId) {}
    public record Options(Sku target,List<Item> accounts,List<Item> spaces,Choice saved) {}

    Options options(String tenant,Sku target,Choice saved) {
        var accounts=jdbc.query("""
                SELECT b.id,a.account_name,a.advertiser_id,b.client_space_id,b.status
                FROM ad_account_binding b LEFT JOIN oauth_account a ON a.id=b.id AND a.tenant_id=b.tenant_id
                WHERE b.tenant_id=? AND b.status IN (%s) ORDER BY b.id
                """.formatted(OCCUPIED),(r,i)->{
                    var name=r.getString(2);var advertiser=r.getString(3);
                    return new Item(r.getString(1),name!=null&&!name.isBlank()?name:advertiser!=null?advertiser:r.getString(1),
                            !"ACTIVE".equals(r.getString(5)),r.getString(4),advertiser);
                },tenant);
        var spaces=jdbc.query("SELECT id,name,is_default FROM client_space WHERE tenant_id=? ORDER BY is_default DESC,name,id",
                (r,i)->new Item(r.getString(1),r.getString(2),r.getBoolean(3),null,null),tenant);
        return new Options(ContractCatalog.withAccountCapacity(target),accounts,spaces,saved);
    }

    String validate(String tenant,Sku sku,Choice choice) {
        if(choice==null)throw new BizException(409,"请先选择保留的千川账户");
        var o=options(tenant,sku,null);
        var a=selected(choice.accounts,o.accounts,o.target.accounts(),"广告账户");
        var s=selected(choice.spaces,o.spaces,sku.spaces(),"客户空间");
        for(var item:o.accounts)if(a.contains(item.id)
                && item.spaceId!=null&&!s.contains(item.spaceId))
            throw new BizException(409,"保留的广告账户须同时保留其所在的客户空间，请调整选择");
        try {return json.writeValueAsString(new Choice(a.stream().sorted().toList(),s.stream().sorted().toList()));}
        catch(IOException e){throw new IllegalStateException(e);}
    }

    boolean ready(String tenant,Sku sku,String stored) {
        if(stored==null)return true;
        var selection=decode(stored);
        var live=options(tenant,sku,null);
        return covers(selection.accounts,live.accounts)&&covers(selection.spaces,live.spaces);
    }

    String validateSwitch(String tenant,Sku sku,Choice keep) {
        var choice=decode(validate(tenant,sku,keep));
        var live=options(tenant,sku,null);
        if(!covers(choice.spaces,live.spaces))throw new BizException(409,"请先整理超出容量的客户空间");
        if(!live.accounts.isEmpty()&&choice.accounts.isEmpty())throw new BizException(409,"请至少选择一个要保留的千川账户");
        var pause=live.accounts.stream().map(Item::id).filter(id->!choice.accounts.contains(id)).sorted().toList();
        try{return json.writeValueAsString(new Selection(choice.accounts,choice.spaces,pause));}
        catch(IOException e){throw new IllegalStateException(e);}
    }

    boolean canApply(String tenant,Sku sku,String saved) {
        // Never silently suspend an account bound after the owner confirmed the list.
        try{return saved.equals(validateSwitch(tenant,sku,decode(saved)));}
        catch(BizException changed){return false;}
    }

    void applySwitch(String tenant,Sku sku,String saved) {
        if(!canApply(tenant,sku,saved))throw new BizException(409,"保留名单已变化，请重新核对");
        Selection decision;
        try{decision=json.readValue(saved,Selection.class);}
        catch(IOException e){throw new IllegalStateException(e);}
        for(String id:decision.pause)if(jdbc.update("""
                UPDATE ad_account_binding SET status='PLAN_PAUSED',binding_version=binding_version+1,updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND tenant_id=? AND status='ACTIVE'
                """,id,tenant)!=1)throw new BizException(409,"千川账户状态已变化，请重新核对");
    }

    Choice decode(String stored) {
        if(stored==null)return null;
        try{return json.readValue(stored,Choice.class);}
        catch(IOException e){throw new IllegalStateException("Invalid retained resource snapshot",e);}
    }

    private static boolean covers(List<String> selected,List<Item> live) {
        var ids=new HashSet<>(selected);
        return live.stream().allMatch(x->ids.contains(x.id));
    }
    private static Set<String> selected(List<String> raw,List<Item> live,int max,String label){
        if(raw==null||raw.size()>max||raw.stream().anyMatch(id->id==null||id.isBlank()||id.length()>36))
            throw new BizException(409,"保留的"+label+"数量或标识不符合目标套餐");
        var ids=new HashSet<>(raw);
        if(ids.size()!=raw.size()||live.stream().filter(x->ids.contains(x.id)).count()!=ids.size()
                ||live.stream().anyMatch(x->x.required&&!ids.contains(x.id)))
            throw new BizException(409,"保留名单中的"+label+"已变化，或缺少必选项，请重新选择");
        return ids;
    }
}
