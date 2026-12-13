package com.group5.shop.agent.checkout.web;

import com.group5.shop.agent.checkout.config.AgentPlatformProperties;
import com.group5.shop.agent.checkout.domain.BuyerBinding;
import com.group5.shop.agent.checkout.service.BuyerBindingService;
import com.group5.shop.buyer.context.BuyerContext;
import com.group5.shop.buyer.domain.Buyer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * 平台账号绑定页（第 6 次迭代 6-03）。
 *
 * <p>这是「智能体下单的订单算谁的」这个问题的落地页面：顾客在平台侧被识别为
 * {@code buyer-xxx}，回到商城登录自己的账号，在这里把这个平台 id 认领过来。
 * 绑定之后，智能体拿同一个 id 下单，订单才会落在他的商城账号下。</p>
 *
 * <p>错误就地显示、不抛到全局错误页：绑定失败最常见的两种情形（没登录、已被别人绑）
 * 都需要顾客当场处理，跳错误页反而看不到该点哪里。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Controller
public class BuyerBindController {

    private static final Logger log = LoggerFactory.getLogger(BuyerBindController.class);

    private static final String LOGIN_PATH = "/buyer/login";

    private final BuyerContext buyerContext;
    private final BuyerBindingService bindingService;
    private final AgentPlatformProperties properties;

    public BuyerBindController(BuyerContext buyerContext,
                               BuyerBindingService bindingService,
                               AgentPlatformProperties properties) {
        this.buyerContext = buyerContext;
        this.bindingService = bindingService;
        this.properties = properties;
    }

    /** 绑定页：展示待绑定的平台 id、当前绑定情况 */
    @GetMapping("/agent/bind")
    public String page(@RequestParam(value = "platform_buyer_id", required = false) String platformBuyerId,
                       @RequestParam(value = "msg", required = false) String msg,
                       @RequestParam(value = "error", required = false) String error,
                       Model model) {
        String self = "/agent/bind?platform_buyer_id=" + encode(platformBuyerId == null ? "" : platformBuyerId);
        Buyer buyer = buyerContext.current();
        if (buyer == null) {
            return "redirect:" + LOGIN_PATH + "?redirect=" + encode(self);
        }
        BuyerBinding binding = bindingService.findByPlatformId(platformBuyerId);
        model.addAttribute("buyerName", buyer.getUsername());
        model.addAttribute("platformBuyerId", platformBuyerId == null ? "" : platformBuyerId);
        model.addAttribute("boundBuyerId", binding == null ? null : binding.getBuyerId());
        model.addAttribute("boundToMe", binding != null && buyer.getId().equals(binding.getBuyerId()));
        model.addAttribute("defaultPlace", buyer.getDefaultPlace());
        model.addAttribute("msg", msg);
        model.addAttribute("error", error);
        model.addAttribute("baseUrl", properties.publicBaseUrl());
        return "agent/bind";
    }

    /** 提交绑定：成功后回「我的订单」，失败回本页带错误原因 */
    @PostMapping("/agent/bind")
    public String bind(@RequestParam("platform_buyer_id") String platformBuyerId) {
        Buyer buyer = buyerContext.current();
        String self = "/agent/bind?platform_buyer_id=" + encode(platformBuyerId == null ? "" : platformBuyerId);
        if (buyer == null) {
            return "redirect:" + LOGIN_PATH + "?redirect=" + encode(self);
        }
        try {
            bindingService.bind(platformBuyerId, buyer.getId(), "网页自助绑定");
            log.info("平台买家 {} 已绑定到商城账号 {}", platformBuyerId, buyer.getUsername());
            return "redirect:/agent/bind?platform_buyer_id=" + encode(platformBuyerId)
                    + "&msg=" + encode("绑定成功，回到智能体对话继续下单即可。");
        } catch (AgentApiException ex) {
            return "redirect:/agent/bind?platform_buyer_id=" + encode(platformBuyerId)
                    + "&error=" + encode(ex.getMessage());
        }
    }

    private String encode(String text) {
        return UriUtils.encode(text == null ? "" : text, StandardCharsets.UTF_8);
    }
}
