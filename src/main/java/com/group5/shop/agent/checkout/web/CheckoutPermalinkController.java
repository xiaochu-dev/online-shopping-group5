package com.group5.shop.agent.checkout.web;

import com.group5.shop.buyer.context.BuyerContext;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.common.exception.ErrorCode;
import com.group5.shop.portal.domain.Intent;
import com.group5.shop.portal.domain.IntentMapper;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * 订单回跳页（第 6 次迭代 6-04）。
 *
 * <p>协议 4.4 的 {@code permalink_url} 是「买家回 Web 商城看订单 / 支付 / 物流」的地方。
 * 这里给一个<b>按订单号</b>的稳定地址：智能体把 {@code https://<站点>/orders/SO20261213000007}
 * 交给顾客，顾客点开先登录，再按订单状态跳转——未付款去支付页，其余去「我的订单」。</p>
 *
 * <h2>为什么不用内部 id 拼链接</h2>
 * <p>内部 id 是自增数字，会被人拿去做顺序枚举；订单号带日期和流水，且不暴露表规模。
 * 更重要的是订单号是单据上打印的那个号，客服核对时对得上。</p>
 *
 * <h2>归属校验</h2>
 * <p>登录后必须核对 {@code intent.buyer_id == 当前买家}。不匹配与「订单不存在」返回同一个
 * 404 页面，避免用订单号试出别人的单是否存在。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Controller
public class CheckoutPermalinkController {

    private static final String LOGIN_PATH = "/buyer/login";

    private final BuyerContext buyerContext;
    private final IntentMapper intentMapper;

    public CheckoutPermalinkController(BuyerContext buyerContext, IntentMapper intentMapper) {
        this.buyerContext = buyerContext;
        this.intentMapper = intentMapper;
    }

    /**
     * 订单回跳入口。
     *
     * @param orderNo 订单号
     * @return 未登录跳登录页（带回跳地址）；待支付跳支付页；其余跳「我的订单」
     */
    @GetMapping("/orders/{orderNo}")
    public String detail(@PathVariable("orderNo") String orderNo) {
        String self = "/orders/" + orderNo;
        Buyer buyer = buyerContext.current();
        if (buyer == null) {
            return "redirect:" + LOGIN_PATH + "?redirect=" + encode(self);
        }
        Intent order = intentMapper.selectByOrderNo(orderNo);
        if (order == null || !buyer.getId().equals(order.getBuyerId())) {
            // 不区分「不存在」与「不是你的」：否则订单号可被用来探测别人的单
            throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在，或不属于当前账号");
        }
        if (IntentStatus.PENDING_PAYMENT.equals(order.getStatus())) {
            return "redirect:/pay/" + order.getId();
        }
        return "redirect:/my/orders";
    }

    private String encode(String text) {
        return UriUtils.encode(text == null ? "" : text, StandardCharsets.UTF_8);
    }
}
