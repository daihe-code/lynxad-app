package com.lynx.ad.modules.creative.infrastructure.adapter;

import com.fasterxml.jackson.databind.*;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Calls LynxAd-ai-engine capability APIs, rather than individual model providers. */
@Component
public class CreationEngineClient {
    private final LynxAdProperties properties;
    private final ObjectMapper json;
    private final String apiKey;
    @Value("${lynx.delivery.plan-first-generation-key:}") private String planFirstGenerationKey="";
    @Value("${lynx.delivery.plan-first-generation-enabled:false}") private boolean planFirstGenerationEnabled;
    public boolean plannedGenerationEnabled(){return planFirstGenerationEnabled&&planFirstGenerationKey.strip().length()>=32;}
    private com.lynx.ad.modules.identity.application.EngineExecutionTickets executionTickets;
    @org.springframework.beans.factory.annotation.Autowired public void executionTickets(com.lynx.ad.modules.identity.application.EngineExecutionTickets value) { executionTickets=value; }
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    public CreationEngineClient(LynxAdProperties properties,ObjectMapper json,
            @Value("${lynx.ad.monitoring.engine-api-key:}") String apiKey){this.properties=properties;this.json=json;this.apiKey=apiKey;}
    public JsonNode post(String path,Object payload){
        if(payload instanceof java.util.Map<?,?> body && (!body.containsKey("store_id") || body.get("store_id")==null || body.get("store_id").toString().isBlank()))throw new BizException(8002,"应用调用引擎必须指定真实租户");
        return exchange(path,payload);
    }
    public JsonNode get(String path){return exchange(path,null);}

