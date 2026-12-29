package com.group5.shop.buyer.controller;

import com.group5.shop.buyer.context.BuyerContext;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.service.BuyerAuthService;
import com.group5.shop.buyer.service.BuyerPhoneCodeService;
import com.group5.shop.buyer.session.BuyerSessionCookie;
import com.group5.shop.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 买家账号控制器（T2-02 / T2-03，挑战需求 A.2.1）。
 *
 * <table border="1">
 *   <caption>买家账号路由</caption>
 *   <tr><th>方法</th><th>路径</th><th>权限</th><th>说明</th></tr>
 *   <tr><td>GET</td><td>/buyer/register</td><td>公开</td><td>注册页</td></tr>
 *   <tr><td>POST</td><td>/buyer/register</td><td>公开</td><td>提交注册，303 去登录页</td></tr>
 *   <tr><td>GET</td><td>/buyer/login</td><td>公开</td><td>买家登录页（已登录则跳回原页）</td></tr>
 *   <tr><td>POST</td><td>/buyer/login</td><td>公开</td><td>校验通过后写 BUYER_SESSION cookie</td></tr>
 *   <tr><td>GET</td><td>/buyer/logout</td><td>公开</td><td>清除 cookie</td></tr>
 *   <tr><td>GET</td><td>/buyer/me</td><td>需登录</td><td>买家中心（账号信息）</td></tr>
 * </table>
 *
 * <p>与卖家账号的隔离：卖家登录态在 {@code SHOP_SESSION}（HttpSession），
 * 买家登录态在 {@code BUYER_SESSION}（签名 cookie），两者互不覆盖，
 * 同一浏览器可同时登录卖家后台与买家门户。</p>
 *
 * @author 胡成溯（组长）
 */
@Controller
public class BuyerAuthController {

    /** 登录后的默认落地页（买家中心） */
    private static final String DEFAULT_REDIRECT = "/buyer/me";

    /** 弹窗异步请求的显式标记请求头；普通表单与无脚本访问不携带，保持原 HTML 行为 */
    private static final String MODAL_HEADER = "X-Auth-Modal=1";

    private final BuyerAuthService buyerAuthService;
    private final BuyerPhoneCodeService phoneCodeService;
    private final BuyerSessionCookie sessionCookie;
    private final BuyerContext buyerContext;

    public BuyerAuthController(BuyerAuthService buyerAuthService,
                               BuyerPhoneCodeService phoneCodeService,
                               BuyerSessionCookie sessionCookie,
                               BuyerContext buyerContext) {
        this.buyerAuthService = buyerAuthService;
        this.phoneCodeService = phoneCodeService;
        this.sessionCookie = sessionCookie;
        this.buyerContext = buyerContext;
    }

    // ------------------------------------------------------------------
    // 注册
    // ------------------------------------------------------------------

    /** 注册页 */
    @GetMapping("/buyer/register")
    public String registerPage(@RequestParam(value = "redirect", required = false) String redirect,
                               Model model) {
        model.addAttribute("redirect", safeRedirect(redirect));
        return "buyer/register";
    }

    /** 提交注册：成功后去登录页，带上 msg；失败回填表单 */
    @PostMapping("/buyer/register")
    public String doRegister(@RequestParam(value = "username", required = false) String username,
                             @RequestParam(value = "password", required = false) String password,
                             @RequestParam(value = "confirmPassword", required = false) String confirmPassword,
                             @RequestParam(value = "phone", required = false) String phone,
                             @RequestParam(value = "defaultPlace", required = false) String defaultPlace,
                             @RequestParam(value = "redirect", required = false) String redirect,
                             Model model) {
        String target = safeRedirect(redirect);
        model.addAttribute("redirect", target);
        if (password != null && !password.equals(confirmPassword)) {
            return backToRegister(model, username, phone, defaultPlace, "两次输入的密码不一致");
        }
        try {
            buyerAuthService.register(username, password, phone, defaultPlace);
            String login = "redirect:/buyer/login?msg=" + encode("注册成功，请使用新账号登录");
            return DEFAULT_REDIRECT.equals(target) ? login : login + "&redirect=" + encode(target);
        } catch (BusinessException e) {
            return backToRegister(model, username, phone, defaultPlace, e.getMessage());
        }
    }

