package com.group5.shop.payment.port;

/**
 * 支付域对外暴露的退款能力（订单域调用）。
 *
 * <p><b>为什么要这个接口</b>：取消订单时要「先退款、再回补库存」，退款逻辑在
 * {@code PaymentService}，取消逻辑在 {@code OrderStatusService}，而
 * {@code PaymentService} 已经依赖 {@code OrderStatusService}（付款要推进订单状态）。
 * 两边直接互相注入就是构造器循环依赖，Spring 启动时直接报
 * {@code The dependencies of some of the beans in the application context form a cycle}。</p>
 *
 * <p>让订单域只依赖这个接口、由支付域实现，依赖方向就变成单向：
 * 支付域 → 订单域 → 这个接口（实现仍在支付域），Spring 通过 {@code ObjectProvider}
 * 惰性取，启动不再成环。</p>
 *
 * <p><b>实现方必须幂等</b>：同一张单可能被客户和商家几乎同时取消，
 * 第二次调用不能再退一笔钱。</p>
 *
 * @author 周到（迭代 5 · C.1）
 */
public interface PaymentRefundPort {

    /**
     * 订单取消时原路退款。
     *
     * <p>没有支付单、未支付、已退款这三种情况都应安静返回，不算失败——
     * 它们说明「本来就不用退」，不是错误。</p>
     *
     * @param intentId 订单 id
     */
    void refundForCancelledOrder(Long intentId);
}
