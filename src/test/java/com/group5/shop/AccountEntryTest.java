package com.group5.shop;

import com.group5.shop.buyer.service.BuyerPhoneCodeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class AccountEntryTest {
    private static final Path DB = Path.of("target", "entry-" + UUID.randomUUID() + ".db").toAbsolutePath();
    private static final String ORIGIN = "/my/orders?page=2&size=8";

    @DynamicPropertySource
    static void dataSource(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB.toString().replace('\\', '/'));
    }

    @Autowired MockMvc mvc;

    @Test
    void guestsEnterFromTheShop() throws Exception {
        String html = mvc.perform(get("/")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        int modalAt = html.indexOf("id=\"auth-modal\"");
        // 弹窗为独立顶层且默认隐藏；其内部预渲染的卖家面板不参与顶栏直接展示。
        assertThat(modalAt).isPositive();
        assertThat(html.substring(0, modalAt))
                .contains("登录/注册", "class=\"store-entry\"", "/buyer/login?redirect=", "/css/account.css")
                .doesNotContain("卖家后台");
        assertThat(html).contains("id=\"auth-modal\" hidden", "role=\"dialog\"", "aria-modal=\"true\"",
                "data-auth-form=\"buyer-login\"", "data-auth-form=\"seller-login\"");
    }

    @Test
    void buyerStartsWithPasswordAndCanRegister() throws Exception {
        String html = mvc.perform(get("/buyer/login").param("redirect", ORIGIN))
                .andExpect(status().isOk()).andExpect(model().attribute("activeTab", "password"))
                .andExpect(model().attribute("redirect", ORIGIN))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("买家登录", "卖家登录", "href=\"/login\"", "action=\"/buyer/login\"",
                "注册买家账号", "/buyer/register?redirect=", "验证码登录（演示）");
    }

    @Test
    void sellerLoginHasNoRegistrationOrPhoneForm() throws Exception {
        String html = mvc.perform(get("/login").param("redirect", "/admin/intents"))
                .andExpect(status().isOk()).andExpect(model().attribute("redirect", "/admin/intents"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertSellerOnly(html);
    }

    @Test
    void invalidSellerLoginStaysOnTheSellerForm() throws Exception {
        String html = mvc.perform(post("/login").param("username", "missingAccount")
                        .param("password", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andExpect(model().attributeExists("error"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertSellerOnly(html);
    }

    private static void assertSellerOnly(String html) {
        assertThat(html).contains("买家登录", "卖家登录", "登录卖家后台", "action=\"/login\"")
                .doesNotContain("注册买家账号", "/buyer/register", "/buyer/login/phone", "验证码登录");
    }

    @Test
    void registrationKeepsOriginButNeverRefillsPasswords() throws Exception {
        String value = UUID.randomUUID().toString();
        String html = mvc.perform(post("/buyer/register").param("redirect", ORIGIN)
                        .param("username", "newBuyer").param("password", value).param("confirmPassword", ""))
                .andExpect(status().isOk()).andExpect(model().attributeExists("error"))
                .andExpect(model().attribute("redirect", ORIGIN))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("买家注册", "去登录", "newBuyer", "action=\"/buyer/register\"")
                .doesNotContain(value, "登录卖家后台");
    }

    @Test
    void newBuyerCanReturnToTheOriginalPageAfterLogin() throws Exception {
        String value = UUID.randomUUID().toString();
        String name = "ui" + value.substring(0, 8);
        String location = mvc.perform(post("/buyer/register").param("redirect", ORIGIN)
                        .param("username", name).param("phone", "10000051111")
                        .param("password", value).param("confirmPassword", value))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        assertThat(URLDecoder.decode(location, StandardCharsets.UTF_8))
                .startsWith("/buyer/login?msg=注册成功").endsWith("&redirect=" + ORIGIN);
        mvc.perform(post("/buyer/login").param("username", name)
                        .param("password", value).param("redirect", ORIGIN))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(ORIGIN));
    }

    @Test
    void unsafeOrWrongRoleDestinationsAreDiscarded() throws Exception {
        for (String origin : new String[]{"//example.org", "/admin", "/login", "/buyer/register", "/buyer/logout"}) {
            for (String page : new String[]{"/buyer/register", "/buyer/login"}) {
                mvc.perform(get(page).param("redirect", origin))
                        .andExpect(status().isOk()).andExpect(model().attribute("redirect", "/buyer/me"));
            }
        }
    }

    @Test
    void requestingADemoCodeWorksWithoutJavaScript() throws Exception {
        String html = mvc.perform(post("/buyer/login/phone/code").accept(MediaType.TEXT_HTML)
                        .param("phone", BuyerPhoneCodeService.DEMO_PHONE).param("redirect", ORIGIN))
                .andExpect(status().isOk()).andExpect(model().attributeExists("demoCode"))
                .andExpect(model().attribute("activeTab", "phone")).andExpect(model().attribute("redirect", ORIGIN))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("form=\"request-code\"", "使用密码登录", "共享测试账号", "注册买家账号");
    }
}