    /** 弹窗注册：原校验与服务不变，只返回明确的 JSON 结果，不自动登录、不签发 cookie。 */
    @PostMapping(value = "/buyer/register", headers = MODAL_HEADER, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> doRegisterModal(
            @RequestParam(value = "username", required = false) String username,
            @RequestParam(value = "password", required = false) String password,
            @RequestParam(value = "confirmPassword", required = false) String confirmPassword,
            @RequestParam(value = "phone", required = false) String phone,
            @RequestParam(value = "defaultPlace", required = false) String defaultPlace,
            @RequestParam(value = "redirect", required = false) String redirect) {
        String target = safeRedirect(redirect);
        Map<String, Object> body = new LinkedHashMap<>();
        if (password != null && !password.equals(confirmPassword)) {
            body.put("ok", false);
            body.put("message", "两次输入的密码不一致");
            return modalJson(body);
        }
        try {
            Buyer buyer = buyerAuthService.register(username, password, phone, defaultPlace);
            body.put("ok", true);
            body.put("message", "注册成功，请使用新账号登录");
            body.put("username", buyer.getUsername());
            body.put("redirect", target);
            return modalJson(body);
        } catch (BusinessException e) {
            body.put("ok", false);
            body.put("message", e.getMessage());
            return modalJson(body);
        }
    }

    // ------------------------------------------------------------------
    // 登录 / 退出
    // ------------------------------------------------------------------

    /** 买家登录页 */
    @GetMapping("/buyer/login")
    public String loginPage(@RequestParam(value = "redirect", required = false) String redirect,
                            @RequestParam(value = "msg", required = false) String msg,
                            @RequestParam(value = "tab", required = false) String tab,
                            Model model) {
        if (buyerContext.current() != null) {
            return "redirect:" + safeRedirect(redirect);
        }
        model.addAttribute("redirect", safeRedirect(redirect));
        model.addAttribute("msg", msg);
        model.addAttribute("activeTab", "phone".equals(tab) ? "phone" : "password");
        return "buyer/login";
    }

    /**
     * 提交登录。
     *
     * <p>登录成功后把签名 cookie 写进响应头，而不是往 HttpSession 塞属性——
     * 只有这样才能与卖家的 {@code SHOP_SESSION} 共存。</p>
     */
    @PostMapping("/buyer/login")
    public String doLogin(@RequestParam(value = "username", required = false) String username,
                          @RequestParam(value = "password", required = false) String password,
                          @RequestParam(value = "redirect", required = false) String redirect,
                          HttpServletResponse response,
                          Model model) {
        String target = safeRedirect(redirect);
        try {
            Buyer buyer = buyerAuthService.login(username, password);
            response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.issue(buyer.getId()).toString());
            return "redirect:" + target;
        } catch (BusinessException e) {
            model.addAttribute("error", e.getMessage());
            model.addAttribute("username", username);
            model.addAttribute("redirect", target);
            model.addAttribute("activeTab", "password");
            return "buyer/login";
        }
    }

    /** 弹窗买家登录：校验与会话签发复用原逻辑，成功后返回安全回跳目标；失败保持买家视角。 */
    @PostMapping(value = "/buyer/login", headers = MODAL_HEADER, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> doLoginModal(
            @RequestParam(value = "username", required = false) String username,
            @RequestParam(value = "password", required = false) String password,
            @RequestParam(value = "redirect", required = false) String redirect,
            HttpServletResponse response) {
        String target = safeRedirect(redirect);
        Map<String, Object> body = new LinkedHashMap<>();
        try {
            Buyer buyer = buyerAuthService.login(username, password);
            response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.issue(buyer.getId()).toString());
            body.put("ok", true);
            body.put("message", "登录成功");
            body.put("username", buyer.getUsername());
            body.put("redirect", target);
        } catch (BusinessException e) {
            body.put("ok", false);
            body.put("message", e.getMessage());
        }
        return modalJson(body);
    }

