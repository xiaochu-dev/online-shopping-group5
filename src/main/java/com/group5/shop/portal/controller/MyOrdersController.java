package com.group5.shop.portal.controller;

import com.group5.shop.buyer.context.BuyerContext;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.common.api.PageResult;
import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.portal.domain.OrderItem;
import com.group5.shop.portal.service.OrderHistoryService;
import com.group5.shop.shipping.service.ShipmentService;
import com.group5.shop.shipping.service.ShipmentService.BuyerDelivery;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** 买家订单列表、取消与收货。 */
@Controller
public class MyOrdersController {

    /** 买家登录页路径，与 {@code PortalController} 保持同一约定 */
    private static final String BUYER_LOGIN_PATH = "/buyer/login";

    private final OrderHistoryService orderHistoryService;
    private final BuyerContext buyerContext;

    private final ShipmentService shipmentService;

    public MyOrdersController(OrderHistoryService orderHistoryService, BuyerContext buyerContext,
                              ShipmentService shipmentService) {
        this.orderHistoryService = orderHistoryService;
        this.buyerContext = buyerContext;
        this.shipmentService = shipmentService;
    }

    /**
     * 我的订单列表：上半区「进行中」，下半区「已结束」（分页）。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数，默认 10
     */
    @GetMapping("/my/orders")
    public String list(@RequestParam(value = "page", required = false) Integer page,
                       @RequestParam(value = "size", required = false) Integer size,
                       Model model) {
        Buyer buyer = buyerContext.current();
        if (buyer == null) {
            return "redirect:" + BUYER_LOGIN_PATH + "?redirect=" + encode("/my/orders");
        }

        PageResult<OrderItem> result = orderHistoryService.list(buyer.getId(), page, size);
        List<OrderItem> active = orderHistoryService.activeList(buyer.getId());
        List<Long> shipped = active.stream()
                .filter(row -> IntentStatus.SHIPPED.equals(row.intent().getStatus()))
                .map(row -> row.intent().getId()).toList();
        List<Long> finished = result.getRecords().stream().map(row -> row.intent().getId()).toList();
        Map<Long, BuyerDelivery> deliveries = shipmentService.buyerDeliveries(shipped, finished);
        long refreshMillis = deliveries.values().stream().mapToLong(BuyerDelivery::refreshMillis)
                .filter(delay -> delay > 0).min().orElse(0);
        model.addAttribute("deliveries", deliveries);
        model.addAttribute("refreshMillis", refreshMillis);
        model.addAttribute("pageResult", result);
        model.addAttribute("activeIntents", active);
        model.addAttribute("buyerName", buyer.getUsername());
        return "portal/my-orders";
    }

    /**
     * 撤销自己的意向（迭代 3 新增）。
     *
     * <p>合法性由 {@link OrderHistoryService#cancel} 在 SQL 层原子判定（本人 + 仅排队中），
     * 失败时不区分「不存在」与「不可撤销」——避免用返回差异探测别人的单号。</p>
     *
     * @param id 意向 id
     */
    @PostMapping("/my/orders/{id}/cancel")
    public String cancel(@PathVariable("id") Long id) {
        Buyer buyer = buyerContext.current();
        if (buyer == null) {
            return "redirect:" + BUYER_LOGIN_PATH + "?redirect=" + encode("/my/orders");
        }

        boolean ok = orderHistoryService.cancel(buyer.getId(), id);
        if (ok) {
            return "redirect:/my/orders?msg=" + encode("订单已取消，库存已回补");
        }
        return "redirect:/my/orders?error=" + encode("取消失败：订单不存在，或已开始发货/已结束，不能取消");
    }

    @PostMapping("/my/orders/{id}/receive")
    public String receive(@PathVariable("id") Long id) {
        Buyer buyer = buyerContext.current();
        if (buyer == null) {
            return "redirect:" + BUYER_LOGIN_PATH + "?redirect=" + encode("/my/orders");
        }
        try {
            shipmentService.receive(id, buyer.getId());
            return "redirect:/my/orders?msg=" + encode("已确认收货，交易完成");
        } catch (BusinessException e) {
            return "redirect:/my/orders?error=" + encode(e.getMessage());
        }
    }

    private String encode(String text) {
        return UriUtils.encode(text, StandardCharsets.UTF_8);
    }
}
