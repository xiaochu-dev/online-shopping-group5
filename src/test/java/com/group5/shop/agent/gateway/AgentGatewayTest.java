package com.group5.shop.agent.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.*;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:sqlite::memory:", "agent.api-key=test-only",
        "shop.agent.public-base-url=https://group5.example.com/", "deepseek.api-key=local-stub-only"})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentGatewayTest {
    static final String CHAT = "/api/agent/chat";
    static final String BODY = """
            {"session_id":"private-session","question":"那可以刻字吗？","context":{"product_id":"P-501",
            "history":[{"role":"user","content":"我想买黑色款"},{"role":"assistant","content":"需要多大容量？"}]}}
            """;
    static final AtomicInteger calls = new AtomicInteger();
    static volatile String sent;
    static volatile String authorization;
    static volatile int httpStatus;
    static volatile String response;

    @TestConfiguration
    static class LocalServer {
        @Bean(destroyMethod = "stop") Server stub() throws Exception {
            return new Server();
        }
        @Bean @Primary DeepSeekClient localModel(ObjectMapper mapper, Server stub) {
            return new DeepSeekClient(mapper, "local-stub-only", "deepseek-flash", stub.uri(), Duration.ofSeconds(3));
        }
        @Bean Probe probe(JdbcTemplate db) { return new Probe(db); }
    }

    static class Server {
        final HttpServer server;
        Server() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/chat/completions", exchange -> {
                try (exchange) {
                    calls.incrementAndGet();
                    sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    authorization = exchange.getRequestHeaders().getFirst("Authorization");
                    if (sent.contains("测试等待")) {
                        try { Thread.sleep(350); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                    byte[] data = response.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(httpStatus, data.length);
                    exchange.getResponseBody().write(data);
                }
            });
            server.start();
        }
        URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions"); }
        public void stop() { server.stop(0); }
    }

    // 不随生产包发布。模拟组员的写接口，检验事务、状态码和回放。
    @TestComponent
    @RestController
    static class Probe {
        private final JdbcTemplate db;
        Probe(JdbcTemplate db) { this.db = db; }
        @PostMapping("/checkout_sessions/probe")
        ResponseEntity<?> create(@RequestBody Map<String,String> payload) {
            db.update("INSERT INTO gateway_probe(value) VALUES(?)", payload.get("v"));
            if (payload.containsKey("fail")) throw new AgentFailure(409,"STOCK_NOT_ENOUGH","库存不足","$.quantity");
            return ResponseEntity.status(201).body(Map.of("id", UUID.randomUUID().toString()));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;
    @Autowired Server stub;

    @BeforeAll void seed() {
        db.execute("CREATE TABLE gateway_probe (value TEXT)");
        db.update("""
                INSERT INTO product(id,seller_id,category_id,name,description,price_cents,stock,status,published_at,updated_at)
                VALUES(501,1,401,'黑色保温杯','<p>500ml，316不锈钢</p>',8900,5,'on_sale',1,1),
                      (502,1,401,'已下架杯子','内部资料',9900,0,'off_shelf',1,1),
                      (503,1,401,'已售罄杯子','空库存',9900,0,'on_sale',1,1),
                      (504,1,401,'远山保温杯 450mL · 松石绿','304 不锈钢双层内胆。免费刻 8 个汉字，多等 2 个工作日。另一款为 600mL。',8990,6,'on_sale',1,1)
                """);
    }
    @BeforeEach void reset() {
        calls.set(0);
        httpStatus = 200;
        response = "{\"choices\":[{\"message\":{\"content\":\"未注明刻字服务，请联系卖家确认。\"}}]}";
    }

    static String uuid() { return UUID.randomUUID().toString(); }
    static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder b) {
        return b.header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19");
    }
    static MockHttpServletRequestBuilder send(String url, String key, String body) {
        return auth(post(url)).header("Idempotency-Key",key).contentType("application/json").content(body);
    }

    @Test void discoveryListsPublicEndpoints() throws Exception {
        mvc.perform(auth(get("/.well-known/acp.json"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.protocol.supported_versions[0]").value("2026-11-19"))
                .andExpect(jsonPath("$.endpoints.product_feed").value("https://group5.example.com/api/agent/feed"))
                .andExpect(jsonPath("$.endpoints.carts").value("https://group5.example.com/carts"))
                .andExpect(jsonPath("$.endpoints.checkout_sessions").value("https://group5.example.com/checkout_sessions"))
                .andExpect(jsonPath("$.capabilities.services").value(org.hamcrest.Matchers.containsInAnyOrder(
                        "product_feed", "carts", "checkout", "agent")))
                .andExpect(jsonPath("$.endpoints.agent").value("https://group5.example.com/api/agent/chat"));
    }

    @Test void allAgentPathsRequireToken() throws Exception {
        for (String url : List.of("/.well-known/acp.json",CHAT,"/api/agent/feed","/carts","/carts/abc",
                "/checkout_sessions","/checkout_sessions/abc/complete")) {
            mvc.perform(get(url)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.type").value("invalid_request"))
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
        mvc.perform(get("/.well-known/acp.json").header("Authorization","Bearer wrong"))
                .andExpect(status().isUnauthorized());
    }

    @Test void oldWebStoreStillAccessible() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk());
    }

    @Test void versionAndUuidAreMandatory() throws Exception {
        mvc.perform(get("/.well-known/acp.json").header("Authorization","Bearer test-only"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.param").value("$.headers.API-Version"));
        mvc.perform(auth(post(CHAT))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.param").value("Idempotency-Key"));
        mvc.perform(send(CHAT,"00000000-0000-1000-8000-000000000000", BODY))
                .andExpect(status().isBadRequest());
    }

    @Test void catalogAndHistoryReachOnlyLocalStub() throws Exception {
        mvc.perform(send(CHAT,uuid(),BODY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("未注明刻字服务，请联系卖家确认。"))
                .andExpect(jsonPath("$.products[0]").value("P-501"));
        assertThat(authorization).isEqualTo("Bearer local-stub-only");
        assertThat(sent).contains("我想买黑色款","黑色保温杯","316不锈钢","8900","deepseek-flash")
                .doesNotContain("private-session","test-only","<p>","sellerId","password");
    }

    @Test void policyQuestionsNeedNoProduct() throws Exception {
        mvc.perform(send(CHAT,uuid(),"{\"session_id\":\"a\",\"question\":\"如何申请退货？\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.products").isEmpty());
        assertThat(sent).contains("交易完成后","如何申请退货");
    }

    @Test void rejectsInvisibleProducts() throws Exception {
        for (String id : List.of("P-502","P-503","P-999","P-invalid")) {
            mvc.perform(send(CHAT,uuid(),BODY.replace("P-501",id))).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"));
        }
        assertThat(calls).hasValue(0);
    }

    @Test void validatesJsonAndHistory() throws Exception {
        for (String body : List.of("{","{}",BODY.replace("user","system"),BODY.replace("那可以刻字吗？"," "))) {
            mvc.perform(send(CHAT,uuid(),body)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_PARAMS"));
        }
        assertThat(calls).hasValue(0);
    }

    @Test void replayAndConflict() throws Exception {
        String key = uuid();
        var first = mvc.perform(send(CHAT,key,BODY)).andExpect(status().isOk()).andReturn().getResponse();
        mvc.perform(send(CHAT,key,BODY)).andExpect(header().string("Idempotent-Replayed","true"))
                .andExpect(content().bytes(first.getContentAsByteArray()));
        mvc.perform(send(CHAT,key,BODY.replace("刻字","定制"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("request_not_idempotent"))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(calls).hasValue(1);
    }

    @Test void invalidVersionsAreReportedBeforeAnyOperation() throws Exception {
        for (String url : List.of(CHAT, "/carts", "/checkout_sessions", "/api/agent/feed", AgentDiscovery.DOCUMENT)) {
            mvc.perform(post(url).header("Authorization", "Bearer test-only").header("API-Version", "2026-01-01"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.type").value("invalid_request"))
                    .andExpect(jsonPath("$.code").value("INVALID_PARAMS"))
                    .andExpect(jsonPath("$.param").value("$.headers.API-Version"))
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }
        assertThat(calls).hasValue(0);
    }

    @Test void chatAndActualCartMayReuseOneUuidIndependently() throws Exception {
        String key = uuid();
        String item = "{\"line_items\":[{\"id\":\"501\",\"quantity\":2}]}";
        int before = db.queryForObject("select count(*) from agent_cart", Integer.class);
        var chat = mvc.perform(send(CHAT, key, BODY)).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Idempotent-Replayed")).andReturn().getResponse();
        var cart = mvc.perform(send("/carts", key, item)).andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andExpect(jsonPath("$.line_items[0].quantity").value(2)).andReturn().getResponse();
        mvc.perform(send("/carts", key, item)).andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed","true"))
                .andExpect(content().bytes(cart.getContentAsByteArray()));
        mvc.perform(send(CHAT, key.toUpperCase(Locale.ROOT), BODY)).andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed","true"))
                .andExpect(content().bytes(chat.getContentAsByteArray()));
        mvc.perform(send("/carts", key, item.replace(":2",":3"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(db.queryForObject("select count(*) from agent_cart", Integer.class)).isEqualTo(before + 1);
        assertThat(db.queryForObject("select stock from product where id=501", Integer.class)).isEqualTo(5);
        assertThat(calls).hasValue(1);
    }

    @Test void noReplayWithoutAuthenticationOrCorrectVersion() throws Exception {
        String key = uuid();
        mvc.perform(send(CHAT, key, BODY)).andExpect(status().isOk());
        mvc.perform(post(CHAT).header("Idempotency-Key", key).contentType("application/json").content(BODY))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.answer").doesNotExist());
        mvc.perform(post(CHAT).header("Authorization","Bearer test-only").header("Idempotency-Key",key)
                        .contentType("application/json").content(BODY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.answer").doesNotExist());
        assertThat(calls).hasValue(1);
    }

    @Test void successfulResponsesFromTheOldDatabaseStayReplayable() throws Exception {
        String key = uuid();
        byte[] answer = "{\"answer\":\"历史答复\",\"products\":[\"P-501\"]}".getBytes(StandardCharsets.UTF_8);
        var hash = java.security.MessageDigest.getInstance("SHA-256");
        hash.update((CHAT + "?").getBytes(StandardCharsets.UTF_8));
        hash.update((byte) 0);
        String fingerprint = HexFormat.of().formatHex(hash.digest(BODY.getBytes(StandardCharsets.UTF_8)));
        db.update("insert into agent_replay(request_key,fingerprint,http_status,response_body,created_at) values(?,?,?,?,?)",
                key, fingerprint, 200, answer, 1);
        mvc.perform(send(CHAT,key,BODY)).andExpect(status().isOk()).andExpect(content().bytes(answer))
                .andExpect(header().string("Idempotent-Replayed","true"));
        mvc.perform(send(CHAT,key,BODY.replace("刻字","新问题"))).andExpect(status().isConflict());
        assertThat(calls).hasValue(0);
    }

    @Test void retriedQuestionRecoversAfterModelFailure() throws Exception {
        String key = uuid();
        String good = response;
        httpStatus = 503;
        response = "upstream-private-error";
        var failure = mvc.perform(send(CHAT, key, BODY)).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("MODEL_UNAVAILABLE")).andReturn().getResponse();
        assertThat(failure.getContentAsString()).doesNotContain("upstream-private-error", "local-stub-only");
        response = good;
        httpStatus = 200;
        mvc.perform(send(CHAT, key, BODY)).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));
        mvc.perform(send(CHAT, key, BODY)).andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed","true"));
        assertThat(calls).hasValue(2);
    }

    @Test void wrongScalarTypeAndBadHistoryReportExactFields() throws Exception {
        invalidField(BODY.replace("\"那可以刻字吗？\"", "123"), "$.question");
        invalidField(BODY.replace("\"private-session\"", "true"), "$.session_id");
        invalidField(BODY.replace("\"P-501\"", "501"), "$.context.product_id");
        invalidField(BODY.replace("那可以刻字吗？", " "), "$.question");
        invalidField(BODY.replace("那可以刻字吗？", "字".repeat(1001)), "$.question");
        invalidField(BODY.replace("\"user\"", "\"system\""), "$.context.history[0].role");
        invalidField(BODY.replace("需要多大容量？", " "), "$.context.history[1].content");
        var turns = Collections.nCopies(13, Map.of("role","user","content","有货吗"));
        invalidField(mapper.writeValueAsString(Map.of("question","有货吗","session_id","s",
                "context",Map.of("history",turns))), "$.context.history");
        assertThat(calls).hasValue(0);
    }

    private void invalidField(String body, String field) throws Exception {
        mvc.perform(send(CHAT,uuid(),body)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMS"))
                .andExpect(jsonPath("$.param").value(field));
    }

    @Test void feedProductFactsAndFollowUpStaySeparateFromPolicyAndPrivateFields() throws Exception {
        var feed = mvc.perform(auth(get("/api/agent/feed"))).andExpect(status().isOk())
                .andReturn().getResponse();
        var rows = mapper.readTree(feed.getContentAsByteArray()).path("products");
        String productId = rows.findValuesAsText("id").stream().filter("504"::equals).findFirst().orElseThrow();
        String question = "那要多等多久？";
        var turns = List.of(Map.of("role", "user","content","可以刻几个字？"),
                Map.of("role","assistant","content","可免费刻 8 个汉字。"));
        String json = mapper.writeValueAsString(Map.of("session_id","do-not-send-session","question",question,
                "buyer",Map.of("name","do-not-send-buyer"),
                "context",Map.of("history",turns,"product_id",productId)));
        response = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"定制需多等 2 个工作日。\"}}]}";
        mvc.perform(send(CHAT,uuid(),json)).andExpect(status().isOk())
                .andExpect(jsonPath("$.products[0]").value("504"))
                .andExpect(jsonPath("$.answer").value("定制需多等 2 个工作日。"));
        var messages = mapper.readTree(sent).path("messages");
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).path("role").asText()).isEqualTo("system");
        assertThat(messages.get(0).path("content").asText()).contains("Web", "定制", "已结束订单", "无法确认")
                .doesNotContain("450mL","8 个汉字",question);
        var facts = mapper.readTree(messages.get(1).path("content").asText());
        assertThat(facts.at("/product/name").asText()).contains("松石绿","450mL");
        assertThat(facts.at("/product/description").asText()).contains("304","8 个汉字","2 个工作日");
        assertThat(facts.at("/product/priceCents").longValue()).isEqualTo(8990);
        assertThat(facts.at("/product/priceYuan").asText()).isEqualTo("89.90");
        assertThat(facts.path("history")).isEqualTo(mapper.valueToTree(turns));
        assertThat(facts.path("question").asText()).isEqualTo(question);
        assertThat(sent).doesNotContain("do-not-send-session","do-not-send-buyer","local-stub-only","test-only");
        assertThat(db.queryForObject("select stock from product where id=504",Integer.class)).isEqualTo(6);
    }

    @Test void invalidOrInterruptedAnswersCannotBecomeSuccessfulReplays() throws Exception {
        String key = uuid();
        String ok = response;
        for (String invalid : List.of(
                "{\"choices\":[{\"message\":{\"content\":123}}]}",
                "{\"choices\":[{\"message\":{\"content\":\"  \"}}]}",
                "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"只有开头\"}}]}",
                "{\"choices\":[{\"finish_reason\":\"content_filter\",\"message\":{\"content\":\"错误内容\"}}]}",
                "{\"choices\":[{\"finish_reason\":\"insufficient_system_resource\",\"message\":{\"content\":\"中断\"}}]}",
                "not-json")) {
            response = invalid;
            mvc.perform(send(CHAT,key,BODY)).andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("MODEL_UNAVAILABLE"))
                    .andExpect(jsonPath("$.answer").doesNotExist());
        }
        response = ok;
        mvc.perform(send(CHAT,key,BODY)).andExpect(status().isOk());
        assertThat(calls).hasValue(7);
    }

    @Test void concurrentRetriesInvokeModelOnce() throws Exception {
        String key = uuid();
        var pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> requests = Collections.nCopies(4, () ->
                    mvc.perform(send(CHAT,key,BODY)).andReturn().getResponse().getStatus());
            for (var f : pool.invokeAll(requests)) assertThat(f.get()).isEqualTo(200);
            assertThat(calls).hasValue(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void transactionRollsBackEvenWhenControllerAdviceHandlesError() throws Exception {
        String uri = "/checkout_sessions/probe";
        String key = uuid();
        int records = db.queryForObject("SELECT COUNT(*) FROM agent_replay", Integer.class);
        mvc.perform(send(uri,key,"{\"v\":\"bad\",\"fail\":\"yes\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STOCK_NOT_ENOUGH"));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM gateway_probe WHERE value='bad'",Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM agent_replay", Integer.class)).isEqualTo(records);
        mvc.perform(send(uri,key,"{\"v\":\"retried\"}")).andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM gateway_probe WHERE value='retried'",Integer.class)).isOne();
    }

    @Test void createPreservesStatusAndWritesOnce() throws Exception {
        String uri = "/checkout_sessions/probe", key = uuid(), body = "{\"v\":\"once\"}";
        byte[] created = mvc.perform(send(uri,key,body)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsByteArray();
        mvc.perform(send(uri,key,body)).andExpect(status().isCreated())
                .andExpect(content().bytes(created)).andExpect(header().string("Idempotent-Replayed","true"));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM gateway_probe WHERE value='once'",Integer.class)).isOne();
    }

    @Test void apiFailureCanBeRetriedWithoutLeakingProviderError() throws Exception {
        String key = uuid();
        httpStatus = 429;
        response = "internal-upstream-detail";
        mvc.perform(send(CHAT,key,BODY)).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("MODEL_UNAVAILABLE"));
        httpStatus = 200;
        response = "{}";
        mvc.perform(send(CHAT,key,BODY)).andExpect(status().isBadGateway());
        assertThat(calls).hasValue(2);
    }

    @Test void timeoutHasDistinctError() {
        var client = new DeepSeekClient(mapper, "local-only", "deepseek-flash", stub.uri(), Duration.ofMillis(100));
        assertThatThrownBy(() -> client.answer(null,List.of(),"测试等待")).isInstanceOfSatisfying(
                AgentFailure.class, ex -> assertThat(ex.status).isEqualTo(504));
    }

    @Test void blankMerchantKeyFailsClosed() throws Exception {
        var filter = new AgentFilter("", mapper, null);
        var req = new org.springframework.mock.web.MockHttpServletRequest("GET", AgentDiscovery.DOCUMENT);
        var res = new org.springframework.mock.web.MockHttpServletResponse();
        req.addHeader("Authorization", "Bearer ");
        filter.doFilter(req, res, (a,b) -> fail("不得放行"));
        assertThat(res.getStatus()).isEqualTo(401);
    }

    @Test void badMediaTypeAndMethodUseProtocolErrors() throws Exception {
        mvc.perform(auth(get(CHAT))).andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMS"));
        mvc.perform(send(CHAT,uuid(),BODY).contentType("text/plain")).andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMS"));
    }

    @Test void noSecretNoFakeAnswer() {
        var client = new DeepSeekClient(mapper, "", "deepseek-flash", stub.uri(), Duration.ofSeconds(2));
        assertThatThrownBy(() -> client.answer(null,List.of(),"问题")).isInstanceOfSatisfying(
                AgentFailure.class, ex -> assertThat(ex.status).isEqualTo(503));
        assertThat(calls).hasValue(0);
    }
}
