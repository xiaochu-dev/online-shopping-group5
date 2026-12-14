package com.group5.shop;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group5.shop.agent.checkout.domain.BuyerBinding;
import com.group5.shop.agent.checkout.domain.BuyerBindingMapper;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.buyer.session.BuyerSessionCookie;
import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.portal.domain.Intent;
import com.group5.shop.portal.domain.IntentMapper;
import com.group5.shop.portal.domain.OrderLine;
import com.group5.shop.portal.domain.OrderLineMapper;
import com.group5.shop.product.domain.Category;
import com.group5.shop.product.domain.CategoryMapper;
import com.group5.shop.product.domain.Product;
import com.group5.shop.product.domain.ProductMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 智能体结算的端到端验收（第 6 次迭代 6-03 / 6-04）。
 *
 * <p><b>为什么走真实 HTTP + 真实库</b>：这条链路横跨四个模块——绑定（结算自己）、
 * 商品（黄程宇）、下单与库存（迭代 4/5 的 {@code OrderCreateProvider}）、
 * 订单回跳（买家门户）。打桩只能证明「我这一半对」，拼起来漏哪一环恰恰测不出来。</p>
 *
 * <p><b>覆盖的验收点</b>（对应组长分工表的「独立验收证据」）：</p>
 * <ol>
 *   <li>创建会话按现价计价、不扣库存；改数量后金额跟着变；</li>
 *   <li>完成下单生成真实待支付订单、扣库存、写明细；</li>
 *   <li>同键重试只有一个订单号且带重放标志；换键重复完成不新建订单；</li>
 *   <li>库存不足整单回滚，返回 409 {@code STOCK_NOT_ENOUGH}，库存与订单都不变；</li>
 *   <li>取消后禁止下单；已完成会话再取消返回 405；</li>
 *   <li>未绑定买家、未填默认交易地点被拒绝；</li>
 *   <li>订单回跳页按订单号跳转，且只有订单归属人能打开。</li>
 * </ol>
 *
 * @author 周到（第 6 次迭代）
 */
