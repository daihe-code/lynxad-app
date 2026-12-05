package com.lynx.ad.modules.delivery.domain.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import java.util.*;

/** Compare to the original publication, not to a new review of a whole title pool. */
public final class PublishedEditTitles {
    // The saved original includes platform price quotes whose fetchedAt is an Instant.
    private static final ObjectMapper SNAPSHOT = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private PublishedEditTitles() {}

    public record Issue(String productId,String kind,int index,String message) {}
    private record Media(String product,String type,String mode,String video,String cover,String carousel,String audio,List<String> images) {
        static Media of(CreationState.Material m) {return new Media(m.productId,m.type,m.imageMode,m.videoAssetId,m.coverAssetId,m.carouselId,m.audioAssetId,m.imageAssetIds);}
    }
    public static CreationState original(CreationState state) {
        if(state.publishedEdit==null||state.publishedEdit.original==null||!state.publishedEdit.original.isObject())return null;
        return SNAPSHOT.convertValue(state.publishedEdit.original,CreationState.class);
    }
    private static Map<String,Media> bindings(CreationState s) {
        var result=new HashMap<String,Media>();
        for(var m:s.activeMaterials())result.put(m.id,Media.of(m));
        return result;
    }
    public static Set<String> retainedMedia(CreationState before,CreationState current) {
        if(before==null)return Set.of();
        var bindings=bindings(before);var result=new LinkedHashSet<String>();
        for(var m:current.activeMaterials())if(Objects.equals(bindings.get(m.id),Media.of(m)))result.add(m.id);
        return result;
    }
    public static boolean sameMediaAndProducts(CreationState before,CreationState current) {
        return products(before).equals(products(current))&&bindings(before).equals(bindings(current));
    }
    private static Set<String> products(CreationState s) {
        var result=new HashSet<String>();s.products.forEach(p->result.add(p.qcProductId()));return result;
    }

    public static List<Issue> issues(CreationState before,CreationState current) {
        if(before==null)return List.of();
        var result=new ArrayList<Issue>();var oldIds=products(before);
        for(var p:current.products) {
            var id=p.qcProductId();var old=oldIds.contains(id)?ProductTitlePool.of(before,id):new CreationState.TitlePool();
            var now=ProductTitlePool.of(current,id);
            var ordinary=rows(id,false,old.customTitles,now.customTitles);
            var cards=rows(id,true,old.cardTitles,now.cardTitles);
            result.addAll(ordinary);result.addAll(cards);
            if(unique(now)>30&&unique(now)>unique(old)) {
                addCapacityIssue(result,id,false,old.customTitles,now.customTitles);
                addCapacityIssue(result,id,true,old.cardTitles,now.cardTitles);
            }
        }
        return List.copyOf(result);
    }
    public static int unique(CreationState.TitlePool p) {
        var values=new HashSet<String>();p.customTitles.forEach(t->values.add(DeliveryInputPolicy.text(t)));
        p.cardTitles.forEach(t->values.add(DeliveryInputPolicy.text(t)));return values.size();
    }
    private static Map<String,Integer> counts(List<String> titles) {
        var counts=new HashMap<String,Integer>();titles.forEach(t->counts.merge(DeliveryInputPolicy.text(t),1,Integer::sum));return counts;
    }
    private static List<Integer> changed(List<String> old,List<String> next) {
        var remaining=counts(old);var changed=new ArrayList<Integer>();var samePosition=new BitSet();
        // Match untouched rows first, so copying the text of a later row flags the
        // edited row, not the original. Then allow deletions/moves without rechecking.
        for(int i=0;i<Math.min(old.size(),next.size());i++) {
            var value=DeliveryInputPolicy.text(next.get(i));
            if(value.equals(DeliveryInputPolicy.text(old.get(i)))){samePosition.set(i);remaining.merge(value,-1,Integer::sum);}
        }
        for(int i=0;i<next.size();i++)if(!samePosition.get(i)&&remaining.merge(DeliveryInputPolicy.text(next.get(i)),-1,Integer::sum)<0)changed.add(i);
        return changed;
    }
    private static void addCapacityIssue(List<Issue> issues,String product,boolean card,List<String> old,List<String> now) {
        var changed=changed(old,now);
        if(!changed.isEmpty())issues.add(new Issue(product,card?"CARD":"CUSTOM",changed.getLast(),"每个商品最多使用 30 条不同标题（包含商品卡标题）"));
    }
    public static List<Issue> rows(String product,boolean card,List<String> old,List<String> next) {
        var result=new ArrayList<Issue>();var counts=counts(next);String kind=card?"CARD":"CUSTOM";
        for(int index:changed(old,next)) {
            var title=DeliveryInputPolicy.text(next.get(index));
            String error=null;
            try {DeliveryInputPolicy.titles(List.of(title),false);}
            catch(BizException invalid) {error=invalid.getMessage();}
            if(error==null&&card&&title.length()>30)error="商品卡标题最多30字";
            if(error==null&&title.codePoints().anyMatch(Character::isISOControl))error="标题不能包含换行或控制字符";
            if(error==null&&counts.get(title)>1)error="当前类型已存在相同标题";
            if(error==null&&next.size()>DeliveryInputPolicy.RULES.customTitleMaximum()&&next.size()>old.size())error="该类型标题已达到平台上限";
            if(error!=null)result.add(new Issue(product,kind,index,error));
        }
        return result;
    }
    public static void requireValid(List<Issue> errors) {
        if(!errors.isEmpty()) {
            var row=errors.getFirst();
            throw new BizException(1503,("CARD".equals(row.kind())?"商品卡标题":"标题")+"第 "+(row.index()+1)+" 条："+row.message());
        }
    }
}
