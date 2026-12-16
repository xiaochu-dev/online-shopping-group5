package com.group5.shop.agent.checkout.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 结算会话，对应表 {@code agent_checkout_session}（第 6 次迭代 6-03 / 6-04）。
 *
 * <p>对齐《智能体接入协议》第 4、5 节：会话是结算的<b>权威</b>状态载体，
 * 三个状态 {@link #IN_PROGRESS} → {@link #COMPLETED} / {@link #CANCELED}，
 * 每次响应都把完整最新状态返回给智能体。</p>
 *
 * <h2>为什么把幂等键放在会话行上</h2>
 * <p>协议要求「重复请求返回缓存响应 + {@code Idempotent-Replayed: true}」。
 * 若另建一张重放表，就得存整段响应体；而结算会话的响应本来就能从这一行 + 明细重建，
 * 所以只记键（以及创建请求的指纹）即可：同一个键再来，按行重建响应，效果与缓存一致。</p>
 *
 * <h2>为什么订单号是唯一索引</h2>
 * <p>{@code uk_agent_checkout_order} 让「一个会话最多一张订单」变成数据库事实。
 * 换幂等键、并发提交、智能体重试都靠它兜底，不依赖应用层记得判重。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@TableName("agent_checkout_session")
public class CheckoutSession {

    /** 进行中：可改明细、可完成、可取消 */
    public static final String IN_PROGRESS = "in_progress";

    /** 已完成：已生成订单（订单本身是待支付，回 Web 商城付钱） */
    public static final String COMPLETED = "completed";

    /** 已取消：终局，不可再完成 */
    public static final String CANCELED = "canceled";

    @TableId(type = IdType.INPUT)
    private String id;

    /** 平台侧 buyer.id，创建时定下 */
    private String platformBuyerId;

    /** 平台侧 buyer.name，仅作展示 */
    private String platformBuyerName;

    /** 本地买家 id：创建时占 0，complete 按 buyer.phone 解析/自动建号后回写 */
    private Long buyerId;

    private String currency;

    private String status;

    private Long totalCents;

    private String createKey;

    /** 创建请求体指纹，用于识别「同键不同请求」 */
    private String createHash;

    private String completeKey;

    private String cancelKey;

    private Long orderId;

    private String orderNo;

    private Long createdAt;

    private Long updatedAt;

    private Long expiresAt;

    private Long completedAt;

    private Long canceledAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getPlatformBuyerId() {
        return platformBuyerId;
    }

    public void setPlatformBuyerId(String platformBuyerId) {
        this.platformBuyerId = platformBuyerId;
    }

    public String getPlatformBuyerName() {
        return platformBuyerName;
    }

    public void setPlatformBuyerName(String platformBuyerName) {
        this.platformBuyerName = platformBuyerName;
    }

    public Long getBuyerId() {
        return buyerId;
    }

    public void setBuyerId(Long buyerId) {
        this.buyerId = buyerId;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getTotalCents() {
        return totalCents;
    }

    public void setTotalCents(Long totalCents) {
        this.totalCents = totalCents;
    }

    public String getCreateKey() {
        return createKey;
    }

    public void setCreateKey(String createKey) {
        this.createKey = createKey;
    }

    public String getCreateHash() {
        return createHash;
    }

    public void setCreateHash(String createHash) {
        this.createHash = createHash;
    }

    public String getCompleteKey() {
        return completeKey;
    }

    public void setCompleteKey(String completeKey) {
        this.completeKey = completeKey;
    }

    public String getCancelKey() {
        return cancelKey;
    }

    public void setCancelKey(String cancelKey) {
        this.cancelKey = cancelKey;
    }

    public Long getOrderId() {
        return orderId;
    }

    public void setOrderId(Long orderId) {
        this.orderId = orderId;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    public Long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Long updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Long getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Long expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Long getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Long completedAt) {
        this.completedAt = completedAt;
    }

    public Long getCanceledAt() {
        return canceledAt;
    }

    public void setCanceledAt(Long canceledAt) {
        this.canceledAt = canceledAt;
    }

    /** 是否已过期（过期按「不存在」处理） */
    public boolean expired(long now) {
        return expiresAt != null && expiresAt > 0 && expiresAt <= now;
    }

    public boolean inProgress() {
        return IN_PROGRESS.equals(status);
    }

    public boolean completed() {
        return COMPLETED.equals(status);
    }

    public boolean canceled() {
        return CANCELED.equals(status);
    }

    @Override
    public String toString() {
        return "CheckoutSession{id='" + id + "', status='" + status + "', buyerId=" + buyerId
                + ", totalCents=" + totalCents + ", orderId=" + orderId + '}';
    }
}
