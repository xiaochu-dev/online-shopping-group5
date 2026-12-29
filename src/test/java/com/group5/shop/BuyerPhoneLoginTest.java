package com.group5.shop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.buyer.session.BuyerSessionCookie;
import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.product.domain.Category;
import com.group5.shop.product.domain.CategoryMapper;
import com.group5.shop.product.domain.Product;
import com.group5.shop.product.domain.ProductMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Agent+ 补充澄清 Web 端配套改造测试：手机号 + 验证码登录、自动建号、设密与智能体下单回跳支付闭环。
 */
@SpringBootTest(properties = "agent.api-key=phone-login-test")
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuyerPhoneLoginTest {

    private static final Path TEST_DB =
            Path.of("target", "test-buyer-phone-" + System.currentTimeMillis() + ".db").toAbsolutePath();

    @DynamicPropertySource
    static void useIsolatedDatabase(DynamicPropertyRegistry registry) {
        // 仅在这个独立测试库中开放原有三个模拟号码。
        registry.add("shop.demo-login-phones", () -> "13811112222,13988887777,13755556666");
        registry.add("spring.datasource.url",
                () -> "jdbc:sqlite:" + TEST_DB.toString().replace('\\', '/'));
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BuyerMapper buyerMapper;
    @Autowired private CategoryMapper categoryMapper;
    @Autowired private ProductMapper productMapper;

    private Long categoryId;

    @BeforeAll
    void initCategory() {
        Category cat = categoryMapper.selectEnabled().get(0);
        categoryId = cat.getId();
    }

    @Test
    @DisplayName("未注册手机号验证码登录：错码拒绝、首次登录自动建号并引导设密、验证码一次性消费")
    void 手机号验证码首次登录自动建号并设密() throws Exception {
        String phone = "13811112222";
        assertThat(buyerMapper.selectByUsername(phone)).isNull();

        String code = issueCode(phone);
        assertThat(code).matches("\\d{6}");

        // 错误验证码被拒，且不建号
        mockMvc.perform(post("/buyer/login/phone")
                        .param("phone", phone)
                        .param("code", "000000"))
                .andExpect(status().isOk())
                .andExpect(view().name("buyer/login"))
                .andExpect(model().attributeExists("error"));
        assertThat(buyerMapper.selectByUsername(phone)).isNull();

        // 正确验证码登录：自动建号、下发 BUYER_SESSION、引导去 /buyer/me?setupPassword=1
        MvcResult loginResult = mockMvc.perform(post("/buyer/login/phone")
                        .param("phone", phone)
                        .param("code", code))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/buyer/me?setupPassword=1&msg=*"))
                .andReturn();

        Cookie cookie = extractBuyerCookie(loginResult);
        Buyer created = buyerMapper.selectByUsername(phone);
        assertThat(created).isNotNull();
        assertThat(created.getPhone()).isEqualTo(phone);

        // 同一验证码二次使用必须失败
        mockMvc.perform(post("/buyer/login/phone")
                        .param("phone", phone)
                        .param("code", code))
                .andExpect(status().isOk())
                .andExpect(view().name("buyer/login"))
                .andExpect(model().attributeExists("error"));

        // 登录后在买家中心设置密码，随后可用「手机号（用户名）+ 新密码」登录
        mockMvc.perform(post("/buyer/me/password")
                        .cookie(cookie)
                        .param("newPassword", "PhonePass123")
                        .param("confirmPassword", "PhonePass123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/buyer/me?msg=*"));

        mockMvc.perform(post("/buyer/login")
                        .param("username", phone)
                        .param("password", "PhonePass123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/buyer/me"));
    }

    @Test
    @DisplayName("完整闭环：智能体带手机号建车并隐形注册下单 -> 买家在Web端用手机号验证码登录回跳支付页")
    void 智能体隐形注册下单后用手机验证码登录支付() throws Exception {
        Product p = new Product();
        p.setSellerId(1L);
        p.setCategoryId(categoryId);
        p.setName("闭环测试保温杯 500ml");
        p.setDescription("材质：316不锈钢；容量：500ml");
        p.setImagePath("images/placeholder.png");
        p.setPriceCents(8900L);
        p.setStock(5);
        p.setStatus(ProductStatus.ON_SALE);
        long now = System.currentTimeMillis();
        p.setPublishedAt(now);
        p.setUpdatedAt(now);
        productMapper.insert(p);

        String phone = "13988887777";
        assertThat(buyerMapper.selectByUsername(phone)).isNull();

        // 1) Cart 传统一四字段 buyer（含 phone）
        MvcResult cartRes = mockMvc.perform(post("/carts")
                        .header("Authorization", "Bearer phone-login-test")
                        .header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"line_items":[{"id":"%d","quantity":1}],
                                 "buyer":{"id":"p-u1","name":"测试顾客","email":"u1@example.com","phone":"%s"}}
                                """.formatted(p.getId(), phone)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode cartJson = json(cartRes);
        assertThat(cartJson.at("/buyer/phone").asText()).isEqualTo(phone);

        // 2) 创建结算会话并完成下单（隐形注册）
        MvcResult sessionRes = mockMvc.perform(post("/checkout_sessions")
                        .header("Authorization", "Bearer phone-login-test")
                        .header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"buyer":{"id":"p-u1","name":"测试顾客","phone":"%s"},
                                 "line_items":[{"id":"%d","quantity":1}],
                                 "currency":"CNY"}
                                """.formatted(phone, p.getId())))
                .andExpect(status().isCreated())
                .andReturn();
        String sessionId = json(sessionRes).get("id").asText();

        MvcResult completeRes = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/complete")
                        .header("Authorization", "Bearer phone-login-test")
                        .header("API-Version", "2026-11-19")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"buyer":{"id":"p-u1","name":"测试顾客","phone":"%s"},
                                 "shipping_address":{"recipient":"张三","phone":"%s","address":"杭州市西湖区学府路1号"}}
                                """.formatted(phone, phone)))
                .andExpect(status().isOk())
                .andReturn();
        String orderNo = json(completeRes).at("/order/order_no").asText();

        // 3) 买家未登录访问回跳订单链接 -> 跳转登录页
        mockMvc.perform(get("/orders/" + orderNo))
                .andExpect(status().isFound())
                .andExpect(redirectedUrlPattern("/buyer/login?redirect=*"));

        // 4) 买家使用手机号 + 验证码登录并回跳 /orders/{orderNo} -> 自动直达支付页
        String code = issueCode(phone);
        MvcResult loginRes = mockMvc.perform(post("/buyer/login/phone")
                        .param("phone", phone)
                        .param("code", code)
                        .param("redirect", "/orders/" + orderNo))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/orders/" + orderNo))
                .andReturn();
        Cookie cookie = extractBuyerCookie(loginRes);

        mockMvc.perform(get("/orders/" + orderNo).cookie(cookie))
                .andExpect(status().isFound())
                .andExpect(redirectedUrlPattern("/pay/*"));
    }

    @Test
    @DisplayName("未登录不可设密；密码不一致或不足8位被拒绝")
    void 设密权限与校验() throws Exception {
        mockMvc.perform(post("/buyer/me/password")
                        .param("newPassword", "ValidPass123")
                        .param("confirmPassword", "ValidPass123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/buyer/login?redirect=*"));

        String phone = "13755556666";
        String code = issueCode(phone);
        MvcResult loginRes = mockMvc.perform(post("/buyer/login/phone")
                        .param("phone", phone)
                        .param("code", code))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        Cookie cookie = extractBuyerCookie(loginRes);

        mockMvc.perform(post("/buyer/me/password")
                        .cookie(cookie)
                        .param("newPassword", "short")
                        .param("confirmPassword", "short"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/buyer/me?setupPassword=1&error=*"));

        mockMvc.perform(post("/buyer/me/password")
                        .cookie(cookie)
                        .param("newPassword", "Password123")
                        .param("confirmPassword", "Password456"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/buyer/me?setupPassword=1&error=*"));
    }

    private String issueCode(String phone) throws Exception {
        MvcResult res = mockMvc.perform(post("/buyer/login/phone/code")
                        .accept(MediaType.APPLICATION_JSON)
                        .param("phone", phone))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andReturn();
        return json(res).get("code").asText();
    }

    private JsonNode json(MvcResult res) throws Exception {
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private Cookie extractBuyerCookie(MvcResult result) {
        String setCookie = result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(v -> v.startsWith(BuyerSessionCookie.COOKIE_NAME + "="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未下发 BUYER_SESSION cookie"));
        return new Cookie(BuyerSessionCookie.COOKIE_NAME,
                setCookie.substring((BuyerSessionCookie.COOKIE_NAME + "=").length()).split(";", 2)[0]);
    }
}
