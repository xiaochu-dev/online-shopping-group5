package com.group5.shop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.buyer.service.BuyerPhoneCodeService;
import jakarta.servlet.http.Cookie;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * 居中登录/注册弹窗的回归：共享表单片段、显式弹窗 JSON 响应、安全回跳、
 * 注册不自动登录、验证码复用、会话隔离与无脚本降级。
 */
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthModalTest {

    private static final Path DB = Path.of("target", "auth-modal-" + UUID.randomUUID() + ".db").toAbsolutePath();
    private static final String PASSWORD = "modal12345";
    private static final String BUYER = "modal_buyer";
    private static final String SELLER = "admin";
    private static final String SELLER_PW = "admin12345";
    private static final String ORIGIN = "/my/orders?page=2&size=8";

    @DynamicPropertySource
    static void dataSource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB.toString().replace('\\', '/'));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired BuyerMapper buyers;
    @Autowired JdbcTemplate jdbc;

    private static Long productId;

    @BeforeAll
    void prepareBuyer() throws Exception {
        jdbc.update("INSERT INTO product(seller_id, category_id, name, description, image_path, price_cents, stock, "
                        + "status, published_at, updated_at) VALUES(1, (SELECT id FROM category WHERE status = 'enabled' "
                        + "ORDER BY id LIMIT 1), '弹窗测试商品', '材质：304 不锈钢', 'images/placeholder.png', 1990, 5, "
                        + "'on_sale', 1765000000000, 1765000000000)");
        productId = jdbc.queryForObject("SELECT id FROM product WHERE name = '弹窗测试商品' ORDER BY id DESC LIMIT 1", Long.class);
        mvc.perform(post("/buyer/register").param("username", BUYER).param("phone", "13800007777")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void storefrontPagesEmbedOneHiddenTopLayerDialog() throws Exception {
        for (String path : new String[]{"/", "/products/" + productId}) {
            String html = mvc.perform(get(path)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            Document doc = Jsoup.parse(html);
            Elements modals = doc.select("#auth-modal");
            assertThat(modals).as(path + " 只应有一个弹窗").hasSize(1);
            Element modal = modals.first();
            assertThat(modal.hasAttr("hidden")).as("首次默认关闭").isTrue();
            assertThat(modal.selectFirst("[role=dialog][aria-modal=true]")).isNotNull();
            assertThat(modal.selectFirst("#auth-panel").attr("aria-labelledby")).isEqualTo("auth-title");
            assertThat(modal.select(".auth-roles [data-auth-go]")).hasSize(2);
            assertThat(modal.select("form[data-auth-form]")).hasSize(4);
            assertThat(modal.select("form form")).isEmpty();
            assertThat(doc.select("html > body > #auth-modal")).as("独立顶层，位于 body 直接子节点").hasSize(1);
            // 唯一 ID 与共享表单字段
            Set<String> ids = new HashSet<>();
            for (Element element : doc.getAllElements()) {
                if (!element.id().isEmpty()) {
                    assertThat(ids.add(element.id())).as("重复 id: " + element.id()).isTrue();
                }
            }
            assertThat(html).contains("/css/auth-modal.css?v=1.1", "/js/auth-modal.js?v=1.1",
                    "/js/storefront.js?v=1.1");
        }
    }

    @Test
    void standalonePagesUseSameCardStyleWithoutOldSplitLayout() throws Exception {
        for (String path : new String[]{"/buyer/login", "/buyer/register", "/login"}) {
            String html = mvc.perform(get(path)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            Document doc = Jsoup.parse(html);
            assertThat(doc.body().hasClass("account-page")).isTrue();
            assertThat(doc.selectFirst("main.auth-page-main .auth-panel--page")).as(path).isNotNull();
            assertThat(doc.select(".account-art, .account-shell, .account-greeting, #auth-modal")).isEmpty();
            assertThat(doc.select("svg.auth-sprite")).hasSize(1);
        }
        String buyerHtml = mvc.perform(get("/buyer/login").param("redirect", ORIGIN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Document buyerDoc = Jsoup.parse(buyerHtml);
        assertThat(buyerDoc.select("form[data-auth-form='buyer-login']")).hasSize(1);
        assertThat(buyerDoc.select("form[data-auth-form='phone-login']")).hasSize(1);
        assertThat(buyerDoc.select("form#request-code")).hasSize(1);
        assertThat(buyerDoc.select("form[data-auth-form='buyer-login'] input[name=redirect]").val()).isEqualTo(ORIGIN);
        assertThat(buyerHtml).contains("验证码登录（演示）", "共享测试账号", "注册买家账号");

        String sellerHtml = mvc.perform(get("/login")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(sellerHtml).contains("卖家后台登录", "卖家用户名", "登录卖家后台")
                .doesNotContain("注册买家账号", "/buyer/register", "/buyer/login/phone", "验证码登录");
    }

    @Test
    void modalBuyerLoginReturnsExplicitSuccessWithSessionAndSafeTarget() throws Exception {
        MvcResult result = mvc.perform(post("/buyer/login")
                        .header("X-Auth-Modal", "1")
                        .accept(MediaType.APPLICATION_JSON)
                        .param("username", BUYER).param("password", PASSWORD).param("redirect", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.redirect").value(ORIGIN))
                .andExpect(jsonPath("$.message").value("登录成功"))
                .andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(PASSWORD, "password");
        String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).startsWith("BUYER_SESSION=").contains("HttpOnly");
        Cookie cookie = new Cookie("BUYER_SESSION", setCookie.substring("BUYER_SESSION=".length()).split(";", 2)[0]);
        mvc.perform(get("/buyer/me").cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(BUYER)));
    }

    @Test
    void modalBuyerLoginFailureStaysExplicitAndDoesNotIssueCookie() throws Exception {
        MvcResult result = mvc.perform(post("/buyer/login")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", BUYER).param("password", "wrong-password").param("redirect", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").value("用户名或密码错误"))
                .andExpect(jsonPath("$.redirect").doesNotExist())
                .andReturn();
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("wrong-password");
    }

    @Test
    void modalLoginNeverTurnsBuyerTargetsIntoAdminOrAcceptsForeignTargets() throws Exception {
        // 买家拿到 /admin 目标必须被服务端丢弃，回落到 /buyer/me
        mvc.perform(post("/buyer/login").header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", BUYER).param("password", PASSWORD).param("redirect", "/admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.redirect").value("/buyer/me"));
        mvc.perform(post("/buyer/login").header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", BUYER).param("password", PASSWORD).param("redirect", "//evil.example/"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redirect").value("/buyer/me"));
        // 卖家目标只允许后台路径，商品地址必须回落到 /admin
        mvc.perform(get("/login").param("redirect", "/products/1"))
                .andExpect(status().isOk()).andExpect(model().attribute("redirect", "/admin"));
        mvc.perform(get("/login").param("redirect", "/admin/intents"))
                .andExpect(status().isOk()).andExpect(model().attribute("redirect", "/admin/intents"));
    }

    @Test
    void modalSellerLoginUsesSellerOnlyFlowAndKeepsBuyerSession() throws Exception {
        MvcResult sellerLogin = mvc.perform(post("/login")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", SELLER).param("password", SELLER_PW).param("redirect", "/products/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.redirect").value("/admin"))
                .andReturn();
        assertThat(sellerLogin.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("注册买家账号", "/buyer/login/phone", "验证码登录", SELLER_PW);
        MockHttpSession sellerSession = (MockHttpSession) sellerLogin.getRequest().getSession(false);
        assertThat(sellerSession).isNotNull();
        mvc.perform(get("/admin").session(sellerSession)).andExpect(status().isOk());

        // 同浏览器再通过弹窗登录买家：两套会话应共存
        MvcResult buyerLogin = mvc.perform(post("/buyer/login")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", BUYER).param("password", PASSWORD).param("redirect", "/"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true))
                .andReturn();
        String setCookie = buyerLogin.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        Cookie buyerCookie = new Cookie("BUYER_SESSION", setCookie.substring("BUYER_SESSION=".length()).split(";", 2)[0]);
        mvc.perform(get("/buyer/me").cookie(buyerCookie)).andExpect(status().isOk());
        mvc.perform(get("/admin").session(sellerSession)).andExpect(status().isOk());
    }

    @Test
    void modalSellerFailureStaysSellerOnlyJson() throws Exception {
        MvcResult result = mvc.perform(post("/login")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", SELLER).param("password", "wrong").param("redirect", "/admin/intents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").value("用户名或密码错误"))
                .andExpect(jsonPath("$.redirect").doesNotExist())
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("wrong").doesNotContain("注册买家账号");
    }

    @Test
    void modalRegisterDoesNotAutoLoginAndKeepsTarget() throws Exception {
        String name = "newmodal" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult result = mvc.perform(post("/buyer/register")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", name).param("phone", "13900006666")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD)
                        .param("defaultPlace", "图书馆").param("redirect", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.username").value(name))
                .andExpect(jsonPath("$.redirect").value(ORIGIN))
                .andExpect(jsonPath("$.message").value("注册成功，请使用新账号登录"))
                .andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(PASSWORD, "confirmPassword");
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
        Buyer created = buyers.selectByUsername(name);
        assertThat(created).isNotNull();
        mvc.perform(post("/buyer/login").header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", name).param("password", PASSWORD).param("redirect", ORIGIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.redirect").value(ORIGIN));
    }

    @Test
    void modalRegisterFailuresKeepNonSensitiveDataOutOfResponsePasswords() throws Exception {
        String mismatch = mvc.perform(post("/buyer/register")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", "mismatchbuyer").param("phone", "13900001111")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD + "x")
                        .param("redirect", ORIGIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").value("两次输入的密码不一致"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(mismatch).doesNotContain(PASSWORD);
        assertThat(buyers.selectByUsername("mismatchbuyer")).isNull();

        String duplicate = mvc.perform(post("/buyer/register")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("username", BUYER).param("phone", "13900002222")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD)
                        .param("redirect", ORIGIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").value("用户名已被注册，请换一个"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(duplicate).doesNotContain(PASSWORD);
    }

    @Test
    void standaloneRegistrationFailureKeepsNonSensitiveFieldsWithoutPasswordsOrCode() throws Exception {
        String html = mvc.perform(post("/buyer/register")
                        .param("username", "keepbuyer").param("phone", "13900003333")
                        .param("defaultPlace", "西门").param("redirect", ORIGIN)
                        .param("password", PASSWORD).param("confirmPassword", ""))
                .andExpect(status().isOk()).andExpect(view().name("buyer/register"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Document doc = Jsoup.parse(html);
        assertThat(doc.selectFirst("input[name=username]").val()).isEqualTo("keepbuyer");
        assertThat(doc.selectFirst("input[name=phone]").val()).isEqualTo("13900003333");
        assertThat(doc.selectFirst("input[name=defaultPlace]").val()).isEqualTo("西门");
        assertThat(doc.selectFirst("input[name=password]").val()).isEmpty();
        assertThat(doc.selectFirst("input[name=confirmPassword]").val()).isEmpty();
        assertThat(html).doesNotContain(PASSWORD).contains("买家注册", "去登录");
    }

    @Test
    void phoneCodeAndModalPhoneLoginReuseOneTimeJsonFlow() throws Exception {
        String code = json(mvc.perform(post("/buyer/login/phone/code").accept(MediaType.APPLICATION_JSON)
                        .param("phone", BuyerPhoneCodeService.DEMO_PHONE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true))
                .andReturn()).get("code").asText();
        assertThat(code).matches("\\d{6}");

        // 其他号码仍被原服务端限制拒绝
        mvc.perform(post("/buyer/login/phone/code").accept(MediaType.APPLICATION_JSON)
                        .param("phone", "10000050007"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").doesNotExist());

        MvcResult login = mvc.perform(post("/buyer/login/phone")
                        .header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("phone", BuyerPhoneCodeService.DEMO_PHONE).param("code", code)
                        .param("redirect", "/"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.redirect").value("/"))
                .andReturn();
        String body = login.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(code, "password");
        Cookie cookie = new Cookie("BUYER_SESSION",
                login.getResponse().getHeader(HttpHeaders.SET_COOKIE).substring("BUYER_SESSION=".length()).split(";", 2)[0]);
        mvc.perform(get("/buyer/me").cookie(cookie)).andExpect(status().isOk());

        // 同一验证码二次使用失败，且弹窗错误保持验证码面板语义
        mvc.perform(post("/buyer/login/phone").header("X-Auth-Modal", "1").accept(MediaType.APPLICATION_JSON)
                        .param("phone", BuyerPhoneCodeService.DEMO_PHONE).param("code", code))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(result -> assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull());
    }

    @Test
    void noScriptFormsStillRedirectAndStandaloneLoginPageKeepsOldFlow() throws Exception {
        String location = mvc.perform(post("/buyer/register")
                        .param("username", "noscript" + UUID.randomUUID().toString().substring(0, 5))
                        .param("phone", "13900005555").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD).param("redirect", ORIGIN))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        assertThat(location).startsWith("/buyer/login?msg=").contains("redirect=");
        // 弹窗表单无脚本时保持隐藏，入口仍回退到独立登录卡片
        String home = mvc.perform(get("/")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(home).contains("href=\"/buyer/login?redirect=/\"").contains("id=\"auth-modal\" hidden");
        String phonePage = mvc.perform(get("/buyer/login").param("tab", "phone").param("redirect", ORIGIN))
                .andExpect(status().isOk()).andExpect(model().attribute("activeTab", "phone"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(phonePage).contains("使用密码登录", "form=\"request-code\"", "共享测试账号");
        Document phoneDoc = Jsoup.parse(phonePage);
        assertThat(phoneDoc.selectFirst("form[data-auth-form='phone-login']").hasAttr("hidden")).isFalse();
        assertThat(phoneDoc.selectFirst("form[data-auth-form='buyer-login']").hasAttr("hidden")).isTrue();
    }

    @Test
    void modalResponsesAreNoStoreAndDoNotReflectRawPassword() throws Exception {
        MvcResult result = mvc.perform(post("/buyer/login").header("X-Auth-Modal", "1")
                        .accept(MediaType.APPLICATION_JSON).param("username", BUYER)
                        .param("password", PASSWORD).param("redirect", "/"))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain(PASSWORD);
    }

    @Test
    void hiddenTopLayerIsHiddenByExplicitRuleNotOverriddenByItsOwnDisplay() throws Exception {
        // 回归：.auth-layer 自身写了 display:grid，会盖过浏览器默认 [hidden]{display:none}，
        // 导致页面加载即常驻显示一个空弹窗（内部表单仍 hidden）且关闭无效。
        String css = new ClassPathResource("static/css/auth-modal.css")
                .getContentAsString(StandardCharsets.UTF_8);
        String compact = css.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("\\s+", " ");
        assertThat(compact)
                .as("关闭态必须由 .auth-layer[hidden] 规则显式压回 display:none !important")
                .containsPattern("\\.auth-layer\\[hidden\\][^{]*\\{[^}]*display: ?none ?!important");
    }

    private JsonNode json(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
