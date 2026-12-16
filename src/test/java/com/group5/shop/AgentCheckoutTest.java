package com.group5.shop;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.buyer.session.BuyerSessionCookie;
import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.portal.domain.Intent;
import com.group5.shop.portal.domain.IntentMapper;
import com.group5.shop.portal.domain.OrderLine;
import com.group5.shop.portal.domain.OrderLineMapper;
import com.group5.shop.portal.service.OrderStatusService;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 智能体结算的端到端验收（第 6 次迭代 6-03 / 6-04，按 12-15 补充澄清更新）。
 *
 * <p><b>为什么走真实 HTTP + 真实库</b>：这条链路横跨商品、下单与库存（迭代 4/5 的
 * {@code OrderCreateProvider}）、订单回跳（买家门户）以及接入层网关（6-05：Bearer、
 * API-Version、商户级幂等），打桩只能证明「我这一半对」，拼起来漏哪一环恰恰测不出来。</p>
 *
 * <p><b>补充澄清后的买家口径</b>：订单归属不再依赖 {@code agent_buyer_binding} 绑定表，
 * 而是按 {@code buyer.phone} 匹配商城账号；未注册就自动建号（用户名 = 手机号、随机初始密码）。
 * {@code shipping_address} 可选，未传也可生成待支付单，但发货前必须有有效收货地址。</p>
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

    /** 老口径下注册的买家（用户名 + 密码），手机号 13900001111，已填默认交易地点 */
    private static final String BUYER = "agent_buyer";
    private static final String BUYER_PHONE = "13900001111";

    /** 已注册、但没填默认交易地点的买家，手机号 13900002222 */
    private static final String NO_PLACE_BUYER = "agent_noplace";
    private static final String NO_PLACE_PHONE = "13900002222";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private BuyerMapper buyerMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private IntentMapper intentMapper;

    @Autowired
    private OrderLineMapper orderLineMapper;

    @Autowired
    private OrderStatusService orderStatusService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long buyerId;
    private Long noPlaceBuyerId;
    private Long categoryId;

    @BeforeAll
    void seed() throws Exception {
        Category category = categoryMapper.selectEnabled().get(0);
        categoryId = category.getId();

        register(BUYER, BUYER_PHONE, "图书馆门口");
        buyerId = buyerMapper.selectByUsername(BUYER).getId();

        register(NO_PLACE_BUYER, NO_PLACE_PHONE, null);
        noPlaceBuyerId = buyerMapper.selectByUsername(NO_PLACE_BUYER).getId();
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
    @DisplayName("创建会话按现价估价且不扣库存；改数量后总额跟着变；完成按手机号归属已有账号并生成待支付订单")
    void 创建改量到完成() throws Exception {
        Long cup = insertProduct("智能体测试·保温杯", 8900L, 5);
        Long book = insertProduct("智能体测试·算法导论", 12000L, 3);

        // 1) 创建：两件，估价 8900 + 12000 = 20900；不需要任何绑定
        JsonNode created = createSession(buyerJson("p-buyer-1", "顾客", BUYER_PHONE),
                lines(new long[]{cup, 1}, new long[]{book, 1}));
        String sessionId = created.get("id").asText();
        assertThat(sessionId).startsWith("cs_");
        assertThat(created.get("status").asText()).isEqualTo("in_progress");
        assertThat(created.get("currency").asText()).isEqualTo("CNY");
        assertThat(totalOf(created)).isEqualTo(20900);
        assertThat(created.get("line_items")).hasSize(2);
        assertThat(created.get("links").toString()).contains("/complete");

        assertThat(intentMapper.selectCount(null)).as("创建会话不生成订单").isZero();
        assertThat(productMapper.selectById(cup).getStock()).as("创建会话不扣库存").isEqualTo(5);

        // 2) 改数量：杯子 3 件，书移除 → 26700
        JsonNode updated = updateSession(sessionId, lines(new long[]{cup, 3}));
        assertThat(totalOf(updated)).isEqualTo(26700);
        assertThat(updated.get("line_items")).hasSize(1);
        assertThat(productMapper.selectById(cup).getStock()).as("改数量仍不碰库存").isEqualTo(5);

        // 3) 完成：不传 shipping_address，按手机号命中已注册买家，地址回落默认交易地点
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-buyer-1", "顾客", BUYER_PHONE), null);
        assertThat(completed.get("status").asText()).isEqualTo("completed");
        JsonNode order = completed.get("order");
        assertThat(order.get("permalink_url").asText()).contains("/orders/");
        assertThat(order.get("checkout_session_id").asText()).isEqualTo(sessionId);

        Intent intent = intentMapper.selectByOrderNo(order.get("order_no").asText());
        assertThat(intent).as("订单必须真的落库").isNotNull();
        assertThat(intent.getBuyerId()).as("按 buyer.phone 命中已注册账号").isEqualTo(buyerId);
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
    // 二、手机号隐形注册与收货地址
    // ==================================================================

    @Test
    @DisplayName("未注册手机号在 complete 时自动建号（用户名=手机号）；shipping_address 写入订单快照")
    void 手机号隐形注册与收货地址() throws Exception {
        Long product = insertProduct("智能体测试·隐形注册", 4200L, 4);
        String newPhone = "13900009999";
        assertThat(buyerMapper.selectByUsername(newPhone)).as("开始时该手机号未注册").isNull();

        // 创建时可以只带平台标识、不带手机号
        JsonNode created = createSession("{\"id\":\"p-new\",\"name\":\"新顾客\"}",
                lines(new long[]{product, 2}));
        String sessionId = created.get("id").asText();

        String shipping = "{\"recipient\":\"张三\",\"phone\":\"13900008888\",\"address\":\"浙江省杭州市西湖区学府路 1 号\"}";
        MvcResult result = completeRaw(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-new", "新顾客", newPhone), shipping, 200);
        JsonNode completed = body(result);
        assertThat(completed.get("status").asText()).isEqualTo("completed");

        Buyer createdBuyer = buyerMapper.selectByUsername(newPhone);
        assertThat(createdBuyer).as("未注册手机号自动建号，用户名=手机号").isNotNull();
        assertThat(createdBuyer.getPhone()).isEqualTo(newPhone);
        assertThat(createdBuyer.getPasswordHash()).isNotBlank();
        assertThat(createdBuyer.getSalt()).isNotBlank();
        assertThat(createdBuyer.getDefaultPlace()).isNull();

        Intent intent = intentMapper.selectByOrderNo(completed.get("order").get("order_no").asText());
        assertThat(intent.getBuyerId()).as("订单归属自动新建的账号").isEqualTo(createdBuyer.getId());
        assertThat(intent.getStatus()).isEqualTo(IntentStatus.PENDING_PAYMENT);
        assertThat(intent.getBuyerName()).isEqualTo("张三");
        assertThat(intent.getPhone()).isEqualTo("13900008888");
        assertThat(intent.getTradeAddress()).isEqualTo("浙江省杭州市西湖区学府路 1 号");
        assertThat(productMapper.selectById(product).getStock()).isEqualTo(2);
    }

    @Test
    @DisplayName("未传 shipping_address 也没有默认地点：仍生成待支付单，地址留空；发货时被拦住")
    void 无地址可下单但禁止发货() throws Exception {
        Long product = insertProduct("智能体测试·无地址", 3300L, 2);
        String sessionId = createSession(buyerJson("p-noplace", "顾客", NO_PLACE_PHONE),
                lines(new long[]{product, 1})).get("id").asText();

        JsonNode completed = complete(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-noplace", "顾客", NO_PLACE_PHONE), null);
        Intent intent = intentMapper.selectByOrderNo(completed.get("order").get("order_no").asText());
        assertThat(intent.getBuyerId()).as("命中已注册但没填地址的老账号").isEqualTo(noPlaceBuyerId);
        assertThat(intent.getTradeAddress()).isEqualTo("");
        assertThat(intent.getStatus()).isEqualTo(IntentStatus.PENDING_PAYMENT);

        // 推到「备货完成」后尝试发货：没有收货地址必须被拒
        jdbcTemplate.update("UPDATE intent SET status = ? WHERE id = ?",
                IntentStatus.PREPARED, intent.getId());
        assertThatThrownBy(() -> orderStatusService.markShipped(intent.getId(), 1L, IntentStatus.PREPARED))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("收货地址");
        assertThat(intentMapper.selectById(intent.getId()).getStatus()).isEqualTo(IntentStatus.PREPARED);

        // 补上地址后可以正常发货
        jdbcTemplate.update("UPDATE intent SET trade_address = ? WHERE id = ?",
                "浙江省杭州市西湖区学府路 1 号", intent.getId());
        orderStatusService.markShipped(intent.getId(), 1L, IntentStatus.PREPARED);
        assertThat(intentMapper.selectById(intent.getId()).getStatus()).isEqualTo(IntentStatus.SHIPPED);
    }

    @Test
    @DisplayName("同一手机号命中多个老账号时按最早注册的归属；账号不存在才建号")
    void 同手机号多账号取最早() throws Exception {
        Long product = insertProduct("智能体测试·同号多账号", 2100L, 3);
        String phone = "13900007777";
        register("dup_first", phone, null);
        register("dup_second", phone, null);
        Long firstId = buyerMapper.selectByUsername("dup_first").getId();
        Long secondId = buyerMapper.selectByUsername("dup_second").getId();
        long buyerCountBefore = buyerMapper.selectCount(null);

        String sessionId = createSession(buyerJson("p-dup", "顾客", phone),
                lines(new long[]{product, 1})).get("id").asText();
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-dup", "顾客", phone), null);
        Intent intent = intentMapper.selectByOrderNo(completed.get("order").get("order_no").asText());
        assertThat(intent.getBuyerId()).isEqualTo(firstId);
        assertThat(intent.getBuyerId()).isNotEqualTo(secondId);
        assertThat(buyerMapper.selectCount(null)).as("已有账号时不新建").isEqualTo(buyerCountBefore);
    }

    @Test
    @DisplayName("complete 缺少 buyer.phone 返回 400 INVALID_PARAMS，不建号、不生成订单，会话仍可重试")
    void 缺少手机号被拒() throws Exception {
        Long product = insertProduct("智能体测试·缺手机号", 1100L, 2);
        // buyer 四字段均可选：创建时完全不传 buyer 也可以
        String sessionId = createSession(null, lines(new long[]{product, 1})).get("id").asText();

        long buyerCountBefore = buyerMapper.selectCount(null);
        MvcResult result = completeRaw(sessionId, UUID.randomUUID().toString(), "{}", null, 400);
        JsonNode error = body(result);
        assertThat(error.get("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(error.get("param").asText()).isEqualTo("$.buyer.phone");
        assertThat(intentMapper.selectCount(null)).isZero();
        assertThat(buyerMapper.selectCount(null)).isEqualTo(buyerCountBefore);

        JsonNode afterFail = body(mockMvc.perform(get("/checkout_sessions/" + sessionId)
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19"))
                .andExpect(status().isOk()).andReturn());
        assertThat(afterFail.get("status").asText()).isEqualTo("in_progress");

        // 补上手机号后同一会话可以完成
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-retry", "顾客", "13900006666"), null);
        assertThat(completed.get("status").asText()).isEqualTo("completed");
    }

    // ==================================================================
    // 三、幂等：同键重放、换键冲突
    // ==================================================================

    @Test
    @DisplayName("同一请求键重复完成只生成一张订单并带回放标志；换键重复完成返回 409 原订单且带重放头")
    void 重复完成不产生第二张订单() throws Exception {
        Long product = insertProduct("智能体测试·幂等商品", 5000L, 10);
        String sessionId = createSession(buyerJson("p-idem", "顾客", BUYER_PHONE),
                lines(new long[]{product, 2})).get("id").asText();
        String key = UUID.randomUUID().toString();

        MvcResult firstResult = completeRaw(sessionId, key,
                buyerJson("p-idem", "顾客", BUYER_PHONE), null, 200);
        JsonNode first = body(firstResult);
        String orderNo = first.get("order").get("order_no").asText();
        assertThat(productMapper.selectById(product).getStock()).isEqualTo(8);
        assertThat(firstResult.getResponse().getHeader("Idempotent-Replayed")).isNull();

        // 同键同请求重试：200 + Idempotent-Replayed，订单号相同，库存不再扣
        MvcResult replay = completeRaw(sessionId, key,
                buyerJson("p-idem", "顾客", BUYER_PHONE), null, 200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(body(replay).get("order").get("order_no").asText()).isEqualTo(orderNo);
        assertThat(productMapper.selectById(product).getStock()).as("重放不得二次扣库存").isEqualTo(8);
        assertThat(intentMapper.selectCount(Wrappers.<Intent>lambdaQuery()
                .eq(Intent::getBuyerId, buyerId))).isEqualTo(1);

        // 换键：409 ORDER_ALREADY_EXISTS，带回原订单，并带 Idempotent-Replayed: true
        MvcResult conflict = completeRaw(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-idem", "顾客", BUYER_PHONE), null, 409);
        assertThat(conflict.getResponse().getHeader("Idempotent-Replayed"))
                .as("补充澄清：ORDER_ALREADY_EXISTS 409 也要带重放头").isEqualTo("true");
        JsonNode error = body(conflict);
        assertThat(error.get("code").asText()).isEqualTo("ORDER_ALREADY_EXISTS");
        assertThat(error.get("type").asText()).isEqualTo("request_not_idempotent");
        assertThat(error.get("order").get("order_no").asText()).isEqualTo(orderNo);
        assertThat(intentMapper.selectCount(null)).isEqualTo(1);
    }

    @Test
    @DisplayName("同一创建请求键重放返回同一个会话；换明细复用同一个键被拒绝；缺键 400")
    void 创建会话幂等() throws Exception {
        Long product = insertProduct("智能体测试·创建幂等", 3000L, 4);
        String key = UUID.randomUUID().toString();
        String buyer = buyerJson("p-create-idem", "顾客", BUYER_PHONE);
        String lineItems = "{\"line_items\":[{\"id\":\"" + product + "\",\"quantity\":1}],\"currency\":\"CNY\"}";
        String bodyText = "{\"buyer\":" + buyer + "," + lineItems.substring(1);

        MvcResult first = createRaw(key, bodyText, 201);
        String firstId = body(first).get("id").asText();

        MvcResult second = createRaw(key, bodyText, 201);
        assertThat(second.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(body(second).get("id").asText()).isEqualTo(firstId);

        // 同一个键、改了数量：不能悄悄返回旧会话
        String changed = bodyText.replace("\"quantity\":1", "\"quantity\":3");
        MvcResult reused = createRaw(key, changed, 409);
        assertThat(body(reused).get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");

        // 缺 Idempotency-Key：直接 400，协议要求所有 POST 都带
        mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .contentType(MediaType.APPLICATION_JSON).content(bodyText))
                .andExpect(status().isBadRequest());
    }

    // ==================================================================
    // 四、缺货整单回滚
    // ==================================================================

    @Test
    @DisplayName("库存不足时整单回滚：409 STOCK_NOT_ENOUGH，库存不扣、订单不生成，会话仍可改量重试")
    void 缺货整单回滚() throws Exception {
        Long enough = insertProduct("智能体测试·够卖", 2000L, 10);
        Long scarce = insertProduct("智能体测试·只剩一件", 4000L, 1);

        JsonNode created = createSession(buyerJson("p-stock", "顾客", BUYER_PHONE),
                lines(new long[]{enough, 2}, new long[]{scarce, 3}));
        String sessionId = created.get("id").asText();
        assertThat(totalOf(created)).as("会话阶段按现价估价，不校验库存").isEqualTo(4000 + 12000);

        MvcResult result = completeRaw(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-stock", "顾客", BUYER_PHONE), null, 409);
        JsonNode error = body(result);
        assertThat(error.get("code").asText()).isEqualTo("STOCK_NOT_ENOUGH");
        assertThat(error.get("param").asText()).startsWith("$.line_items");

        assertThat(productMapper.selectById(enough).getStock()).as("够卖的那件也不能被扣").isEqualTo(10);
        assertThat(productMapper.selectById(scarce).getStock()).isEqualTo(1);
        assertThat(intentMapper.selectCount(null)).as("整单回滚，不留半张订单").isZero();

        JsonNode afterFail = body(mockMvc.perform(get("/checkout_sessions/" + sessionId)
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19"))
                .andExpect(status().isOk()).andReturn());
        assertThat(afterFail.get("status").asText()).as("失败后会话仍可重试").isEqualTo("in_progress");

        // 改成买得起的数量后，同一会话完成成功
        updateSession(sessionId, lines(new long[]{enough, 2}, new long[]{scarce, 1}));
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-stock", "顾客", BUYER_PHONE), null);
        assertThat(completed.get("status").asText()).isEqualTo("completed");
        assertThat(productMapper.selectById(enough).getStock()).isEqualTo(8);
        assertThat(productMapper.selectById(scarce).getStock()).isZero();
        assertThat(intentMapper.selectCount(null)).isEqualTo(1);
    }

    // ==================================================================
    // 五、取消
    // ==================================================================

    @Test
    @DisplayName("取消后会话 200 且禁止下单；再取消返回 405；已完成会话取消也返回 405")
    void 取消与状态闸门() throws Exception {
        Long product = insertProduct("智能体测试·取消", 1500L, 3);
        String sessionId = createSession(buyerJson("p-cancel", "顾客", BUYER_PHONE),
                lines(new long[]{product, 1})).get("id").asText();

        JsonNode canceled = cancel(sessionId, UUID.randomUUID().toString());
        assertThat(canceled.get("status").asText()).isEqualTo("canceled");

        completeRaw(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-cancel", "顾客", BUYER_PHONE), null, 409);

        mockMvc.perform(post("/checkout_sessions/" + sessionId + "/cancel")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isMethodNotAllowed());

        // 完成的会话不能再取消
        Long another = insertProduct("智能体测试·已完成再取消", 2500L, 2);
        String doneId = createSession(buyerJson("p-cancel", "顾客", BUYER_PHONE),
                lines(new long[]{another, 1})).get("id").asText();
        complete(doneId, UUID.randomUUID().toString(),
                buyerJson("p-cancel", "顾客", BUYER_PHONE), null);
        mockMvc.perform(post("/checkout_sessions/" + doneId + "/cancel")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isMethodNotAllowed());

        assertThat(intentMapper.selectCount(Wrappers.<Intent>lambdaQuery()
                .eq(Intent::getBuyerId, buyerId))).isEqualTo(1);
    }

    // ==================================================================
    // 六、不存在 / 商品不存在
    // ==================================================================

    @Test
    @DisplayName("会话不存在 404；商品不存在 404 PRODUCT_NOT_FOUND")
    void 不存在的情况() throws Exception {
        Long product = insertProduct("智能体测试·买家校验", 1000L, 5);

        mockMvc.perform(get("/checkout_sessions/cs_not_exists")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19"))
                .andExpect(status().isNotFound());

        MvcResult noProduct = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyer\":" + buyerJson("p-none", "顾客", BUYER_PHONE) + ","
                                + "\"line_items\":[{\"id\":\"999999\",\"quantity\":1}]}"))
                .andExpect(status().isNotFound())
                .andReturn();
        assertThat(body(noProduct).get("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
    }

    // ==================================================================
    // 七、订单回跳页
    // ==================================================================

    @Test
    @DisplayName("回跳链接未登录跳登录页；只有订单归属人能打开，其他人 404")
    void 回跳页的登录与归属校验() throws Exception {
        Long product = insertProduct("智能体测试·回跳", 6600L, 2);
        String sessionId = createSession(buyerJson("p-jump", "顾客", BUYER_PHONE),
                lines(new long[]{product, 1})).get("id").asText();
        JsonNode completed = complete(sessionId, UUID.randomUUID().toString(),
                buyerJson("p-jump", "顾客", BUYER_PHONE), null);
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

    // ==================================================================
    // 夹具
    // ==================================================================

    private void register(String username, String phone, String defaultPlace) throws Exception {
        var request = post("/buyer/register")
                .param("username", username)
                .param("password", PASSWORD)
                .param("confirmPassword", PASSWORD)
                .param("phone", phone);
        if (defaultPlace != null) {
            request.param("defaultPlace", defaultPlace);
        }
        mockMvc.perform(request).andExpect(status().isFound());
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

    private static String buyerJson(String id, String name, String phone) {
        StringBuilder sb = new StringBuilder("{");
        if (id != null) {
            sb.append("\"id\":\"").append(id).append("\"");
        }
        if (name != null) {
            if (sb.length() > 1) sb.append(',');
            sb.append("\"name\":\"").append(name).append("\"");
        }
        if (phone != null) {
            if (sb.length() > 1) sb.append(',');
            sb.append("\"phone\":\"").append(phone).append("\"");
        }
        return sb.append('}').toString();
    }

    private JsonNode createSession(String buyerJson, String lineItemsJson) throws Exception {
        String buyerPart = buyerJson == null ? "" : "\"buyer\":" + buyerJson + ",";
        String bodyText = "{" + buyerPart + "\"line_items\":" + lineItemsJson + ",\"currency\":\"CNY\"}";
        return body(createRaw(UUID.randomUUID().toString(), bodyText, 201));
    }

    private MvcResult createRaw(String key, String bodyText, int expectedStatus) throws Exception {
        return mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(bodyText))
                .andExpect(status().is(expectedStatus))
                .andReturn();
    }

    private JsonNode updateSession(String sessionId, String lineItemsJson) throws Exception {
        MvcResult result = mockMvc.perform(post("/checkout_sessions/" + sessionId)
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"line_items\":" + lineItemsJson + "}"))
                .andExpect(status().isOk())
                .andReturn();
        return body(result);
    }

    private JsonNode complete(String sessionId, String key, String buyerJson, String shippingJson) throws Exception {
        return body(completeRaw(sessionId, key, buyerJson, shippingJson, 200));
    }

    private MvcResult completeRaw(String sessionId, String key, String buyerJson,
                                  String shippingJson, int expectedStatus) throws Exception {
        String buyerPart = buyerJson == null ? "{}" : buyerJson;
        String shippingPart = shippingJson == null ? "" : ",\"shipping_address\":" + shippingJson;
        String bodyText = "{\"buyer\":" + buyerPart + shippingPart + "}";
        return mockMvc.perform(post("/checkout_sessions/" + sessionId + "/complete")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(bodyText))
                .andExpect(status().is(expectedStatus))
                .andReturn();
    }

    private JsonNode cancel(String sessionId, String key) throws Exception {
        MvcResult result = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/cancel")
                        .header("Authorization", "Bearer test-only").header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andReturn();
        return body(result);
    }

    private JsonNode body(MvcResult result) throws Exception {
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
