package com.group5.shop;

import com.group5.shop.buyer.context.BuyerContext;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.cart.port.CartCheckoutLine;
import com.group5.shop.cart.port.OrderCreatePort;
import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.payment.constant.PaymentChannel;
import com.group5.shop.payment.constant.PaymentStatus;
import com.group5.shop.payment.domain.Payment;
import com.group5.shop.payment.domain.PaymentMapper;
import com.group5.shop.payment.job.PaymentTimeoutJob;
import com.group5.shop.portal.domain.Intent;
import com.group5.shop.portal.domain.IntentMapper;
import com.group5.shop.portal.service.OrderStatusService;
import com.group5.shop.product.domain.Category;
import com.group5.shop.product.domain.CategoryMapper;
import com.group5.shop.product.domain.Product;
import com.group5.shop.product.domain.ProductMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * 模拟支付模块验收测试（挑战需求 C.1）。
 *
 * <p>迭代 4 这一类的口径是「支付只写 payment 表、不动 intent.status」；
 * C.1 把这条<b>反过来</b>了：付款成功必须驱动订单 {@code pending_payment → paid}，
 * 商家才能确认。所以整类按新口径重写，覆盖：</p>
 * <ol>
 *   <li><b>金额</b>：按明细 Σ（单价 × 数量），不是首件商品单价；</li>
 *   <li><b>渠道</b>：银行卡 / 信用卡 / 支付宝 / 微信四选一，付款时必须选，退款原路；</li>
 *   <li><b>状态</b>：付款驱动订单转「已支付」，未付款商家推不动；</li>
 *   <li><b>取消退款</b>：已支付订单取消时支付单转 refunded，渠道保持不变；</li>
 *   <li><b>超时</b>：待支付超时被系统取消，支付单同时关单，库存回补；</li>
 *   <li><b>越权与幂等</b>：别人的单付不了，已支付的单付不了第二次。</li>
 * </ol>
 *
 * <p>买家身份用 {@code @MockBean} 顶替：登录态归账号模块，支付模块只消费
 * {@code BuyerContext.current()} 的结果。</p>
 *
 * @author 第 5 组（模拟支付模块）；周到 迭代 5 C.1 重写
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PaymentTest {

    /** 本测试类专用数据库，路径带时间戳，避免多次运行互相污染 */
    private static final Path TEST_DB =
            Path.of("target", "test-payment-" + System.currentTimeMillis() + ".db").toAbsolutePath();

    @DynamicPropertySource
    static void useIsolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:sqlite:" + TEST_DB.toString().replace('\\', '/'));
        // 定时任务在测试里不自动跑，超时用例手动调一次，避免与断言抢时序
        registry.add("payment.timeout-scan-initial-ms", () -> "600000");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private IntentMapper intentMapper;

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private PaymentMapper paymentMapper;

    @Autowired
    private OrderCreatePort orderCreate;

    @Autowired
    private OrderStatusService orderStatusService;

    @Autowired
    private PaymentTimeoutJob timeoutJob;

    @MockBean
    private BuyerContext buyerContext;

    @Autowired
    private BuyerMapper buyerMapper;

    /** 真实库里的买家 id：下单链路会校验买家存在，不能只造一个内存对象 */
    private static Long buyerId;
    private static Long otherBuyerId;

    /** 主链路：书 1500 分 × 2 + 键盘 2500 分 × 1 = 5500 分 */
    private static Long bookId;
    private static Long keyboardId;
    private static Long intentId;

    private Buyer buyer(Long id, String username) {
        Buyer b = new Buyer();
        b.setId(id);
        b.setUsername(username);
        b.setPhone("13800000000");
        b.setDefaultPlace("图书馆门口");
        return b;
    }

    @BeforeEach
    void resetLoginState() {
        when(buyerContext.current()).thenReturn(buyer(buyerId, "测试买家"));
    }

    @BeforeAll
    void seed() {
        buyerId = newBuyer("支付测试买家");
        otherBuyerId = newBuyer("越权测试买家");
        bookId = seedProduct("支付测试用书", 1500L, 10);
        keyboardId = seedProduct("支付测试用键盘", 2500L, 10);
        intentId = placeMultiItemOrder();
    }

    private Long newBuyer(String username) {
        Buyer b = new Buyer();
        b.setUsername(username);
        b.setPasswordHash("x");
        b.setSalt("y");
        b.setPhone("13800000000");
        b.setDefaultPlace("图书馆门口");
        b.setCreatedAt(System.currentTimeMillis());
        buyerMapper.insert(b);
        return b.getId();
    }

    private Long seedProduct(String name, long priceCents, int stock) {
        List<Category> categories = categoryMapper.selectEnabled();
        Product p = new Product();
        p.setSellerId(1L);
        p.setCategoryId(categories.get(0).getId());
        p.setName(name);
        p.setStock(stock);
        p.setDescription("测试用商品");
        p.setImagePath("images/placeholder.png");
        p.setPriceCents(priceCents);
        p.setStatus(ProductStatus.ON_SALE);
        long now = System.currentTimeMillis();
        p.setPublishedAt(now);
        p.setUpdatedAt(now);
        productMapper.insert(p);
        return p.getId();
    }

    /** 走真实下单链路造一张两件订单：下单即扣库存、状态落待支付 */
    private Long placeMultiItemOrder() {
        OrderCreatePort.Result result = orderCreate.createOrder(buyerId, List.of(
                new CartCheckoutLine(bookId, 2, 0L),
                new CartCheckoutLine(keyboardId, 1, 0L)));
        return result.orderId();
    }

    private String bodyOf(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    // ==================================================================
    // 权限
    // ==================================================================

    @Test
    @Order(1)
    void 未登录访问支付页跳买家登录页() throws Exception {
        when(buyerContext.current()).thenReturn(null);

        mockMvc.perform(get("/pay/" + intentId))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/buyer/login?redirect=*"));
    }

    // ==================================================================
    // 一、生成支付单：金额按明细合计
    // ==================================================================

    @Test
    @Order(2)
    void 打开支付页自动生成待支付支付单且金额按明细合计() throws Exception {
        String html = bodyOf(mockMvc.perform(get("/pay/" + intentId))
                .andExpect(status().isOk())
                .andExpect(view().name("payment/payment"))
                .andReturn());

        // 1500×2 + 2500×1 = 5500 分 = 55.00 元；页面要列出四种付款方式
        assertThat(html).contains("55.00");
        assertThat(html).contains("待支付");
        assertThat(html).contains("银行卡");
        assertThat(html).contains("信用卡");
        assertThat(html).contains("支付宝");
        assertThat(html).contains("微信");

        Payment payment = paymentMapper.selectByIntentId(intentId);
        assertThat(payment).as("打开支付页应自动生成支付单").isNotNull();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getAmountCents())
                .as("金额 = 明细 Σ（单价×数量），不是首件商品单价 1500").isEqualTo(5500L);
        assertThat(payment.getBuyerId()).isEqualTo(buyerId);
        assertThat(payment.getChannel()).as("待支付阶段还没选渠道").isNull();
        assertThat(payment.getTradeNo()).as("支付流水号必须生成").isNotBlank();
    }

    @Test
    @Order(3)
    void 重复打开支付页不生成第二张支付单() throws Exception {
        mockMvc.perform(get("/pay/" + intentId)).andExpect(status().isOk());
        assertThat(paymentMapper.selectCount(null)).as("一张订单最多一张支付单").isEqualTo(1L);
    }

    // ==================================================================
    // 二、付款驱动订单状态
    // ==================================================================

    @Test
    @Order(4)
    void 没选付款方式不能支付() throws Exception {
        mockMvc.perform(post("/pay/" + intentId + "/pay"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/pay/" + intentId + "?error=*"));

        assertThat(paymentMapper.selectByIntentId(intentId).getStatus())
                .as("没选渠道不得改变支付单").isEqualTo(PaymentStatus.PENDING);
        assertThat(intentMapper.selectById(intentId).getStatus())
                .isEqualTo(IntentStatus.PENDING_PAYMENT);
    }

    @Test
    @Order(5)
    void 付款成功驱动订单转已支付并记录渠道() throws Exception {
        mockMvc.perform(post("/pay/" + intentId + "/pay").param("channel", PaymentChannel.ALIPAY))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/pay/" + intentId + "?msg=*"));

        Payment payment = paymentMapper.selectByIntentId(intentId);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.getPaidAt()).as("支付成功必须落支付时间").isNotNull();
        assertThat(payment.getChannel()).as("渠道必须落库").isEqualTo(PaymentChannel.ALIPAY);

        Intent intent = intentMapper.selectById(intentId);
        assertThat(intent.getStatus()).as("C.1：付款成功驱动订单转已支付").isEqualTo(IntentStatus.PAID);
        assertThat(intent.getFinishedAt()).as("支付不是订单结束，不能写结束时间").isNull();

        assertThat(productMapper.selectById(bookId).getStock())
                .as("支付不扣库存（下单即扣，扣减不在支付环节）").isEqualTo(8);
    }

    @Test
    @Order(6)
    void 已支付的单不能重复支付() throws Exception {
        mockMvc.perform(post("/pay/" + intentId + "/pay").param("channel", PaymentChannel.WECHAT))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/pay/" + intentId + "?error=*"));

        Payment payment = paymentMapper.selectByIntentId(intentId);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.getChannel()).as("重复支付不得改掉原渠道").isEqualTo(PaymentChannel.ALIPAY);
    }

    // ==================================================================
    // 三、取消 → 原路退款
    // ==================================================================

    @Test
    @Order(7)
    void 已支付订单取消时原路退款且渠道不变() throws Exception {
        orderStatusService.cancelByBuyer(intentId, buyerId, "不想要了");

        Payment payment = paymentMapper.selectByIntentId(intentId);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getRefundedAt()).as("退款必须落退款时间").isNotNull();
        assertThat(payment.getChannel())
                .as("原路退回：退款渠道取原支付渠道，不允许换一条").isEqualTo(PaymentChannel.ALIPAY);

        Intent intent = intentMapper.selectById(intentId);
        assertThat(intent.getStatus()).isEqualTo(IntentStatus.CANCELLED);
        assertThat(intent.getCancelledBy()).isEqualTo(IntentStatus.CANCELLED_BY_BUYER);

        assertThat(productMapper.selectById(bookId).getStock())
                .as("取消要回补库存：8 → 10").isEqualTo(10);
        assertThat(productMapper.selectById(keyboardId).getStock())
                .as("9 → 10").isEqualTo(10);
    }

    @Test
    @Order(8)
    void 已取消的单不能再取消也不会退第二次钱() throws Exception {
        assertThatThrownBy(() -> orderStatusService.cancelByBuyer(intentId, buyerId, "再取消一次"))
                .isInstanceOf(RuntimeException.class);

        assertThat(paymentMapper.selectByIntentId(intentId).getStatus())
                .as("第二次取消不得再退一笔").isEqualTo(PaymentStatus.REFUNDED);
    }

    // ==================================================================
    // 四、超时关单
    // ==================================================================

    @Test
    @Order(9)
    void 待支付超时被系统取消并回补库存() throws Exception {
        Long timeoutIntentId = placeMultiItemOrder();
        // 打开支付页生成支付单，再把它推到 25 小时前，模拟「昨天下的单一直没付」
        mockMvc.perform(get("/pay/" + timeoutIntentId)).andExpect(status().isOk());
        Intent patch = new Intent();
        patch.setId(timeoutIntentId);
        patch.setCreatedAt(System.currentTimeMillis() - 25L * 60 * 60 * 1000);
        intentMapper.updateById(patch);

        int bookBefore = productMapper.selectById(bookId).getStock();

        timeoutJob.cancelExpired();

        Intent after = intentMapper.selectById(timeoutIntentId);
        assertThat(after.getStatus()).isEqualTo(IntentStatus.CANCELLED);
        assertThat(after.getCancelledBy()).isEqualTo(IntentStatus.CANCELLED_BY_SYSTEM);
        assertThat(after.getFailReason()).contains("超时");

        assertThat(paymentMapper.selectByIntentId(timeoutIntentId).getStatus())
                .as("超时的支付单要关掉，不能留下永远待支付的流水").isEqualTo(PaymentStatus.FAILED);
        assertThat(productMapper.selectById(bookId).getStock())
                .as("超时取消同样回补库存").isEqualTo(bookBefore + 2);
    }

    // ==================================================================
    // 五、越权
    // ==================================================================

    @Test
    @Order(10)
    void 他人不能支付不属于自己的订单() throws Exception {
        Long otherProductId = seedProduct("越权测试商品", 9900L, 1);
        OrderCreatePort.Result result = orderCreate.createOrder(buyerId,
                List.of(new CartCheckoutLine(otherProductId, 1, 0L)));
        Long otherIntentId = result.orderId();
        mockMvc.perform(get("/pay/" + otherIntentId)).andExpect(status().isOk());

        when(buyerContext.current()).thenReturn(buyer(otherBuyerId, "越权买家"));
        mockMvc.perform(post("/pay/" + otherIntentId + "/pay").param("channel", PaymentChannel.BANK_CARD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/pay/" + otherIntentId + "?error=*"));

        assertThat(paymentMapper.selectByIntentId(otherIntentId).getStatus())
                .as("越权支付不得改变支付单").isEqualTo(PaymentStatus.PENDING);
        assertThat(intentMapper.selectById(otherIntentId).getStatus())
                .as("越权支付不得改变订单").isEqualTo(IntentStatus.PENDING_PAYMENT);
    }
}
