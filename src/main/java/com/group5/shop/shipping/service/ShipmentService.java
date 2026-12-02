package com.group5.shop.shipping.service;

import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.common.exception.ErrorCode;
import com.group5.shop.common.util.TimeUtils;
import com.group5.shop.shipping.domain.Carrier;
import com.group5.shop.shipping.domain.OrderDelivery;
import com.group5.shop.shipping.domain.OrderDeliveryMapper;
import com.group5.shop.shipping.domain.Shipment;
import com.group5.shop.shipping.domain.ShipmentMapper;
import com.group5.shop.shipping.port.OrderShipPort;
import com.group5.shop.shipping.port.OrderShipPort.OrderBrief;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** 发货、物流查询与买家收货（配送模块，胡成溯）。 */
@Service
public class ShipmentService {

    public record ShipmentView(OrderBrief order,
                               Shipment shipment,
                               String trackingStatus,
                               TrackingService.TrackingEvent latest,
                               List<TrackingService.TrackingEvent> events,
                               boolean canReceive,
                               long refreshMillis) {
    }

    public record BuyerDelivery(boolean hasTracking, String receiptLabel, long refreshMillis) {
    }

    private final ObjectProvider<OrderShipPort> orderPort;
    private final ShipmentMapper shipmentMapper;
    private final OrderDeliveryMapper deliveryMapper;
    private final TrackingService trackingService;

    public ShipmentService(ObjectProvider<OrderShipPort> orderPort, ShipmentMapper shipmentMapper,
                           OrderDeliveryMapper deliveryMapper, TrackingService trackingService) {
        this.orderPort = orderPort;
        this.shipmentMapper = shipmentMapper;
        this.deliveryMapper = deliveryMapper;
        this.trackingService = trackingService;
    }

    public boolean orderServiceAvailable() {
        return orderPort.getIfAvailable() != null;
    }

    public List<OrderBrief> pendingForSeller(Long sellerId) {
        OrderShipPort port = orderPort.getIfAvailable();
        if (port == null) {
            return List.of();
        }
        return Stream.of(IntentStatus.CONFIRMED, IntentStatus.PREPARED, IntentStatus.SHIPPED)
                .flatMap(status -> port.findBySeller(sellerId, status).stream())
                .filter(this::canDispatch)
                .sorted(Comparator.comparingLong(OrderBrief::createdAt).thenComparing(OrderBrief::intentId).reversed())
                .toList();
    }

    public OrderBrief pendingForSeller(Long intentId, Long sellerId) {
        return requireDispatchable(requireOrderPort(), intentId, sellerId);
    }

    /** 旧流程可能已将订单改为 shipped，实际没有对应的配送登记。 */
    public Set<Long> missingDispatch(List<Long> shippedIds) {
        if (shippedIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> missing = new HashSet<>(shippedIds);
        for (Shipment shipment : shipmentMapper.selectByIntents(shippedIds)) {
            missing.remove(shipment.getIntentId());
        }
        for (OrderDelivery delivery : deliveryMapper.selectByIntents(shippedIds)) {
            missing.remove(delivery.intentId());
        }
        return missing;
    }

    @Transactional
    public Shipment ship(Long intentId, Long sellerId, String carrier) {
        String carrierCode = Carrier.require(carrier);
        registerDispatch(intentId, sellerId, false);

        long now = TimeUtils.nowMillis();
        Shipment shipment = new Shipment();
        shipment.setIntentId(intentId);
        shipment.setCarrier(carrierCode);
        shipment.setTrackingNo(Shipment.trackingNoFor(intentId));
        shipment.setShippedAt(now);
        shipment.setCreatedAt(now);
        shipmentMapper.insert(shipment);
        return shipment;
    }

    @Transactional
    public void shipWithoutCarrier(Long intentId, Long sellerId) {
        registerDispatch(intentId, sellerId, true);
    }

    private void registerDispatch(Long intentId, Long sellerId, boolean withoutShipping) {
        OrderShipPort port = requireOrderPort();
        OrderBrief order = requireDispatchable(port, intentId, sellerId);
        port.markShipped(intentId, sellerId, order.status());
        deliveryMapper.insert(intentId, withoutShipping);
    }

    private OrderBrief requireDispatchable(OrderShipPort port, Long intentId, Long sellerId) {
        OrderBrief order = port.findOwned(intentId, sellerId);
        if (!canDispatch(order)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "订单须先确认，且只能选择一次发货方式");
        }
        return order;
    }

    private boolean canDispatch(OrderBrief order) {
        return (order.shippable() || IntentStatus.SHIPPED.equals(order.status()))
                && shipmentMapper.selectByIntent(order.intentId()) == null
                && deliveryMapper.selectByIntent(order.intentId()) == null;
    }

    @Transactional
    public void receive(Long intentId, Long buyerId) {
        OrderShipPort port = requireOrderPort();
        OrderBrief order = port.findOwnedByBuyer(intentId, buyerId);
        if (!IntentStatus.SHIPPED.equals(order.status())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "该订单当前无法确认收货");
        }

