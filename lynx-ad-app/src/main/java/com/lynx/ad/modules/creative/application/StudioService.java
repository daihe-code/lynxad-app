package com.lynx.ad.modules.creative.application;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.MediaCost;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.creative.infrastructure.persistence.StudioOrders;
import com.lynx.ad.modules.creative.infrastructure.persistence.StudioOrders.Order;
import com.lynx.ad.modules.delivery.domain.service.DeliveryInputPolicy;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class StudioService {
    private static final String ROOT="/api/v1/studio/jobs";
    private final CreationEngineClient engine;
    private final CreationQianchuanGateway catalog;
    private final AccountBindingRegistry bindings;
    private final GenerationCharges charges;
    private final StudioOrders orders;
    private final CreationAssetImporter importer;
    private final AssetUploadService assets;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    @Value("${lynx.studio.enabled:false}") private boolean enabled;
    @Value("${lynx.studio.tenants:}") private String tenants;
    public StudioService(CreationEngineClient engine, CreationQianchuanGateway catalog, AccountBindingRegistry bindings,
                         GenerationCharges charges, StudioOrders orders, CreationAssetImporter importer,
                         AssetUploadService assets, TransactionTemplate tx, ObjectMapper json) {
        this.engine=engine; this.catalog=catalog; this.bindings=bindings; this.charges=charges;
        this.orders=orders; this.importer=importer; this.assets=assets; this.tx=tx; this.json=json;
    }

    public record Start(String requestId,String binding,String aweme,String productId,String mode,String instruction,
                        String caseId,int seconds,boolean rights) {}
    public record Shot(int seconds,String visual,String voice) {}
    public record TemplateSearch(String binding,String aweme,String productId,String query,String vertical,
                                 String style,int page) {}
    public record Script(String title,List<Shot> shots) {}
    public record Selection(int choice,Script script) {}
    public record Estimate(String approval,int points,long expires) {}
    public record Accept(String approval,int points,boolean accepted) {}
    public record Scope(String tenant,String actor) {
        String query(){return "?store_id="+CreationEngineClient.query(tenant)+"&actor="+CreationEngineClient.query(actor);}
    }

    public boolean available(String tenant) {
        return enabled && Arrays.stream(tenants.split(",")).map(String::strip).anyMatch(t->t.equals("*")||t.equals(tenant));
    }
    private void admit(Scope s) {
        if(!available(s.tenant()))throw new BizException(403,"AI 创意工作台未开放");
    }
    private static BizException error(String message){return new BizException(1402,message);}
    private static long now(){return Instant.now().getEpochSecond();}
    private static String path(String id) {
        if(id==null||!id.matches("std_[a-f0-9]{32}"))throw error("创作任务编号无效");
        return ROOT+"/"+id;
    }
    private JsonNode read(String value) {
        try{return json.readTree(value);}catch(java.io.IOException ex){throw new IllegalStateException(ex);}
    }

    public JsonNode references(Scope s,String binding) {
        admit(s);
        charges.validatePlanningScope(s.tenant(),binding,s.actor());
        return engine.get("/api/v1/studio/references?store_id="+CreationEngineClient.query(s.tenant()));
    }

    public JsonNode templates(Scope s,TemplateSearch search) {
        admit(s);
        if(search.page()<1 || search.page()>1000 || Objects.toString(search.query(),"").length()>60 ||
                Objects.toString(search.vertical(),"").length()>50 || Objects.toString(search.style(),"").length()>40)
            throw error("请核对模板筛选条件");
        charges.validatePlanningScope(s.tenant(),search.binding(),s.actor());
        var item=product(s,search.binding(),search.aweme(),search.productId());
        var body=json.createObjectNode().put("name",item.path("name").asText())
                .put("category",item.path("category").asText()).put("query",Objects.toString(search.query(),""))
                .put("vertical",Objects.toString(search.vertical(),"")).put("style",Objects.toString(search.style(),""))
                .put("page",search.page());
        return engine.post("/api/v1/studio/templates",body);
    }
    public JsonNode history(Scope s,String binding) {
        admit(s);
        bindings.validate(bindings.executionScope(s.tenant(),binding,s.actor()));
        var result=engine.get(ROOT+s.query()+"&binding="+CreationEngineClient.query(binding));
        var items=result.path("items");
        var phases=orders.phases(s.tenant(),s.actor(),binding,items.findValuesAsText("id"));
        for(var item:items)if(item instanceof ObjectNode row)
            displayPhase(row,phases.get(row.path("id").asText()));
        return result;
    }
    private static void displayPhase(ObjectNode job,String order) {
        String phase=job.path("phase").asText();
        if("unverified".equals(order))job.put("phase","unverified");
        else if("rechecking".equals(order))job.put("phase","rechecking");
        else if("pending".equals(order)&&"ready".equals(phase))job.put("phase","queued");
        else if("succeeded".equals(phase)&&!"succeeded".equals(order))job.put("phase","settling");
        else if("uncertain".equals(phase)&&"running".equals(order))job.put("phase","settling");
    }
    private static boolean image(String url) {
        try {
            URI uri=URI.create(url);
            return url.length()<=4096 && url.startsWith("https://") && uri.getHost()!=null && uri.getUserInfo()==null
                    && uri.getFragment()==null && (uri.getPort()==-1||uri.getPort()==443);
        }catch(IllegalArgumentException invalid){return false;}
    }
    private ObjectNode product(Scope s,String binding,String aweme,String id) {
        if(aweme==null||aweme.isBlank()||id==null||id.isBlank())throw error("请选择商品");
        var row=catalog.selected(new TenantId(s.tenant()),binding,aweme,List.of(id)).stream()
                .filter(p->id.equals(p.qcProductId())).findFirst().orElseThrow(()->error("商品不可用，请重新选择"));
        var images=Stream.concat(Stream.ofNullable(row.imageUrl()),row.imageUrls().stream())
                .filter(StudioService::image).distinct().limit(4).toList();
        if(images.isEmpty())throw error("商品缺少可用图片");
        var item=json.createObjectNode().put("id",id).put("name",row.name()).put("category",Objects.toString(row.category(),""));
        item.set("images",json.valueToTree(images));
        return item;
    }
    private String evidence(ObjectNode product) {
        var copy=product.deepCopy();
        var images=copy.putArray("images");
        product.path("images").forEach(url->images.add(url.asText().split("\\?",2)[0]));
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(copy.toString().getBytes(StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
    public JsonNode start(Scope s,Start request) {
        admit(s);
        if(!request.rights())throw error("请先确认素材授权");
        if(request.requestId()==null||!request.requestId().matches("[a-f0-9]{32}") ||
                !Set.of(15,22,30).contains(request.seconds()) ||
                !Set.of("original","inspired","custom","clipcat").contains(Objects.toString(request.mode(),"")) ||
                ("clipcat".equals(request.mode()) != Objects.toString(request.caseId(),"").startsWith("cc:")))
            throw error("请核对创作参数");
        charges.requirePlanningAccess(s.tenant(),request.binding(),s.actor());
        var product=product(s,request.binding(),request.aweme(),request.productId());
        var body=json.createObjectNode().put("store_id",s.tenant()).put("actor",s.actor()).put("account_id",request.binding())
                .put("aweme",request.aweme()).put("request_id",request.requestId()).put("mode",request.mode())
                .put("instruction",Objects.toString(request.instruction(),"")).put("case_id",Objects.toString(request.caseId(),""))
                .put("rights",true).put("seconds",request.seconds()).put("evidence",evidence(product));
        body.set("product",product);
        var result=engine.post(ROOT,body);
        return json.createObjectNode().put("id",result.path("id").asText());
    }
    private ObjectNode remote(Scope s,String id) {
        var data=engine.get(path(id)+s.query());
        if(!(data instanceof ObjectNode item)||!id.equals(item.path("id").asText()))throw error("创作任务响应不匹配");
        return item;
    }
    public JsonNode detail(Scope s,String id) {
        admit(s);
        var job=remote(s,id);
        bindings.validate(bindings.executionScope(s.tenant(),job.path("binding").asText(),s.actor()));
        var order=orders.find(s.tenant(),s.actor(),id,false).orElse(null);
        displayPhase(job,order==null?null:order.phase());
        if(order==null||!"uncertain".equals(order.phase()))job.remove("canRecheck");
        if(order!=null) {
            if("quoted".equals(order.phase())&&"ready".equals(job.path("phase").asText())) {
                var payload=read(order.payload());
                job.putObject("selection").put("choice",payload.path("choice").asInt()).set("script",payload.path("script"));
                long expires=payload.path("expires").asLong();
                if(expires>now()+10)job.set("estimate",json.valueToTree(new Estimate(order.approval(),order.points(),expires)));
            }
            if(order.video()!=null)job.put("saved",true);
            if("succeeded".equals(order.phase())) {
                var receipt=charges.receipt(s.tenant(),order.charge());
                if(receipt!=null) {
                    job.put("settled",receipt.points());
                    job.put("billedSeconds",job.path("meter").path("output_seconds").asDouble());
                }
            }
            job.put("ceiling",order.points());
        }
        if(order==null||!"succeeded".equals(order.phase()))job.remove("delivery");
        job.remove(List.of("receipt","meter","approval","evidence"));
        return job;
    }
    static void validate(Script script,int seconds) {
        if(script==null||script.title()==null||script.title().strip().length()<10||script.title().length()>50||
           script.shots()==null||script.shots().size()<2||script.shots().size()>8)throw error("请检查标题及分镜");
        DeliveryInputPolicy.titles(List.of(script.title()),true);
        int total=0;
        for(var shot:script.shots()) {
            if(shot==null||shot.seconds()<1||shot.seconds()>30||shot.visual()==null||shot.visual().strip().length()<3||
                    shot.visual().length()>280||shot.voice()==null||shot.voice().length()>Math.min(100,5*shot.seconds()))
                throw error("请检查画面描述和每镜口播长度");
            total+=shot.seconds();
        }
        if(total!=seconds)throw error("分镜总时长与视频不一致");
    }
    public Estimate quote(Scope s,String id,Selection selection) {
        admit(s);
        var job=remote(s,id);
        if(!"ready".equals(job.path("phase").asText())||!job.path("ideas").has(selection.choice()))throw error("请选择待生成的创意");
        int seconds=job.path("seconds").asInt();
        validate(selection.script(),seconds);
        String model=job.path("model").asText(), binding=job.path("binding").asText();
        charges.requirePlanningAccess(s.tenant(),binding,s.actor());
        int points=MediaCost.video(model,720,BigDecimal.ZERO,BigDecimal.valueOf(seconds));
        String token=UUID.randomUUID().toString().replace("-","");
        long expires=now()+600;
        var payload=json.createObjectNode().put("store_id",s.tenant()).put("actor",s.actor()).put("account_id",binding)
                .put("evidence",job.path("evidence").asText()).put("approval",token).put("choice",selection.choice())
                .put("model",model).put("seconds",seconds).put("expires",expires).put("aweme",job.path("aweme").asText());
        payload.putObject("operator").put("user_id",s.actor());
        payload.set("script",json.valueToTree(selection.script()));
        engine.post(path(id)+"/validate",payload);
        var order=new Order(id,s.tenant(),s.actor(),binding,job.path("productId").asText(),token,payload.toString(),
                points,"quoted",selection.script().title().strip(),null,null);
        tx.executeWithoutResult(status->orders.quote(order));
        return new Estimate(token,points,expires);
    }

    private Order owned(Scope s,String id,boolean lock) {
        return orders.find(s.tenant(),s.actor(),id,lock).orElseThrow(()->error("请重新核对创意"));
    }
    public void confirm(Scope s,String id,Accept accept) {
        admit(s);
        var initial=owned(s,id,false);
        if(!accept.accepted()||!initial.approval().equals(accept.approval())||initial.points()!=accept.points())
            throw error("创意版本或积分用量已变化");
        if(!"quoted".equals(initial.phase()))return;
        var job=remote(s,id);
        charges.requirePlanningAccess(s.tenant(),initial.binding(),s.actor());
        var current=product(s,initial.binding(),job.path("aweme").asText(),initial.product());
        if(!"ready".equals(job.path("phase").asText())||!evidence(current).equals(job.path("evidence").asText()))
            throw error("商品或创意已发生变化，请重新策划");
        tx.executeWithoutResult(status->{
            var o=owned(s,id,true);
            if(!o.approval().equals(accept.approval()))throw error("请确认最新版本");
            if(!"quoted".equals(o.phase()))return;
            var payload=read(o.payload());
            if(payload.path("expires").asLong()<=now()+10)throw error("报价已过期，请重新核对");
            var units=Map.of(MediaCost.HAPPY,o.points());
            charges.beginDelivery(o.tenant(),o.charge(),o.binding(),o.actor(),units);
            var held=charges.quote(o.tenant(),o.charge());
            if(held==null||!held.requested().equals(units)||held.total().intValueExact()!=o.points())
                throw error("报价已变化，请重新核对");
            orders.change(o,"pending");
        });
    }

    public void recheck(Scope s,String id) {
        admit(s);
        var o=owned(s,id,false);
        if("rechecking".equals(o.phase()))return;
        if(!"uncertain".equals(o.phase()))throw error("当前任务无需重新核对");
        var job=remote(s,id);
        if(!job.path("canRecheck").asBoolean() || !o.approval().equals(job.path("approval").asText())
                || !o.binding().equals(job.path("binding").asText()))throw error("原任务无法自动核对");
        charges.validate(o.tenant(),o.charge());
        orders.change(o,"rechecking");
    }

    public void cancel(Scope s,String id) {
        admit(s);
        var job=remote(s,id);
        bindings.validate(bindings.executionScope(s.tenant(),job.path("binding").asText(),s.actor()));
        engine.post(path(id)+"/cancel"+s.query(),Map.of("store_id",s.tenant()));
    }

    @Scheduled(fixedDelay=3500,scheduler="studioScheduler")
    public void reconcile() {
        for(var o:orders.due(now())) {
            if(!orders.claim(o,now()))continue;
            try { advance(o); }
            catch(RuntimeException failure) {
                org.slf4j.LoggerFactory.getLogger(StudioService.class).warn("Studio reconcile {}: {}",o.job(),failure.getClass().getSimpleName());
            }
        }
    }

    void advance(Order order) {
        var job=remote(new Scope(order.tenant(),order.actor()),order.job());
        String phase=job.path("phase").asText();
        var payload=read(order.payload());
        if("pending".equals(order.phase())&&"ready".equals(phase)) {
            if(payload.path("expires").asLong()<=now()) {
                // Seal the engine row first; a late confirmation cannot race a released reservation.
                engine.post(path(order.job())+"/cancel?store_id="+CreationEngineClient.query(order.tenant())+
                        "&actor="+CreationEngineClient.query(order.actor()),Map.of("store_id",order.tenant()));
            } else {
                charges.validate(order.tenant(),order.charge());
                engine.post(path(order.job())+"/confirm",payload);
                orders.change(order,"running");
            }
            return;
        }
        if(!"cancelled".equals(phase) && (!order.approval().equals(job.path("approval").asText())
                || !order.binding().equals(job.path("binding").asText())))throw error("任务回执不匹配");
        if("rechecking".equals(order.phase()) && "uncertain".equals(phase) && job.path("canRecheck").asBoolean()) {
            engine.post(path(order.job())+"/recheck",Map.of("store_id",order.tenant(),"actor",order.actor(),
                    "account_id",order.binding(),"approval",order.approval(),"operator",Map.of("user_id",order.actor())));
            orders.change(order,"running");
        } else if(Set.of("failed","review","cancelled").contains(phase)) {
            tx.executeWithoutResult(status->{
                if(orders.change(order,phase))charges.finish(order.tenant(),order.charge(),Map.of());
            });
        } else if("succeeded".equals(phase)) {
            var held=charges.quote(order.tenant(),order.charge());
            var meter=job.path("meter");
            var measured=held==null?null:MediaCost.measured(json.createArrayNode().add(meter),payload.path("model").asText(),
                    720,1,false,held.rateVersion());
            if(measured==null || !meter.path("task_id").asText().equals(job.path("receipt").asText())
                    || !held.requested().equals(Map.of(MediaCost.HAPPY,order.points()))
                    || held.total().compareTo(BigDecimal.valueOf(order.points()))!=0
                    || payload.path("seconds").asInt()!=job.path("seconds").asInt()
                    || Math.abs(meter.path("output_seconds").asDouble()-payload.path("seconds").asInt())>0.3
                    || measured>order.points() || measured<=0) {
                orders.change(order,"unverified");
                return;
            }
            tx.executeWithoutResult(status->{
                if(!orders.change(order,"succeeded"))return;
                charges.finishMeasured(order.tenant(),order.charge(),
                        new GenerationCharges.MeasuredUsage(Map.of(MediaCost.HAPPY,measured),List.of()));
                var settled=charges.receipt(order.tenant(),order.charge());
                if(settled==null||settled.points().compareTo(BigDecimal.valueOf(measured))!=0)
                    throw error("积分结算回执待确认");
            });
        } else if("uncertain".equals(phase))orders.change(order,"uncertain");
        else orders.change(order,"running");
    }

    public record SavedFilm(String binding,String aweme,String product,String video,String cover,String title) {}

    public SavedFilm savedFilm(Scope s,String id) {
        admit(s);
        var o=owned(s,id,false);
        if(!"succeeded".equals(o.phase())||o.video()==null||o.cover()==null)throw error("请先保存成片");
        bindings.validatePaid(bindings.executionScope(s.tenant(),o.binding(),s.actor()));
        String aweme=read(o.payload()).path("aweme").asText("");
        if(aweme.isBlank())aweme=remote(s,id).path("aweme").asText("");
        if(aweme.isBlank())throw error("未能核对创作时的抖音号");
        return new SavedFilm(o.binding(),aweme,o.product(),o.video(),o.cover(),o.title());
    }

    public String save(Scope s,String id,int coverIndex) {
        admit(s);
        var o=owned(s,id,false);
        if(!"succeeded".equals(o.phase()))throw error("成片尚未验收或计量待核对");
        var scope=bindings.executionScope(s.tenant(),o.binding(),s.actor());
        bindings.validatePaid(scope);
        if(o.video()!=null)return o.video();
        if(coverIndex<0||coverIndex>2)throw error("请选择有效封面");
        engine.post(path(id)+"/select-cover"+s.query()+"&index="+coverIndex,Map.of("store_id",s.tenant()));
        var tenant=new TenantId(s.tenant());
        var actor=new UserId(s.actor());
        String cover=importer.reference(tenant,actor,o.charge()+":cover",id,id,"COVER","IMAGE",null,true);
        String video=importer.reference(tenant,actor,o.charge()+":video",id,id,"VIDEO","VIDEO",null,false);
        bindings.validatePaid(scope);
        assets.attachPreview(tenant,video,cover);
        assets.ensureTarget(tenant,video,o.binding());
        orders.saved(o,video,cover);
        return video;
    }
}