    /** 获取手机登录验证码（AJAX 返回 JSON，表单降级回显登录页） */
    @PostMapping(value = "/buyer/login/phone/code", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> sendPhoneCodeJson(
            @RequestParam(value = "phone", required = false) String phone) {
        try {
            var issued = phoneCodeService.issue(phone);
            return ResponseEntity.ok(Map.of(
                    "ok", true,
                    "phone", issued.phone(),
                    "code", issued.code(),
                    "expiresInSeconds", issued.expiresInSeconds(),
                    "message", "验证码已生成（演示环境验证码：" + issued.code() + "，5 分钟内有效）"));
        } catch (BusinessException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "ok", false,
                    "message", e.getMessage()));
        }
    }

    /** 无 JS 表单降级：发送验证码后回到手机号登录面板 */
    @PostMapping(value = "/buyer/login/phone/code", produces = MediaType.TEXT_HTML_VALUE)
    public String sendPhoneCodeForm(@RequestParam(value = "phone", required = false) String phone,
                                    @RequestParam(value = "redirect", required = false) String redirect,
                                    Model model) {
        String target = safeRedirect(redirect);
        model.addAttribute("redirect", target);
        model.addAttribute("phone", phone);
        model.addAttribute("activeTab", "phone");
        try {
            var issued = phoneCodeService.issue(phone);
            model.addAttribute("demoCode", issued.code());
            model.addAttribute("msg", "验证码已生成（演示环境验证码：" + issued.code() + "，5 分钟内有效）");
        } catch (BusinessException e) {
            model.addAttribute("error", e.getMessage());
        }
        return "buyer/login";
    }

    /** 提交手机号 + 验证码登录（未注册自动建号，兼容智能体隐形注册账号） */
    @PostMapping("/buyer/login/phone")
    public String doPhoneLogin(@RequestParam(value = "phone", required = false) String phone,
                               @RequestParam(value = "code", required = false) String code,
                               @RequestParam(value = "redirect", required = false) String redirect,
                               HttpServletResponse response,
                               Model model) {
        String target = safeRedirect(redirect);
        try {
            var result = buyerAuthService.loginByPhone(phone, code);
            response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.issue(result.buyer().getId()).toString());
            return "redirect:" + phoneLoginDestination(target, result);
        } catch (BusinessException e) {
            model.addAttribute("error", e.getMessage());
            model.addAttribute("phone", phone);
            model.addAttribute("redirect", target);
            model.addAttribute("activeTab", "phone");
            return "buyer/login";
        }
    }

    /** 弹窗验证码登录：复用一次性验证码校验与自动建号逻辑，返回安全目标与 cookie。 */
    @PostMapping(value = "/buyer/login/phone", headers = MODAL_HEADER, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> doPhoneLoginModal(
            @RequestParam(value = "phone", required = false) String phone,
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "redirect", required = false) String redirect,
            HttpServletResponse response) {
        String target = safeRedirect(redirect);
        Map<String, Object> body = new LinkedHashMap<>();
        try {
            var result = buyerAuthService.loginByPhone(phone, code);
            response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.issue(result.buyer().getId()).toString());
            body.put("ok", true);
            body.put("message", result.newlyCreated()
                    ? "登录成功，已为你自动创建账号，建议到「我的账号」设置登录密码"
                    : "登录成功");
            body.put("username", result.buyer().getUsername());
            body.put("redirect", phoneLoginDestination(target, result));
        } catch (BusinessException e) {
            body.put("ok", false);
            body.put("message", e.getMessage());
        }
        return modalJson(body);
    }

    /** 手机号验证码登录的落地地址：站内明确目标优先，默认目标按是否新建/需设密提示带参数。 */
    private String phoneLoginDestination(String target, BuyerAuthService.PhoneLoginResult result) {
        if (!DEFAULT_REDIRECT.equals(target)) {
            return target;
        }
        if (result.newlyCreated()) {
            return "/buyer/me?setupPassword=1&msg=" + encode("已为你自动创建账号，建议先设置登录密码");
        }
        if (result.suggestPasswordSetup()) {
            return "/buyer/me?setupPassword=1&msg=" + encode("登录成功，如需使用账号密码登录可在下方设置密码");
        }
        return target;
    }

    /** 弹窗 JSON 统一不缓存，避免中间层保存账号响应。 */
    private ResponseEntity<Map<String, Object>> modalJson(Map<String, Object> body) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    /** 退出登录：清 cookie 后去登录页 */
    @GetMapping("/buyer/logout")
    public String logout(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.clear().toString());
        return "redirect:/buyer/login";
    }

    // ------------------------------------------------------------------
    // 买家中心
    // ------------------------------------------------------------------

    /** 买家中心：登录后展示自己的账号信息 */
    @GetMapping("/buyer/me")
    public String me(@RequestParam(value = "msg", required = false) String msg,
                     @RequestParam(value = "error", required = false) String error,
                     @RequestParam(value = "setupPassword", required = false) String setupPassword,
                     Model model) {
        Buyer buyer = buyerContext.current();
        if (buyer == null) {
            // 拦截器已兜住，这里再判一次，防止拦截器配置被改坏后越权展示
            return "redirect:/buyer/login?redirect=%2Fbuyer%2Fme";
        }
        model.addAttribute("buyer", buyer);
        model.addAttribute("msg", msg);
        model.addAttribute("error", error);
        model.addAttribute("setupPassword", "1".equals(setupPassword));
        return "buyer/me";
    }

    /** 买家设置/重置登录密码（支持智能体隐形注册或手机号首次登录后设密） */
    @PostMapping("/buyer/me/password")
    public String setPassword(@RequestParam(value = "newPassword", required = false) String newPassword,
                              @RequestParam(value = "confirmPassword", required = false) String confirmPassword) {
        Buyer buyer = buyerContext.current();
        if (buyer == null) {
            return "redirect:/buyer/login?redirect=%2Fbuyer%2Fme";
        }
        if (newPassword == null || !newPassword.equals(confirmPassword)) {
            return "redirect:/buyer/me?setupPassword=1&error=" + encode("两次输入的新密码不一致");
        }
        try {
            buyerAuthService.setPassword(buyer.getId(), newPassword);
            return "redirect:/buyer/me?msg=" + encode("登录密码已更新，后续可用用户名（或手机号）加密码登录");
        } catch (BusinessException e) {
            return "redirect:/buyer/me?setupPassword=1&error=" + encode(e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 工具方法
    // ------------------------------------------------------------------

    /** 注册失败时回填已填字段，避免用户重填 */
    private String backToRegister(Model model, String username, String phone,
                                  String defaultPlace, String error) {
        model.addAttribute("error", error);
        model.addAttribute("username", username);
        model.addAttribute("phone", phone);
        model.addAttribute("defaultPlace", defaultPlace);
        return "buyer/register";
    }

    /**
     * 只允许站内跳转，防开放重定向（与卖家登录同一策略）。
     *
     * @param redirect 用户传来的目标地址
     * @return 安全的目标地址
     */
    private String safeRedirect(String redirect) {
        if (redirect == null || redirect.isBlank()) {
            return DEFAULT_REDIRECT;
        }
        String target = redirect.trim();
        if (!target.startsWith("/") || target.startsWith("//")) {
            return DEFAULT_REDIRECT;
        }
        if (target.startsWith("/buyer/login") || target.startsWith("/buyer/register")
                || target.startsWith("/login") || target.startsWith("/admin")
                || target.startsWith("/logout") || target.startsWith("/buyer/logout")
                || target.indexOf('\\') >= 0 || target.chars().anyMatch(Character::isISOControl)) {
            return DEFAULT_REDIRECT;
        }
        return target;
    }

    /** 中文提示语 URL 编码 */
    private String encode(String message) {
        return UriUtils.encode(message == null ? "" : message, StandardCharsets.UTF_8);
    }
}
