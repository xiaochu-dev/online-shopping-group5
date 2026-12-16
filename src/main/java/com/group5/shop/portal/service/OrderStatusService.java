package com.group5.shop.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.common.exception.ErrorCode;
import com.group5.shop.common.util.TimeUtils;
import com.group5.shop.payment.port.PaymentRefundPort;
import com.group5.shop.portal.domain.Intent;
import com.group5.shop.portal.domain.IntentMapper;
import com.group5.shop.portal.domain.OrderLine;
import com.group5.shop.portal.domain.OrderLineMapper;
import com.group5.shop.portal.port.StockBatchPort;
import com.group5.shop.product.domain.Product;
import com.group5.shop.product.domain.ProductMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/** 订单流转与取消。支付、商家确认、发货和买家收货各有独立入口。 */
@Service
public class OrderStatusService {

    /** 商家取消未填原因时的默认文案 */
    private static final String DEFAULT_SELLER_CANCEL_REASON = "商家取消了订单";

    /** 客户取消未填原因时的默认文案 */
    private static final String DEFAULT_BUYER_CANCEL_REASON = "客户取消了订单";

    /** 系统取消（待支付超时）未填原因时的默认文案 */
    private static final String DEFAULT_SYSTEM_CANCEL_REASON = "超时未支付，系统自动取消";

    private final IntentMapper intentMapper;
    private final OrderLineMapper orderLineMapper;
    private final ProductMapper productMapper;
    private final ObjectProvider<StockBatchPort> stockBatchPort;
    private final ObjectProvider<PaymentRefundPort> paymentRefundPort;

    public OrderStatusService(IntentMapper intentMapper,
                              OrderLineMapper orderLineMapper,
                              ProductMapper productMapper,
                              ObjectProvider<StockBatchPort> stockBatchPort,
                              ObjectProvider<PaymentRefundPort> paymentRefundPort) {
        this.intentMapper = intentMapper;
        this.orderLineMapper = orderLineMapper;
        this.productMapper = productMapper;
        this.stockBatchPort = stockBatchPort;
        this.paymentRefundPort = paymentRefundPort;
    }

    // ==================================================================
    // 订单确认、发货与收货
    // ==================================================================

    @Transactional
    public Intent advance(Long intentId, Long sellerId) {
        Intent intent = requireSellerOrder(intentId, sellerId);
        if (!IntentStatus.PAID.equals(intent.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "只有已支付的订单才能确认");
        }
        return move(intent, IntentStatus.CONFIRMED, null);
    }

