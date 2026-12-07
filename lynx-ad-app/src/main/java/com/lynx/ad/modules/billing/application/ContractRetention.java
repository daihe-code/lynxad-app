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

/** A future allow-list, not an instruction to remove existing resources or write to the ad platform. */
@Service
public class ContractRetention {
    private static final String OCCUPIED="'ACTIVE','REVIEW_REQUIRED','MEMBER_SUSPENDED','RELEASING','HANDOFF_PENDING'";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public ContractRetention(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}

    public record Choice(List<String> accounts,List<String> members,List<String> spaces) {}
    public record Item(String id,String name,boolean required,String memberId,String spaceId) {}
    public record Options(Sku target,List<Item> accounts,List<Item> members,List<Item> spaces,Choice saved) {}

    Options options(String tenant,Sku target,Choice saved) {
        var accounts=jdbc.query("""
                SELECT b.id,a.account_name,a.advertiser_id,b.client_space_id,m.membership_id
                FROM ad_account_binding b LEFT JOIN oauth_account a ON a.id=b.id AND a.tenant_id=b.tenant_id
                LEFT JOIN tenant_member m ON m.tenant_id=b.tenant_id AND m.user_id=b.bound_user_id AND m.status='ACTIVE'
                WHERE b.tenant_id=? AND b.status IN (%s) ORDER BY b.id
                """.formatted(OCCUPIED),(r,i)->{
                    var name=r.getString(2);var advertiser=r.getString(3);
                    return new Item(r.getString(1),name!=null&&!name.isBlank()?name:advertiser!=null?advertiser:r.getString(1),
                            false,r.getString(5),r.getString(4));
                },tenant);
        var members=jdbc.query("""
                SELECT m.membership_id,m.member_role,u.phone FROM tenant_member m JOIN sys_user u ON u.id=m.user_id
                WHERE m.tenant_id=? AND m.status='ACTIVE' ORDER BY m.created_at,m.membership_id
                """,(r,i)->{
                    var phone=r.getString(3);boolean owner="OWNER".equals(r.getString(2));
                    return new Item(r.getString(1),owner?"工作空间所有者":phone==null?"团队成员": "成员 · "+phone.substring(Math.max(0,phone.length()-4)),
                            owner,null,null);
                },tenant);
        var spaces=jdbc.query("SELECT id,name,is_default FROM client_space WHERE tenant_id=? ORDER BY is_default DESC,name,id",
                (r,i)->new Item(r.getString(1),r.getString(2),r.getBoolean(3),null,null),tenant);
        return new Options(target,accounts,members,spaces,saved);
    }

    String validate(String tenant,Sku sku,Choice choice) {
        if(choice==null)throw new BizException(409,"请先选择下期保留的资源");
        var o=options(tenant,sku,null);
        var a=selected(choice.accounts,o.accounts,sku.accounts(),"广告账户");
        var m=selected(choice.members,o.members,sku.members(),"成员");
        var s=selected(choice.spaces,o.spaces,sku.spaces(),"客户空间");
        for(var item:o.accounts)if(a.contains(item.id)
                && (item.memberId!=null&&!m.contains(item.memberId)||item.spaceId!=null&&!s.contains(item.spaceId)))
            throw new BizException(409,"保留的广告账户须同时保留其当前责任人和客户空间，请调整选择");
        try {return json.writeValueAsString(new Choice(a.stream().sorted().toList(),m.stream().sorted().toList(),s.stream().sorted().toList()));}
        catch(IOException e){throw new IllegalStateException(e);}
    }

    boolean ready(String tenant,Sku sku,String stored) {
        if(stored==null)return true;
        var selection=decode(stored);
        var live=options(tenant,sku,null);
        return covers(selection.accounts,live.accounts)&&covers(selection.members,live.members)&&covers(selection.spaces,live.spaces);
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
            throw new BizException(409,"保留的"+label+"数量或标识不符合下期套餐");
        var ids=new HashSet<>(raw);
        if(ids.size()!=raw.size()||live.stream().filter(x->ids.contains(x.id)).count()!=ids.size()
                ||live.stream().anyMatch(x->x.required&&!ids.contains(x.id)))
            throw new BizException(409,"保留名单中的"+label+"已变化，或缺少必选项，请重新选择");
        return ids;
    }
}
