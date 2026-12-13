package com.group5.shop.agent.checkout.service;

import com.group5.shop.agent.checkout.config.AgentPlatformProperties;
import com.group5.shop.agent.checkout.domain.CheckoutLine;
import com.group5.shop.agent.checkout.domain.CheckoutSession;
import com.group5.shop.agent.checkout.support.ProductIdCodec;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.LineItemView;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.LinkView;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.MessageView;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.OrderView;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.SessionResponse;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.TotalView;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 把库里的会话 + 明细拼成协议要求的响应结构。
 *
 * <p>集中在一处的好处：创建、查询、修改、取消、完成五个端点返回的结构永远一致，
 * 不会出现「创建时有 links、查询时没有」这类漂移；金额也只在这里算一次，
 * 不会两个端点算出两个总数。</p>
 *
 * <p>金额口径：{@code subtotal} 与 {@code total} 目前相等（课程没有运费、税、折扣），
 * 但两者都输出——协议示例里就分两条，智能体可能按 label 取值。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Component
public class CheckoutViewAssembler {

    private final AgentPlatformProperties properties;

    public CheckoutViewAssembler(AgentPlatformProperties properties) {
        this.properties = properties;
    }

    /**
     * 组装会话响应。
     *
     * @param session 会话行
     * @param lines   明细（按提交顺序）
     * @return 协议 4.1 的结构；已完成时额外带 {@code order}
     */
    public SessionResponse assemble(CheckoutSession session, List<CheckoutLine> lines) {
        List<LineItemView> items = new ArrayList<>(lines.size());
        long subtotal = 0;
        for (CheckoutLine line : lines) {
            items.add(new LineItemView(
                    ProductIdCodec.format(line.getProductId()),
                    line.getProductName(),
                    line.getQuantity() == null ? 0 : line.getQuantity(),
                    line.getUnitPriceCents() == null ? 0 : line.getUnitPriceCents(),
                    line.lineTotal()));
            subtotal += line.lineTotal();
        }

        List<TotalView> totals = List.of(
                new TotalView("subtotal", subtotal),
                new TotalView("total", subtotal));

        List<LinkView> links = new ArrayList<>();
        links.add(new LinkView("self", properties.url("/checkout_sessions/" + session.getId())));
        if (session.inProgress()) {
            links.add(new LinkView("complete",
                    properties.url("/checkout_sessions/" + session.getId() + "/complete")));
            links.add(new LinkView("cancel",
                    properties.url("/checkout_sessions/" + session.getId() + "/cancel")));
        } else if (session.completed() && session.getOrderId() != null) {
            links.add(new LinkView("pay", permalink(session)));
        }

        return new SessionResponse(
                session.getId(),
                session.getStatus(),
                session.getCurrency(),
                items,
                totals,
                messages(session),
                links,
                iso(session.getExpiresAt()),
                orderOf(session));
    }

    /** 订单视图；未生成订单时返回 null（序列化时整字段省略） */
    public OrderView orderOf(CheckoutSession session) {
        if (session == null || session.getOrderId() == null) {
            return null;
        }
        return new OrderView(
                session.getOrderNo(),
                session.getId(),
                permalink(session),
                session.getOrderNo(),
                "pending_payment");
    }

    /** 买家回 Web 商城付款/查物流的稳定地址（按订单号，不随内部 id 变） */
    private String permalink(CheckoutSession session) {
        return properties.url("/orders/" + session.getOrderNo());
    }

    private List<MessageView> messages(CheckoutSession session) {
        if (session.completed()) {
            return List.of(new MessageView("info",
                    "订单已生成，请登录商城完成付款。订单号 " + session.getOrderNo()));
        }
        if (session.canceled()) {
            return List.of(new MessageView("info", "该结算会话已取消"));
        }
        return List.of();
    }

    private static String iso(Long millis) {
        return millis == null || millis <= 0 ? null : Instant.ofEpochMilli(millis).toString();
    }
}