    @Transactional
    public void markShipped(Long intentId, Long sellerId, String expectedStatus) {
        Intent intent = requireSellerOrder(intentId, sellerId);
        if (!intent.getStatus().equals(expectedStatus)
                || !(IntentStatus.canChooseDelivery(expectedStatus) || IntentStatus.SHIPPED.equals(expectedStatus))) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "订单当前无法发货，请刷新后重试");
        }
        // 12-15 补充澄清：complete 未传 shipping_address 的订单也能生成，
        // 但发货前必须有有效收货地址，否则禁止发货
        if (!StringUtils.hasText(intent.getTradeAddress())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "订单缺少有效收货地址，请补填收货地址后再发货");
        }
        move(intent, IntentStatus.SHIPPED, null);
    }

    @Transactional
    public void markReceived(Long intentId, Long buyerId, long receivedAt) {
        Intent intent = requireIntent(intentId);
        if (buyerId == null || !buyerId.equals(intent.getBuyerId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在或不属于当前客户");
        }
        if (!IntentStatus.SHIPPED.equals(intent.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "该订单当前无法确认收货");
        }
        move(intent, IntentStatus.COMPLETED, receivedAt);
    }

    private Intent move(Intent intent, String status, Long finishedAt) {
        Intent patch = new Intent();
        patch.setStatus(status);
        patch.setFinishedAt(finishedAt);
        if (transit(intent.getId(), intent.getStatus(), patch) != 1) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "订单状态已变化，请刷新后重试");
        }
        return intentMapper.selectById(intent.getId());
    }

    // ==================================================================
    // 客户付款：待支付 → 已支付（C.1）
    // ==================================================================

    /**
     * 付款成功回调：{@code pending_payment → paid}。
     *
     * <p><b>为什么写在这里而不是 {@code PaymentService}</b>：本类是 {@code intent.status}
     * 的唯一写入口。支付模块直接改状态的话，「谁能推进、什么时候能推进」这条规则就散成了两份，
     * 以后加一种支付渠道就要再记一次。</p>
     *
     * <p>条件更新 {@code WHERE status = 'pending_payment'}：付款请求与超时取消可能几乎同时到达，
     * 先查后改会让两边都通过校验——钱收进来了、单却被超时任务取消了。
     * 影响行数为 0 时抛出异常，让支付事务整体回滚，支付单也不会被置成已支付。</p>
     *
     * @param intentId 订单 id
     * @param buyerId  当前登录买家 id
     * @return 推进后的订单
     * @throws BusinessException 订单不存在/不属于该买家、当前状态不允许支付、并发下状态已变
     */
    @Transactional
    public Intent markPaid(Long intentId, Long buyerId) {
        Intent intent = requireIntent(intentId);
        if (buyerId == null || !buyerId.equals(intent.getBuyerId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在或不属于当前客户");
        }
        if (!IntentStatus.PENDING_PAYMENT.equals(intent.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "订单当前状态「" + IntentStatus.labelOf(intent.getStatus())
                            + "」不能支付，可能已超时取消或已付款，请刷新后查看");
        }

        Intent patch = new Intent();
        patch.setStatus(IntentStatus.PAID);
        int updated = transit(intentId, IntentStatus.PENDING_PAYMENT, patch);
        if (updated != 1) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "订单状态已变化，请刷新后重试");
        }
        return intentMapper.selectById(intentId);
    }

    // ==================================================================
    // 两条取消关闸线
    // ==================================================================

    /**
     * 客户取消：{@code created / confirmed / prepared} 可取消，{@code shipped} 之后不可。
     *
     * @param intentId 订单 id
     * @param buyerId  当前登录买家 id
     * @param reason   取消原因，可空
     * @return 取消后的订单
     * @throws BusinessException 订单不存在/不属于该买家、已经发货或已终局
     */
    @Transactional
    public Intent cancelByBuyer(Long intentId, Long buyerId, String reason) {
        Intent intent = requireIntent(intentId);
        if (buyerId == null || !buyerId.equals(intent.getBuyerId())) {
            // 不区分「不存在」与「不是你的」，避免用报错差异探测别人的单号
            throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在或不属于当前客户");
        }
        if (!IntentStatus.canBuyerCancel(intent.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "订单已「" + IntentStatus.labelOf(intent.getStatus())
                            + "」，不能再取消（商家开始发货后客户不可取消）");
        }
        return cancel(intent, IntentStatus.CANCELLED_BY_BUYER, reason, DEFAULT_BUYER_CANCEL_REASON);
    }

    /**
     * 商家取消：{@code completed} 之前都可取消（含已发货的 {@code shipped}）。
     *
     * @param intentId 订单 id
     * @param sellerId 当前登录卖家 id
     * @param reason   取消原因，可空
     * @return 取消后的订单
     * @throws BusinessException 订单不存在/不属于该卖家、已完成或已取消
     */
    @Transactional
    public Intent cancelBySeller(Long intentId, Long sellerId, String reason) {
        Intent intent = requireSellerOrder(intentId, sellerId);
        if (!IntentStatus.canSellerCancel(intent.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "订单已「" + IntentStatus.labelOf(intent.getStatus()) + "」，不能再取消");
        }
        return cancel(intent, IntentStatus.CANCELLED_BY_SELLER, reason, DEFAULT_SELLER_CANCEL_REASON);
    }

    // ==================================================================
    // 系统取消：待支付超时（C.1）
    // ==================================================================

    /**
     * 系统取消：只对 {@code pending_payment} 生效，用于「待支付超 24 小时」的定时任务。
     *
     * <p><b>幂等</b>：状态已经不是待支付时直接返回当前订单，不抛异常。定时任务按分钟扫表，
     * 上一轮扫到的单可能刚被客户付掉，此时报错只会让日志里堆满噪音。</p>
     *
     * @param intentId 订单 id
     * @param reason   取消原因，可空
     * @return 取消后的订单；状态已变则原样返回
     */
    @Transactional
    public Intent cancelBySystem(Long intentId, String reason) {
        Intent intent = requireIntent(intentId);
        if (!IntentStatus.canSystemCancel(intent.getStatus())) {
            return intent;
        }
        return cancel(intent, IntentStatus.CANCELLED_BY_SYSTEM, reason, DEFAULT_SYSTEM_CANCEL_REASON);
    }

    // ==================================================================
    // 内部
    // ==================================================================

    /**
     * 取消的公共流程：改状态 → 记取消方与时间 → 回补库存。
     *
     * <p>三件事必须在同一个事务里：状态改了但库存没回补，等于把货弄丢；
     * 库存回补了但状态没改，客户会看到「已取消的订单还能发货」。</p>
     */
    private Intent cancel(Intent intent, String cancelledBy, String reason, String defaultReason) {
        long now = TimeUtils.nowMillis();
        // 取消前的状态：决定要不要退款（已支付及之后的流转态才有钱可退）
        String from = intent.getStatus();
        Intent patch = new Intent();
        patch.setStatus(IntentStatus.CANCELLED);
        patch.setCancelledBy(cancelledBy);
        patch.setCancelledAt(now);
        patch.setFinishedAt(now);
        patch.setFailReason(StringUtils.hasText(reason) ? reason.trim() : defaultReason);

        int updated = transit(intent.getId(), intent.getStatus(), patch);
        if (updated != 1) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "订单状态已变化，请刷新后重试");
        }

        // 钱先退，货再回补：退款失败会抛异常，整笔事务回滚，订单仍是原状态，
        // 不会出现「单取消了、钱没退」这种对客户最坏的结果
        refundIfPaid(intent.getId(), from);
        restoreStockIfDeducted(intent.getId());
        return intentMapper.selectById(intent.getId());
    }

    /**
     * 已收过款的订单在取消时原路退款。
     *
     * <p>判断依据是取消前的状态而不是「有没有支付单」：{@code paid} 及之后的流转态
     * 说明钱进过账。待支付的单没有钱可退，直接跳过。</p>
     *
     * <p>支付域没接上时（{@code PaymentRefundPort} 不存在）只对未付款的单静默通过；
     * 已付款的单必须报错，否则会变成收了钱又把订单取消掉。</p>
     */
    private void refundIfPaid(Long intentId, String fromStatus) {
        if (!IntentStatus.isPaidOrLater(fromStatus)) {
            return;
        }
        PaymentRefundPort port = paymentRefundPort.getIfAvailable();
        if (port == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "退款服务尚未接入，无法取消已支付的订单");
        }
        port.refundForCancelledOrder(intentId);
    }

    /**
     * 取消时回补库存。
     *
     * <p><b>没有明细行就不回补</b>：迭代 1~3 的老意向单没扣过库存，
     * 无条件 +1 会让库存凭空变多（记录 §七 第 3 条的反面例子）。</p>
     */
    private void restoreStockIfDeducted(Long intentId) {
        List<OrderLine> lines = orderLineMapper.selectByIntentId(intentId);
        if (lines.isEmpty()) {
            return;
        }

        List<StockBatchPort.Demand> demands = new ArrayList<>(lines.size());
        for (OrderLine line : lines) {
            demands.add(new StockBatchPort.Demand(line.getProductId(), line.getQuantity()));
        }

        StockBatchPort port = stockBatchPort.getIfAvailable();
        if (port == null) {
            // 有明细却没有库存端口：说明商品域没接上，此时静默跳过会让库存永久少掉
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "库存回补服务尚未接入，无法取消订单（StockBatchPort 待商品域实现）");
        }
        port.restore(intentId, demands);
    }

    /**
     * 带「当前状态」条件的更新，防止并发下两次操作都成功。
     *
     * <p>用条件 UPDATE 而不是先查后改：两个窗口同时点「确认」，先查后改会让两次都通过校验，
     * 结果是同一张单被推进两格。</p>
     */
    private int transit(Long intentId, String fromStatus, Intent patch) {
        return intentMapper.update(null, Wrappers.<Intent>lambdaUpdate()
                .eq(Intent::getId, intentId)
                .eq(Intent::getStatus, fromStatus)
                .set(Intent::getStatus, patch.getStatus())
                .set(patch.getFinishedAt() != null, Intent::getFinishedAt, patch.getFinishedAt())
                .set(patch.getCancelledAt() != null, Intent::getCancelledAt, patch.getCancelledAt())
                .set(patch.getCancelledBy() != null, Intent::getCancelledBy, patch.getCancelledBy())
                .set(patch.getFailReason() != null, Intent::getFailReason, patch.getFailReason()));
    }

    private Intent requireIntent(Long intentId) {
        Intent intent = intentId == null ? null : intentMapper.selectById(intentId);
        if (intent == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        return intent;
    }

    /**
     * 取订单并校验商家归属。
     *
     * <p>{@code intent} 表没有 {@code seller_id}：订单属于商品，商品属于卖家。
     * 所以归属校验必须经过商品表，不能省。</p>
     *
     * <p><b>多件订单看明细</b>：B.2.3 允许一张订单含多件商品，而这些商品可能属于不同卖家。
     * 只按订单头的 {@code product_id}（首件）判定，会让第二个卖家永远推不动这张单，
     * 变成谁都处理不了的死单。所以改为「订单内<b>任一件</b>商品属于该卖家即可操作整单」，
     * 这是 B 没有要求按卖家拆单时最省事且不会卡死的口径。</p>
     */
    private Intent requireSellerOrder(Long intentId, Long sellerId) {
        Intent intent = requireIntent(intentId);
        if (sellerId == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在或不属于当前商家");
        }

        List<OrderLine> lines = orderLineMapper.selectByIntentId(intentId);
        List<Long> productIds = lines.isEmpty()
                ? List.of(intent.getProductId())
                : lines.stream().map(OrderLine::getProductId).distinct().toList();
        for (Long productId : productIds) {
            Product product = productMapper.selectById(productId);
            if (product != null && sellerId.equals(product.getSellerId())) {
                return intent;
            }
        }
        throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在或不属于当前商家");
    }
}
