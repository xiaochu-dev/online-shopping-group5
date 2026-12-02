package com.group5.shop.portal.controller;

import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.portal.contract.SellerContext;
import com.group5.shop.portal.domain.Intent;
import com.group5.shop.portal.service.OrderStatusService;
import com.group5.shop.portal.service.SellerIntentService;
import com.group5.shop.product.domain.Product;
import com.group5.shop.shipping.service.ShipmentService;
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

/** 卖家按商品管理订单，确认后由配送模块登记发货，收货由买家操作。 */
@Controller
public class SellerIntentController {

    private final SellerIntentService sellerIntentService;
    private final OrderStatusService orderStatusService;
    private final SellerContext sellerContext;
    private final ShipmentService shipmentService;

    public SellerIntentController(SellerIntentService sellerIntentService,
                                  OrderStatusService orderStatusService,
                                  SellerContext sellerContext, ShipmentService shipmentService) {
        this.sellerIntentService = sellerIntentService;
        this.orderStatusService = orderStatusService;
        this.sellerContext = sellerContext;
        this.shipmentService = shipmentService;
    }

    // ==================================================================
    // 商品列表
    // ==================================================================

    /** 我的商品：显示状态与未完成订单数 */
    @GetMapping("/admin/intents")
    public String productList(@RequestParam(value = "msg", required = false) String msg,
                              @RequestParam(value = "error", required = false) String error,
                              Model model) {
        Long sellerId = sellerContext.currentId();
        List<Product> products = sellerIntentService.productsOf(sellerId);
        Map<Long, Integer> counts = sellerIntentService.activeIntentCounts();

        model.addAttribute("products", products);
        model.addAttribute("counts", counts);
        model.addAttribute("msg", msg);
        model.addAttribute("error", error);
        model.addAttribute("sellerName", sellerContext.currentName());
        return "portal/seller-products";
    }

    // ==================================================================
    // 某商品的订单列表
    // ==================================================================

    @GetMapping("/admin/intents/{productId}")
    public String orders(@PathVariable("productId") Long productId,
                         @RequestParam(value = "status", required = false) String status,
                         @RequestParam(value = "msg", required = false) String msg,
                         @RequestParam(value = "error", required = false) String error,
                         Model model) {
        Long sellerId = sellerContext.currentId();
        Product product = sellerIntentService.requireOwnedProduct(productId, sellerId);
        String filter = normalizeStatus(status);
        List<Intent> orders = sellerIntentService.ordersOfProduct(productId, filter);

        model.addAttribute("product", product);
        model.addAttribute("orders", orders);
        model.addAttribute("missingDispatch", shipmentService.missingDispatch(orders.stream()
                .filter(order -> IntentStatus.SHIPPED.equals(order.getStatus())).map(Intent::getId).toList()));
        model.addAttribute("statusFilter", filter);
        model.addAttribute("statusCounts", sellerIntentService.statusCounts(productId));
        model.addAttribute("msg", msg);
        model.addAttribute("error", error);
        model.addAttribute("sellerName", sellerContext.currentName());
        return "portal/seller-intents";
    }

    // ==================================================================
    // 两个动作
    // ==================================================================

    /** 确认已支付的订单，回到发起确认的商品页。 */
    @PostMapping("/admin/intents/{intentId}/advance")
    public String advance(@PathVariable("intentId") Long intentId,
                          @RequestParam(value = "productId", required = false) Long productId,
                          @RequestParam(value = "status", required = false) String status) {
        Long sellerId = sellerContext.currentId();
        Long target = productId != null ? productId : sellerIntentService.productIdOf(intentId);
        try {
            orderStatusService.advance(intentId, sellerId);
            return backTo(target, status == null || status.isBlank() ? null : IntentStatus.CONFIRMED,
                    "msg", "订单已确认，请选择发货方式");
        } catch (BusinessException e) {
            return backTo(target, normalizeStatus(status), "error", e.getMessage());
        }
    }

    @PostMapping("/admin/intents/{intentId}/without-shipping")
    public String withoutShipping(@PathVariable("intentId") Long intentId,
                                  @RequestParam(value = "productId", required = false) Long productId,
                                  @RequestParam(value = "status", required = false) String status) {
        Long target = productId != null ? productId : sellerIntentService.productIdOf(intentId);
        try {
            shipmentService.shipWithoutCarrier(intentId, sellerContext.currentId());
            return backTo(target, status == null || status.isBlank() ? null : IntentStatus.SHIPPED,
                    "msg", "已登记无需发货，等待收货");
        } catch (BusinessException e) {
            return backTo(target, normalizeStatus(status), "error", e.getMessage());
        }
    }

    /**
     * 商家取消：交易完成之前都可以（含已发货）。
     *
     * @param reason 取消原因，可空
     */
    @PostMapping("/admin/intents/{intentId}/cancel")
    public String cancel(@PathVariable("intentId") Long intentId,
                         @RequestParam(value = "reason", required = false) String reason,
                         @RequestParam(value = "productId", required = false) Long productId,
                         @RequestParam(value = "status", required = false) String status) {
        Long sellerId = sellerContext.currentId();
        Long target = productId != null ? productId : sellerIntentService.productIdOf(intentId);
        try {
            orderStatusService.cancelBySeller(intentId, sellerId, reason);
            return backTo(target, normalizeStatus(status), "msg", "已取消该订单，库存已回补");
        } catch (BusinessException e) {
            return backTo(target, normalizeStatus(status), "error", e.getMessage());
        }
    }

    // ==================================================================
    // 工具
    // ==================================================================

    private String backTo(Long productId, String status, String key, String text) {
        StringBuilder url = new StringBuilder("redirect:/admin/intents");
        if (productId != null) {
            url.append('/').append(productId);
        }
        StringBuilder query = new StringBuilder();
        if (status != null && !status.isEmpty()) {
            query.append("status=").append(status);
        }
        if (query.length() > 0) {
            query.append('&');
        }
        query.append(key).append('=').append(encode(text));
        return url.append('?').append(query).toString();
    }

    /** 只接受七种流转态与 cancelled，其他值视为「不筛选」，避免把任意串拼进 SQL */
    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String value = status.trim();
        return switch (value) {
            case IntentStatus.CREATED, IntentStatus.PENDING_PAYMENT, IntentStatus.PAID,
                 IntentStatus.CONFIRMED, IntentStatus.PREPARED,
                 IntentStatus.SHIPPED, IntentStatus.COMPLETED, IntentStatus.CANCELLED -> value;
            default -> null;
        };
    }

    private String encode(String text) {
        return UriUtils.encode(text == null ? "" : text, StandardCharsets.UTF_8);
    }
}
