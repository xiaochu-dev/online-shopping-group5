package com.group5.shop.agent.checkout.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * 结算会话的请求 / 响应体，字段名与《智能体接入协议》第 4 节逐字对应。
 *
 * <p>为什么用一个容器类放全部 record：编译产物是干净的 {@code Outer$Inner} 类，不会
 * 在包里撒一地 10 行的小文件；同时 {@code AgentCheckoutDtos.LineItemView} 这种写法
 * 在控制器里一眼能看出「这是对外契约，不是内部对象」。</p>
 *
 * <p>命名不做全局 Jackson 蛇形策略：那会改到其它模块的响应字段。这里用
 * {@code @JsonProperty} 逐个标，影响面只在本模块。</p>
 *
 * @author 周到（第 6 次迭代）
 */
public final class AgentCheckoutDtos {

    private AgentCheckoutDtos() {
        throw new UnsupportedOperationException("契约容器不允许实例化");
    }

    // ==================================================================
    // 请求
    // ==================================================================

    /**
     * 平台买家（12-15 补充澄清：统一四字段，全部可选）。
     *
     * <p>{@code id/name/email} 只是平台侧标识，不参与商城账号归属；
     * 身份锚是 {@code phone}——{@code complete} 时按它匹配商城账号，
     * 未注册就自动建号（见 {@code BuyerIdentityService}）。</p>
     */
    public record BuyerRef(@JsonProperty("id") String id,
                           @JsonProperty("name") String name,
                           @JsonProperty("email") String email,
                           @JsonProperty("phone") String phone) {
    }

    /** 收货地址（12-15 补充澄清：complete 的可选字段，未传也能生成待支付单） */
    public record ShippingAddress(@JsonProperty("recipient") String recipient,
                                  @JsonProperty("phone") String phone,
                                  @JsonProperty("address") String address) {
    }

    /** 请求里的一行：商品 id + 数量 */
    public record LineItemRef(@JsonProperty("id") String id,
                              @JsonProperty("quantity") Integer quantity) {
    }

    /** 创建会话的请求体（协议 4.1） */
    public record CreateSessionRequest(@JsonProperty("buyer") BuyerRef buyer,
                                       @JsonProperty("line_items") List<LineItemRef> lineItems,
                                       @JsonProperty("currency") String currency) {
    }

    /** 改明细的请求体（协议 4.2）：全量替换 */
    public record UpdateSessionRequest(@JsonProperty("line_items") List<LineItemRef> lineItems) {
    }

    /**
     * 完成下单的请求体（协议 4.4 / 12-15 补充澄清）。
     *
     * <ul>
     *   <li>{@code buyer.phone}：身份锚，按手机号找/建商城账号，订单必须归属注册账号</li>
     *   <li>{@code shipping_address}：可选；传了就写进订单快照，不传也照常生成待支付单</li>
     * </ul>
     */
    public record CompleteRequest(@JsonProperty("buyer") BuyerRef buyer,
                                  @JsonProperty("shipping_address") ShippingAddress shippingAddress) {
    }

    // ==================================================================
    // 响应
    // ==================================================================

    /** 明细行：{@code unit_price} / {@code line_total} 都是整数「分」 */
    public record LineItemView(String id,
                               String name,
                               int quantity,
                               @JsonProperty("unit_price") long unitPrice,
                               @JsonProperty("line_total") long lineTotal) {
    }

    /** 金额项：{@code {label: "subtotal"|"total", amount: 分}} */
    public record TotalView(String label, long amount) {
    }

    /** 给智能体转发给顾客的提示，如「库存不足」「订单已生成」 */
    public record MessageView(String type, String content) {
    }

    /** 自描述链接 */
    public record LinkView(String rel, String href) {
    }

    /** 完成下单后带回的订单信息 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderView(String id,
                            @JsonProperty("checkout_session_id") String checkoutSessionId,
                            @JsonProperty("permalink_url") String permalinkUrl,
                            @JsonProperty("order_no") String orderNo,
                            String status) {
    }

    /**
     * 会话的权威状态（协议 4.1 / 4.2 / 4.3 / 4.4 共用同一个结构）。
     *
     * <p>{@code order} 只在已完成时出现，其余情况整字段省略，避免智能体把 null
     * 当成「订单生成失败」。</p>
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SessionResponse(String id,
                                  String status,
                                  String currency,
                                  @JsonProperty("line_items") List<LineItemView> lineItems,
                                  List<TotalView> totals,
                                  List<MessageView> messages,
                                  List<LinkView> links,
                                  @JsonProperty("expires_at") String expiresAt,
                                  OrderView order) {
    }

    /** 协议第 7 节的错误对象；{@code order} 仅在幂等冲突时出现，用于把原订单带回 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ErrorResponse(String type,
                                String code,
                                String message,
                                String param,
                                OrderView order) {
    }
}
