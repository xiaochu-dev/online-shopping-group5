package com.group5.shop.shipping.domain;

/** 配送方式与买家实际确认收货的时间。 */
public record OrderDelivery(Long intentId, boolean withoutShipping, Long receivedAt) {
}
