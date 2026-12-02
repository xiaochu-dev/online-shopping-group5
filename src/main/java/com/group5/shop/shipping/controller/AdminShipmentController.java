package com.group5.shop.shipping.controller;

import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.portal.contract.SellerContext;
import com.group5.shop.shipping.domain.Carrier;
import com.group5.shop.shipping.domain.Shipment;
import com.group5.shop.shipping.port.OrderShipPort.OrderBrief;
import com.group5.shop.shipping.service.ShipmentService;
import com.group5.shop.shipping.view.ShipmentViews;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 卖家登记线下发货（胡成溯）。 */
@Controller
public class AdminShipmentController {

    private final ShipmentService shipmentService;
    private final SellerContext sellerContext;

    public AdminShipmentController(ShipmentService shipmentService, SellerContext sellerContext) {
        this.shipmentService = shipmentService;
        this.sellerContext = sellerContext;
    }

    @GetMapping("/admin/shipments")
    public String list(Model model) {
        return form(model, shipmentService.pendingForSeller(sellerContext.currentId()), null);
    }

    @GetMapping("/admin/shipments/{intentId}")
    public String detail(@PathVariable("intentId") Long intentId,
                         @RequestParam(value = "productId", required = false) Long productId,
                         Model model) {
        try {
            OrderBrief order = shipmentService.pendingForSeller(intentId, sellerContext.currentId());
            return form(model, List.of(order), productId);
        } catch (BusinessException e) {
            return "redirect:/admin/shipments?error=" + encode(e.getMessage());
        }
    }

    private String form(Model model, List<OrderBrief> orders, Long productId) {
        model.addAttribute("rows", orders.stream().map(ShipmentViews.Pending::new).toList());
        model.addAttribute("carriers", Carrier.ALL);
        model.addAttribute("sellerName", sellerContext.currentName());
        model.addAttribute("orderServiceAvailable", shipmentService.orderServiceAvailable());
        model.addAttribute("productId", productId);
        return "shipping/admin-shipments";
    }

    @PostMapping("/admin/shipments/{intentId}/ship")
    public String ship(@PathVariable("intentId") Long intentId,
                       @RequestParam("carrier") String carrier,
                       @RequestParam(value = "productId", required = false) Long productId) {
        try {
            Shipment shipment = shipmentService.ship(intentId, sellerContext.currentId(), carrier);
            String target = productId == null ? "/admin/shipments" : "/admin/intents/" + productId;
            return "redirect:" + target + "?msg=" + encode("已发货，运单号 " + shipment.getTrackingNo());
        } catch (BusinessException e) {
            String source = productId == null ? "" : "productId=" + productId + "&";
            return "redirect:/admin/shipments/" + intentId + "?" + source + "error=" + encode(e.getMessage());
        }
    }

    private String encode(String text) {
        return URLEncoder.encode(text == null ? "" : text, StandardCharsets.UTF_8);
    }
}