    public static String materialGeneratedAt(JsonNode item) {
        var detail=item.path("detail");
        if(!"succeeded".equals(item.path("status").asText()) || detail.path("preview_only").asBoolean()
                || "product_reference".equals(detail.path("delivery_source").asText()))return null;
        // A revision is created on submission and updated on completion. A regular
        // material is created when saved; later metadata changes are not a new generation.
        String field=detail.path("revision_id").asText("").isBlank()?"created_at":"updated_at";
        try {
            Instant time=Instant.parse(detail.path(field).asText(""));
            return time.isAfter(Instant.EPOCH)?time.toString():null;
        } catch(DateTimeParseException invalid) {return null;}
    }
    private static final String RECONCILE="/api/v1/capabilities/generation/jobs/plan-first/reconcile";
    public JsonNode reconcileSubmission(java.util.Map<String,Object> payload) {
        return exchange(RECONCILE,payload,false,Duration.ofSeconds(7));
    }
    public JsonNode find(String path){return exchange(path,null,true);}
    public JsonNode findForCheck(String path){return exchange(path,null,true,Duration.ofSeconds(7));}
    /** Bind a previously empty plan without changing its task id or execution scope. */
    public JsonNode confirmPlanProducts(String tenant,String account,String task,int version,
                                        java.util.List<java.util.Map<String,Object>> products) {
        var body=java.util.Map.of("store_id",tenant,"account_id",account,"ai_plan_task_id",task,
                "expected_version",version,"products",products);
        return exchange("/api/v1/plan-tasks/"+query(task)+"/products",body,false,Duration.ofSeconds(10),"PUT");
    }
    public JsonNode remake(String method, String path, Object payload) {
        try {
            var request = HttpRequest.newBuilder(URI.create(base()+"/api/v1/replication/product"+path))
                    .timeout(Duration.ofSeconds(path.endsWith("/finish") ? 150 : 12))
                    .header("Accept","application/json").header("X-LynxAd-Caller","lynxad-app");
            if (apiKey != null && !apiKey.isBlank()) request.header("X-API-Key",apiKey);
            var body = HttpRequest.BodyPublishers.noBody();
            if (payload instanceof byte[] bytes) {
                request.header("Content-Type","application/octet-stream");
                body = HttpRequest.BodyPublishers.ofByteArray(bytes);
            } else if (payload != null) {
                request.header("Content-Type","application/json");
                body = HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload),StandardCharsets.UTF_8);
            }
            var result = http.send(request.method(method,body).build(),HttpResponse.BodyHandlers.ofByteArray());
            if (result.statusCode() < 200 || result.statusCode() >= 300)
                throw new RemakeEngineError(result.statusCode());
            return json.readTree(result.body());
        } catch (RemakeEngineError ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RemakeEngineError(503);
        } catch (Exception ex) {
            throw new RemakeEngineError(503);
        }
    }
    public static class RemakeEngineError extends BizException {
        private final int status;
        public RemakeEngineError(int status) {
            super(8002, switch (status) {
                case 404 -> "复刻任务或素材不可用";
                case 409 -> "复刻数据已变更，请刷新后核对";
                case 422 -> "复刻素材或分镜不符合要求，请核对格式、商品图和分镜内容";
                case 429 -> "复刻任务较多，请稍后重试";
                default -> "复刻服务暂不可用，请稍后重试";
            });
            this.status = status;
        }
        public int status() { return status; }
        public boolean inputRejected() { return status == 400 || status == 404 || status == 409 || status == 422; }
    }
    public String base(){String base=properties.getAi().getReview().getBaseUrl();if(base==null||base.isBlank())throw new BizException(8001,"LynxAd-ai-engine 地址未配置");return base.replaceAll("/+$","");}
    private JsonNode exchange(String path,Object payload){
        return exchange(path,payload,false);
    }
    private JsonNode exchange(String path,Object payload,boolean missingAllowed){
        return exchange(path,payload,missingAllowed,Duration.ofSeconds(240));
    }
    private JsonNode exchange(String path,Object payload,boolean missingAllowed,Duration timeout){
        return exchange(path,payload,missingAllowed,timeout,"POST");
    }
    private JsonNode exchange(String path,Object payload,boolean missingAllowed,Duration timeout,String method){
        try {
            var req=HttpRequest.newBuilder(URI.create(base()+path)).timeout(timeout).header("Accept","application/json").header("X-LynxAd-Caller","lynxad-app");
            if(apiKey!=null&&!apiKey.isBlank())req.header("X-API-Key",apiKey);
            if(path.startsWith("/api/v1/studio/") || payload!=null&&(path.equals("/api/v1/capabilities/generation/jobs/plan-first")||path.equals(RECONCILE)||path.endsWith("/render-budget"))) {
                var key=planFirstGenerationKey.strip();
                if(key.length()<32)throw new BizException(8001,"规划计费服务未配置");
                req.header("X-LynxAd-Render-Authorization",key);
            }
            if(payload!=null&&(path.equals("/api/v1/capabilities/generation/jobs")
                    ||path.equals("/api/v1/capabilities/generation/materials/additions"))&&planFirstGenerationKey.strip().length()>=32)
                req.header("X-LynxAd-Render-Authorization",planFirstGenerationKey.strip());
            String ticket=null;
            if(payload!=null&&executionTickets!=null) {
                ticket=executionTickets.header(json.valueToTree(payload));
                if(ticket!=null)req.header("X-Workspace-Execution",ticket);
            }
            if(payload==null)req.GET();else req.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload),StandardCharsets.UTF_8));
            var response=http.send(req.build(),HttpResponse.BodyHandlers.ofByteArray());
            if(missingAllowed&&response.statusCode()==404)return null;
            if(response.statusCode()<200||response.statusCode()>=300) throw new BizException(payload!=null&&(response.statusCode()>=500||response.statusCode()<400||response.statusCode()==408)?8003:8002,"AI 引擎请求异常（HTTP "+response.statusCode()+"），请检查任务状态与引擎配置");
            if(response.body().length>8*1024*1024)throw new BizException(payload==null?8002:8003,"AI 引擎响应超出限制，已提交请求时请核查结果");
            var parsed=json.readTree(response.body());
            if(executionTickets!=null&&"/api/v1/plan-tasks".equals(path))executionTickets.remember(ticket,parsed);
            return parsed;
        }catch(BizException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new BizException(payload==null?8002:8003,"AI 引擎请求中断，提交结果待确认");}
        catch(Exception e){throw new BizException(payload==null?8002:8003,"AI 引擎连接失败或响应超时；已提交任务时请先查询状态");}
    }
    public static String query(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8);}
}
