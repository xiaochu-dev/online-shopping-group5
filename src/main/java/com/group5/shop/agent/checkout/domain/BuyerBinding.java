package com.group5.shop.agent.checkout.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 平台买家 ↔ 本地账号绑定，对应表 {@code agent_buyer_binding}。
 *
 * <p>协议里智能体只知道 `buyer: {id, name}`，没有商城的登录态；这笔订单记在谁名下
 * 由我们自己定。这里的选择是「显式绑定」：买家登录商城后把平台 buyer.id 认领到
 * 自己的账号下，之后智能体拿这个 id 下单才会被接受。</p>
 *
 * <p>为什么不按邮箱自动匹配：{@code buyer} 表里没有邮箱列（迭代 2 定稿的五字段），
 * 硬加一列会把账号模型和平台字段绑死；而不匹配又直接挂给某个真实用户，等于
 * 「别人替你下单」。显式绑定两种风险都没有。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@TableName("agent_buyer_binding")
public class BuyerBinding {

    @TableId(type = IdType.INPUT)
    private String platformBuyerId;

    private Long buyerId;

    private String note;

    private Long createdAt;

    private Long updatedAt;

    public String getPlatformBuyerId() {
        return platformBuyerId;
    }

    public void setPlatformBuyerId(String platformBuyerId) {
        this.platformBuyerId = platformBuyerId;
    }

    public Long getBuyerId() {
        return buyerId;
    }

    public void setBuyerId(Long buyerId) {
        this.buyerId = buyerId;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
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
}