@SpringBootTest(properties = "agent.api-key=test-only")
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentCheckoutTest {

    private static final Path TEST_DB =
            Path.of("target", "test-agent-checkout-" + System.currentTimeMillis() + ".db").toAbsolutePath();

    @DynamicPropertySource
    static void useIsolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:sqlite:" + TEST_DB.toString().replace('\\', '/'));
    }

    private static final String PASSWORD = "Passw0rd2026";

    /** 已绑定、已填默认交易地点的买家 */
    private static final String BUYER = "agent_buyer";
    private static final String PLATFORM_BUYER = "buyer-01";

    /** 已绑定、但没填默认交易地点 */
    private static final String NO_PLACE_BUYER = "agent_noplace";
    private static final String NO_PLACE_PLATFORM = "buyer-noplace";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private BuyerMapper buyerMapper;

    @Autowired
    private BuyerBindingMapper bindingMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private IntentMapper intentMapper;

    @Autowired
    private OrderLineMapper orderLineMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long buyerId;
    private Long noPlaceBuyerId;
    private Long categoryId;

    @BeforeAll
    void seed() throws Exception {
        Category category = categoryMapper.selectEnabled().get(0);
        categoryId = category.getId();

        mockMvc.perform(post("/buyer/register")
                        .param("username", BUYER)
                        .param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD)
                        .param("phone", "13900001111")
                        .param("defaultPlace", "图书馆门口"))
                .andExpect(status().isFound());
        buyerId = buyerMapper.selectByUsername(BUYER).getId();

        mockMvc.perform(post("/buyer/register")
                        .param("username", NO_PLACE_BUYER)
                        .param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD)
                        .param("phone", "13900002222"))
                .andExpect(status().isFound());
        noPlaceBuyerId = buyerMapper.selectByUsername(NO_PLACE_BUYER).getId();

        bind(PLATFORM_BUYER, buyerId);
        bind(NO_PLACE_PLATFORM, noPlaceBuyerId);
    }

    /**
     * 本类所有用例共用一个库，而断言里有「订单数为 0 / 为 1」这种全局计数。
     * 每个用例开始前清掉上一轮产生的订单与会话，计数断言才只反映本次动作。
     */
    @BeforeEach
    void cleanBusinessData() {
        jdbcTemplate.update("DELETE FROM order_item");
        jdbcTemplate.update("DELETE FROM intent");
        jdbcTemplate.update("DELETE FROM agent_checkout_line");
        jdbcTemplate.update("DELETE FROM agent_checkout_session");
    }

    // ==================================================================
    // 一、创建 → 改数量 → 完成（6-03 + 6-04 主链）
    // ==================================================================

    @Test
    @DisplayName("创建会话按现价估价且不扣库存；改数量后总额跟着变；完成生成待支付订单")
    void 创建改量到完成() throws Exception {
        Long cup = insertProduct("智能体测试·保温杯", 8900L, 5);
        Long book = insertProduct("智能体测试·算法导论", 12000L, 3);

        // 1) 创建：两件，估价 8900 + 12000 = 20900
        JsonNode created = createSession(PLATFORM_BUYER,
                lines(new long[]{cup, 1}, new long[]{book, 1}));
        String sessionId = created.get("id").asText();
        assertThat(sessionId).startsWith("cs_");
        assertThat(created.get("status").asText()).isEqualTo("in_progress");
        assertThat(created.get("currency").asText()).isEqualTo("CNY");
        assertThat(totalOf(created)).isEqualTo(20900);
        assertThat(created.get("line_items")).hasSize(2);
        assertThat(created.get("links").toString()).contains("/complete");

        // 账户已绑定本地买家
        assertThat(intentMapper.selectCount(null)).as("创建会话不生成订单").isZero();
        assertThat(productMapper.selectById(cup).getStock()).as("创建会话不扣库存").isEqualTo(5);

        // 2) 改数量：杯子 3 件，书移除 → 26700
        JsonNode updated = updateSession(sessionId, lines(new long[]{cup, 3}));
        assertThat(totalOf(updated)).isEqualTo(26700);
        assertThat(updated.get("line_items")).hasSize(1);
        assertThat(productMapper.selectById(cup).getStock()).as("改数量仍不碰库存").isEqualTo(5);

        // 3) 完成：生成待支付订单，扣 3 件
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString());
        assertThat(completed.get("status").asText()).isEqualTo("completed");
        JsonNode order = completed.get("order");
        assertThat(order.get("permalink_url").asText()).contains("/orders/");
        assertThat(order.get("checkout_session_id").asText()).isEqualTo(sessionId);

        Intent intent = intentMapper.selectByOrderNo(order.get("order_no").asText());
        assertThat(intent).as("订单必须真的落库").isNotNull();
        assertThat(intent.getBuyerId()).as("订单归属绑定的买家").isEqualTo(buyerId);
        assertThat(intent.getStatus()).as("订单是待支付，付款仍在 Web 商城").isEqualTo(IntentStatus.PENDING_PAYMENT);
        assertThat(intent.getTradeAddress()).isEqualTo("图书馆门口");

        List<OrderLine> orderLines = orderLineMapper.selectByIntentId(intent.getId());
        assertThat(orderLines).hasSize(1);
        assertThat(orderLines.get(0).getProductId()).isEqualTo(cup);
        assertThat(orderLines.get(0).getQuantity()).isEqualTo(3);
        assertThat(orderLines.get(0).getPriceCents()).isEqualTo(8900);
        assertThat(productMapper.selectById(cup).getStock()).as("完成时扣库存 5-3").isEqualTo(2);

        // 4) 已完成会话不能再改明细
        mockMvc.perform(post("/checkout_sessions/" + sessionId)
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"line_items\":[{\"id\":\"" + cup + "\",\"quantity\":1}]}"))
                .andExpect(status().isConflict());
    }

    // ==================================================================
    // 二、幂等：同键重放、换键冲突
    // ==================================================================

    @Test
    @DisplayName("同一请求键重复完成只生成一张订单并带回放标志；换键重复完成返回 409 原订单")
    void 重复完成不产生第二张订单() throws Exception {
        Long product = insertProduct("智能体测试·幂等商品", 5000L, 10);
        String sessionId = createSession(PLATFORM_BUYER, lines(new long[]{product, 2}))
                .get("id").asText();
        String key = UUID.randomUUID().toString();

        JsonNode first = complete(sessionId, key);
        String orderNo = first.get("order").get("order_no").asText();
        assertThat(productMapper.selectById(product).getStock()).isEqualTo(8);

        // 同键重试：200 + Idempotent-Replayed，订单号相同，库存不再扣
        MvcResult replay = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/complete")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyer\":{\"id\":\"" + PLATFORM_BUYER + "\"}}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        JsonNode replayBody = objectMapper.readTree(
                replay.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(replayBody.get("order").get("order_no").asText()).isEqualTo(orderNo);
        assertThat(productMapper.selectById(product).getStock()).as("重放不得二次扣库存").isEqualTo(8);
        assertThat(intentMapper.selectCount(Wrappers.<Intent>lambdaQuery()
                .eq(Intent::getBuyerId, buyerId))).isEqualTo(1);

        // 换键：409 ORDER_ALREADY_EXISTS，并带回原订单
        MvcResult conflict = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/complete")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict())
                .andReturn();
        JsonNode error = objectMapper.readTree(
                conflict.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(error.get("code").asText()).isEqualTo("ORDER_ALREADY_EXISTS");
        assertThat(error.get("type").asText()).isEqualTo("request_not_idempotent");
        assertThat(error.get("order").get("order_no").asText()).isEqualTo(orderNo);
    }

    @Test
    @DisplayName("同一创建请求键重放返回同一个会话；换明细复用同一个键被拒绝")
    void 创建会话幂等() throws Exception {
        Long product = insertProduct("智能体测试·创建幂等", 3000L, 4);
        String key = UUID.randomUUID().toString();
        String body = "{\"buyer\":{\"id\":\"" + PLATFORM_BUYER + "\",\"name\":\"顾客\"},"
                + "\"line_items\":[{\"id\":\"" + product + "\",\"quantity\":1}],\"currency\":\"CNY\"}";

        MvcResult first = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        String firstId = objectMapper.readTree(first.getResponse()
                .getContentAsString(StandardCharsets.UTF_8)).get("id").asText();

        MvcResult second = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        assertThat(second.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(objectMapper.readTree(second.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("id").asText()).isEqualTo(firstId);

        // 同一个键、改了数量：不能悄悄返回旧会话
        String changed = body.replace("\"quantity\":1", "\"quantity\":3");
        MvcResult reused = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(changed))
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(objectMapper.readTree(reused.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");

        // 缺 Idempotency-Key：直接 400，协议要求所有 POST 都带
        mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    // ==================================================================
    // 三、缺货整单回滚
    // ==================================================================

    @Test
    @DisplayName("库存不足时整单回滚：409 STOCK_NOT_ENOUGH，库存不扣、订单不生成，会话仍可重试")
    void 缺货整单回滚() throws Exception {
        Long enough = insertProduct("智能体测试·够卖", 2000L, 10);
        Long scarce = insertProduct("智能体测试·只剩一件", 4000L, 1);

        JsonNode created = createSession(PLATFORM_BUYER,
                lines(new long[]{enough, 2}, new long[]{scarce, 3}));
        String sessionId = created.get("id").asText();
        assertThat(totalOf(created)).as("会话阶段按现价估价，不校验库存").isEqualTo(4000 + 12000);

        MvcResult result = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/complete")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict())
                .andReturn();
        JsonNode error = objectMapper.readTree(result.getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        assertThat(error.get("code").asText()).isEqualTo("STOCK_NOT_ENOUGH");
        assertThat(error.get("param").asText()).startsWith("$.line_items");

        assertThat(productMapper.selectById(enough).getStock()).as("够卖的那件也不能被扣").isEqualTo(10);
        assertThat(productMapper.selectById(scarce).getStock()).isEqualTo(1);
        assertThat(intentMapper.selectCount(null)).as("整单回滚，不留半张订单").isZero();

        JsonNode afterFail = objectMapper.readTree(mockMvc.perform(get("/checkout_sessions/" + sessionId)
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19"))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        assertThat(afterFail.get("status").asText()).as("失败后会话仍可重试").isEqualTo("in_progress");
    }

    // ==================================================================
    // 四、取消
    // ==================================================================

    @Test
    @DisplayName("取消后会话 200 且禁止下单；再取消返回 405；已完成会话取消也返回 405")
    void 取消与状态闸门() throws Exception {
        Long product = insertProduct("智能体测试·取消", 1500L, 3);
        String sessionId = createSession(PLATFORM_BUYER, lines(new long[]{product, 1}))
                .get("id").asText();

        JsonNode canceled = cancel(sessionId, UUID.randomUUID().toString());
        assertThat(canceled.get("status").asText()).isEqualTo("canceled");

        mockMvc.perform(post("/checkout_sessions/" + sessionId + "/complete")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict())
                .andReturn();

        mockMvc.perform(post("/checkout_sessions/" + sessionId + "/cancel")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isMethodNotAllowed());

        // 完成的会话不能再取消
        Long another = insertProduct("智能体测试·已完成再取消", 2500L, 2);
        String doneId = createSession(PLATFORM_BUYER, lines(new long[]{another, 1}))
                .get("id").asText();
        complete(doneId, UUID.randomUUID().toString());
        mockMvc.perform(post("/checkout_sessions/" + doneId + "/cancel")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isMethodNotAllowed());

        assertThat(intentMapper.selectCount(Wrappers.<Intent>lambdaQuery()
                .eq(Intent::getBuyerId, buyerId))).isEqualTo(1);
    }

    // ==================================================================
    // 五、买家侧拒绝：未绑定、未填地址、会话不存在
    // ==================================================================

    @Test
    @DisplayName("未绑定的平台买家被拒（400 且给出绑定页）；没填默认交易地点被拒；会话不存在 404")
    void 买家校验与未找到() throws Exception {
        Long product = insertProduct("智能体测试·买家校验", 1000L, 5);

        MvcResult unbound = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyer\":{\"id\":\"buyer-unknown\",\"name\":\"陌生人\"},"
                                + "\"line_items\":[{\"id\":\"" + product + "\",\"quantity\":1}]}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode error = objectMapper.readTree(unbound.getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        assertThat(error.get("code").asText()).isEqualTo("BUYER_NOT_BOUND");
        assertThat(error.get("message").asText()).contains("/agent/bind");

        MvcResult noPlace = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyer\":{\"id\":\"" + NO_PLACE_PLATFORM + "\"},"
                                + "\"line_items\":[{\"id\":\"" + product + "\",\"quantity\":1}]}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertThat(objectMapper.readTree(noPlace.getResponse()
                .getContentAsString(StandardCharsets.UTF_8)).get("message").asText())
                .contains("默认交易地点");

        mockMvc.perform(get("/checkout_sessions/cs_not_exists")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19"))
                .andExpect(status().isNotFound());

        // 商品不存在
        MvcResult noProduct = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyer\":{\"id\":\"" + PLATFORM_BUYER + "\"},"
                                + "\"line_items\":[{\"id\":\"999999\",\"quantity\":1}]}"))
                .andExpect(status().isNotFound())
                .andReturn();
        assertThat(objectMapper.readTree(noProduct.getResponse()
                .getContentAsString(StandardCharsets.UTF_8)).get("code").asText())
                .isEqualTo("PRODUCT_NOT_FOUND");
    }

    // ==================================================================
    // 六、订单回跳页与绑定页
    // ==================================================================

    @Test
    @DisplayName("回跳链接未登录跳登录页；只有订单归属人能打开，其他人 404")
    void 回跳页的登录与归属校验() throws Exception {
        Long product = insertProduct("智能体测试·回跳", 6600L, 2);
        String sessionId = createSession(PLATFORM_BUYER, lines(new long[]{product, 1}))
                .get("id").asText();
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString());
        String orderNo = completed.get("order").get("order_no").asText();

        // 未登录：跳登录页并带回跳地址
        mockMvc.perform(get("/orders/" + orderNo))
                .andExpect(status().isFound())
                .andExpect(redirectedUrlPattern("/buyer/login?redirect=*"));

        // 归属人：待支付 → 支付页
        mockMvc.perform(get("/orders/" + orderNo).cookie(loginCookie(BUYER)))
                .andExpect(status().isFound())
                .andExpect(redirectedUrlPattern("/pay/*"));

        // 其他人：404，且不泄露订单是否存在
        mockMvc.perform(get("/orders/" + orderNo).cookie(loginCookie(NO_PLACE_BUYER)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("顾客在绑定页把平台账号认领到自己名下后，智能体即可用该账号下单")
    void 绑定页完成认领() throws Exception {
        Long product = insertProduct("智能体测试·认领", 1800L, 2);
        String platformId = "buyer-claim-" + System.currentTimeMillis();

        // 未绑定：下单被拒
        mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyer\":{\"id\":\"" + platformId + "\"},"
                                + "\"line_items\":[{\"id\":\"" + product + "\",\"quantity\":1}]}"))
                .andExpect(status().isBadRequest());

        // 绑定页认领
        mockMvc.perform(post("/agent/bind").cookie(loginCookie(BUYER))
                        .param("platform_buyer_id", platformId))
                .andExpect(status().isFound())
                .andExpect(redirectedUrlPattern("/agent/bind?platform_buyer_id=*"));

        // 认领后可以建会话并下单
        String sessionId = createSession(platformId, lines(new long[]{product, 1}))
                .get("id").asText();
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString());
        assertThat(completed.get("order").get("order_no").asText()).startsWith("SO");
    }

    // ==================================================================
    // 夹具
    // ==================================================================

    private void bind(String platformBuyerId, Long buyerId) {
        BuyerBinding binding = new BuyerBinding();
        binding.setPlatformBuyerId(platformBuyerId);
        binding.setBuyerId(buyerId);
        binding.setNote("测试夹具");
        binding.setCreatedAt(System.currentTimeMillis());
        binding.setUpdatedAt(System.currentTimeMillis());
        bindingMapper.insert(binding);
    }

    private Long insertProduct(String name, Long priceCents, int stock) {
        Product product = new Product();
        product.setSellerId(1L);
        product.setCategoryId(categoryId);
        product.setName(name);
        product.setDescription(name + "（智能体结算测试数据）");
        product.setImagePath("images/placeholder.png");
        product.setPriceCents(priceCents);
        product.setStock(stock);
        product.setStatus(ProductStatus.ON_SALE);
        long now = System.currentTimeMillis();
        product.setPublishedAt(now);
        product.setUpdatedAt(now);
        productMapper.insert(product);
        return product.getId();
    }

    private JsonNode createSession(String platformBuyerId, String lineItemsJson) throws Exception {
        String body = "{\"buyer\":{\"id\":\"" + platformBuyerId + "\",\"name\":\"顾客\"},"
                + "\"line_items\":" + lineItemsJson + ",\"currency\":\"CNY\"}";
        MvcResult result = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode updateSession(String sessionId, String lineItemsJson) throws Exception {
        MvcResult result = mockMvc.perform(post("/checkout_sessions/" + sessionId)
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"line_items\":" + lineItemsJson + "}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode complete(String sessionId, String key) throws Exception {
        MvcResult result = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/complete")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyer\":{\"id\":\"" + PLATFORM_BUYER + "\"}}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode cancel(String sessionId, String key) throws Exception {
        MvcResult result = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/cancel")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** {@code [[id, qty], ...]} → 协议里的 line_items */
    private static String lines(long[]... items) {
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < items.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append("{\"id\":\"").append(items[i][0])
                    .append("\",\"quantity\":").append(items[i][1]).append('}');
        }
        return builder.append(']').toString();
    }

    private static long totalOf(JsonNode session) {
        for (JsonNode total : session.get("totals")) {
            if ("total".equals(total.get("label").asText())) {
                return total.get("amount").asLong();
            }
        }
        return -1;
    }

    private Cookie loginCookie(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/buyer/login")
                        .param("username", username)
                        .param("password", PASSWORD))
                .andExpect(status().isFound())
                .andReturn();
        String setCookie = result.getResponse().getHeaders("Set-Cookie").stream()
                .filter(value -> value.startsWith(BuyerSessionCookie.COOKIE_NAME + "="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("登录后未拿到登录态 cookie"));
        return new Cookie(BuyerSessionCookie.COOKIE_NAME,
                setCookie.substring((BuyerSessionCookie.COOKIE_NAME + "=").length()).split(";", 2)[0]);
    }
}