        long now = TimeUtils.nowMillis();
        OrderDelivery delivery = deliveryMapper.selectByIntent(intentId);
        Shipment shipment = shipmentMapper.selectByIntent(intentId);
        if ((delivery == null || !delivery.withoutShipping()) && !trackingService.canReceive(shipment, now)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "订单尚未到达待签收状态");
        }

        port.markReceived(intentId, buyerId, now);
        deliveryMapper.recordReceipt(intentId, now);
    }

    public Map<Long, BuyerDelivery> buyerDeliveries(List<Long> activeShipped, List<Long> finished) {
        Map<Long, BuyerDelivery> result = new HashMap<>();
        for (Shipment shipment : shipmentsByOrder(finished).values()) {
            result.put(shipment.getIntentId(), new BuyerDelivery(true, null, 0));
        }
        Map<Long, Shipment> shipments = shipmentsByOrder(activeShipped);
        Map<Long, OrderDelivery> deliveries = deliveriesByOrder(activeShipped);
        long now = TimeUtils.nowMillis();
        for (Long id : activeShipped) {
            Shipment shipment = shipments.get(id);
            OrderDelivery delivery = deliveries.get(id);
            if (shipment != null) {
                String action = trackingService.canReceive(shipment, now) ? "签收" : null;
                result.put(id, new BuyerDelivery(true, action, trackingService.refreshMillis(shipment, now)));
            } else if (delivery != null && delivery.withoutShipping()) {
                result.put(id, new BuyerDelivery(false, "确认收货", 0));
            }
        }
        return result;
    }

    /** 买家物流列表仅包含实际登记了运单的订单。 */
    public List<ShipmentView> forBuyer(Long buyerId) {
        OrderShipPort port = orderPort.getIfAvailable();
        if (port == null) {
            return List.of();
        }
        List<OrderBrief> orders = port.findByBuyer(buyerId, null);
        List<Long> ids = orders.stream().map(OrderBrief::intentId).toList();
        Map<Long, Shipment> shipments = shipmentsByOrder(ids);
        Map<Long, OrderDelivery> deliveries = deliveriesByOrder(List.copyOf(shipments.keySet()));
        long now = TimeUtils.nowMillis();
        return orders.stream()
                .filter(order -> shipments.containsKey(order.intentId()))
                .map(order -> trackingView(order, shipments.get(order.intentId()), deliveries.get(order.intentId()), now))
                .sorted(Comparator.comparingLong((ShipmentView view) -> view.shipment().getShippedAt()).reversed())
                .toList();
    }

    public ShipmentView detailForBuyer(Long buyerId, Long intentId) {
        OrderBrief order = requireOrderPort().findOwnedByBuyer(intentId, buyerId);
        Shipment shipment = shipmentMapper.selectByIntent(intentId);
        if (shipment == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "该订单没有运单");
        }
        return trackingView(order, shipment, deliveryMapper.selectByIntent(intentId), TimeUtils.nowMillis());
    }

    public Optional<Shipment> ofIntent(Long intentId) {
        return Optional.ofNullable(shipmentMapper.selectByIntent(intentId));
    }

    private ShipmentView trackingView(OrderBrief order, Shipment shipment, OrderDelivery delivery, long now) {
        List<TrackingService.TrackingEvent> events =
                trackingService.timeline(shipment, now, delivery == null ? null : delivery.receivedAt());
        TrackingService.TrackingEvent latest = events.get(0);
        for (TrackingService.TrackingEvent event : events) {
            if (event.done()) {
                latest = event;
            }
        }
        boolean shipped = IntentStatus.SHIPPED.equals(order.status());
        return new ShipmentView(order, shipment, latest.title(), latest, events,
                shipped && trackingService.canReceive(shipment, now),
                shipped ? trackingService.refreshMillis(shipment, now) : 0);
    }

    private Map<Long, Shipment> shipmentsByOrder(List<Long> ids) {
        Map<Long, Shipment> shipments = new HashMap<>();
        if (!ids.isEmpty()) {
            for (Shipment shipment : shipmentMapper.selectByIntents(ids)) {
                shipments.put(shipment.getIntentId(), shipment);
            }
        }
        return shipments;
    }

    private Map<Long, OrderDelivery> deliveriesByOrder(List<Long> ids) {
        Map<Long, OrderDelivery> deliveries = new HashMap<>();
        if (!ids.isEmpty()) {
            for (OrderDelivery delivery : deliveryMapper.selectByIntents(ids)) {
                deliveries.put(delivery.intentId(), delivery);
            }
        }
        return deliveries;
    }

    private OrderShipPort requireOrderPort() {
        OrderShipPort port = orderPort.getIfAvailable();
        if (port == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "订单服务尚未接入");
        }
        return port;
    }
}
