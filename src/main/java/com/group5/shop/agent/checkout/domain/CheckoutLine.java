package com.group5.shop.agent.checkout.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 结算会话明细，对应表 {@code agent_checkout_line}。
 *
 * <p>一行 = 一个商品 + 数量 + 会话当时看到的单价。单价是<b>快照</b>：
 * 商品之后改价，已有会话的估价不变；真正下单时 {@code complete} 会重新取现价，
 * 并把差额体现在最终总额里（协议把会话的金额定为「权威」，所以完成前必须刷新一次）。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@TableName("agent_checkout_line")
public class CheckoutLine {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sessionId;

    private Long productId;

    private String productName;

    private Integer quantity;

    private Long unitPriceCents;

    private Long createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public Long getProductId() {
        return productId;
    }

    public void setProductId(Long productId) {
        this.productId = productId;
    }

    public String getProductName() {
        return productName;
    }

    public void setProductName(String productName) {
        this.productName = productName;
    }

    public Integer getQuantity() {
        return quantity;
    }

    public void setQuantity(Integer quantity) {
        this.quantity = quantity;
    }

    public Long getUnitPriceCents() {
        return unitPriceCents;
    }

    public void setUnitPriceCents(Long unitPriceCents) {
        this.unitPriceCents = unitPriceCents;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    /** 本行小计（分） */
    public long lineTotal() {
        return (unitPriceCents == null ? 0L : unitPriceCents) * (quantity == null ? 0 : quantity);
    }

    @Override
    public String toString() {
        return "CheckoutLine{productId=" + productId + ", quantity=" + quantity
                + ", unitPriceCents=" + unitPriceCents + '}';
    }
}
