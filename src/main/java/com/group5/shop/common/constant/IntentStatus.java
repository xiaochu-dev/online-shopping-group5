package com.group5.shop.common.constant;

/**
 * 订单状态。支付后由商家确认和安排发货，买家收货后订单完成。
 * 保留 prepared 和早期常量，以读取历史订单。
 */
public final class IntentStatus {

    // ==================================================================
    // 七个流转态
    // ==================================================================

    /** 客户下单：订单刚落库，同事务内即转 {@link #PENDING_PAYMENT} */
    public static final String CREATED = "created";

    /** 待支付：支付单已生成，等待客户付款；超 24 小时未付由系统取消 */
    public static final String PENDING_PAYMENT = "pending_payment";

    /** 已支付：客户付款成功，<b>商家从这一刻起才能确认订单</b> */
    public static final String PAID = "paid";

    /** 商家确认：商家已受理，开始备货 */
    public static final String CONFIRMED = "confirmed";

    /** 历史订单的备货完成状态，可继续安排发货 */
    public static final String PREPARED = "prepared";

    /** 开始发货：货已出库，<b>客户从此刻起不可取消</b> */
    public static final String SHIPPED = "shipped";

    /** 交易完成：终局，买卖双方都不能再取消；售后在此之后发生 */
    public static final String COMPLETED = "completed";

    // ==================================================================
    // 终局结果
    // ==================================================================

    /** 已取消：终局结果，与 {@link #COMPLETED} 平级；谁取消的看 cancelled_by */
    public static final String CANCELLED = "cancelled";

    // ==================================================================
    // 迁移兼容（迭代 1~3 的存量取值，新代码不写）
    // ==================================================================

    /** @deprecated 迭代 3 的「排队中」，迁移后为 {@link #CREATED} */
    @Deprecated
    public static final String PENDING = "pending";

    /** @deprecated 迭代 3 的「交易中」，迁移后为 {@link #CONFIRMED} */
    @Deprecated
    public static final String TRADING = "trading";

    /** @deprecated 迭代 3 的「交易成功」，迁移后为 {@link #COMPLETED} */
    @Deprecated
    public static final String SUCCESS = "success";

    /** @deprecated 迭代 3 的「交易失败」，迁移后为 {@link #CANCELLED} */
    @Deprecated
    public static final String FAILED = "failed";

    /** 取消方：客户自己取消 */
    public static final String CANCELLED_BY_BUYER = "buyer";

    /** 取消方：商家取消 */
    public static final String CANCELLED_BY_SELLER = "seller";

    /** 取消方：系统取消（待支付超时） */
    public static final String CANCELLED_BY_SYSTEM = "system";

    public static boolean canChooseDelivery(String status) {
        return CONFIRMED.equals(status) || PREPARED.equals(status);
    }

    private IntentStatus() {
        throw new UnsupportedOperationException("常量类不允许实例化");
    }

    // ==================================================================
    // 展示
    // ==================================================================

    /**
     * 状态值 → 页面展示的中文名。
     *
     * @param status 状态值
     * @return 中文名；未知值返回「未知状态」
     */
    public static String labelOf(String status) {
        if (status == null) {
            return "未知状态";
        }
        return switch (status) {
            case CREATED -> "客户下单";
            case PENDING_PAYMENT -> "待支付";
            case PAID -> "已支付";
            case CONFIRMED -> "商家确认";
            case PREPARED -> "备货完成";
            case SHIPPED -> "开始发货";
            case COMPLETED -> "交易完成";
            case CANCELLED -> "已取消";
            // 以下仅迁移期可见，避免存量单在页面上显示「未知状态」
            case PENDING -> "排队中（旧）";
            case TRADING -> "交易中（旧）";
            case SUCCESS -> "交易成功（旧）";
            case FAILED -> "交易失败（旧）";
            default -> "未知状态";
        };
    }

    /**
     * 取消方的中文名，用于「您已取消 / 商家已取消 / 超时已取消」这类文案。
     *
     * @param cancelledBy {@code buyer} / {@code seller} / {@code system} / {@code null}
     * @return 文案；未知返回空串
     */
    public static String cancelSideLabel(String cancelledBy) {
        if (CANCELLED_BY_BUYER.equals(cancelledBy)) {
            return "您已取消";
        }
        if (CANCELLED_BY_SELLER.equals(cancelledBy)) {
            return "商家已取消";
        }
        if (CANCELLED_BY_SYSTEM.equals(cancelledBy)) {
            return "超时未支付，系统已取消";
        }
        return "";
    }

    // ==================================================================
    // 状态机
    // ==================================================================

    /** 履约的下一状态，具体操作权限由订单和配送服务校验。 */
    public static String next(String status) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case PAID -> CONFIRMED;
            case CONFIRMED, PREPARED -> SHIPPED;
            case SHIPPED -> COMPLETED;
            default -> null;
        };
    }

    /**
     * 是否允许从 {@code from} 流转到 {@code to}。
     *
     * <p>除履约链之外，另有两段由系统/客户驱动、{@link #next(String)} 不覆盖的合法流转：
     * {@code created → pending_payment}（下单事务内落支付单）、
     * {@code pending_payment → paid}（付款成功回调）。</p>
     *
     * <p>跳级（created → shipped）、倒退、终局后再改，全部为非法。</p>
     *
     * @param from 当前状态
     * @param to   目标状态
     * @return 合法返回 true
     */
    public static boolean canTransit(String from, String to) {
        if (from == null || to == null) {
            return false;
        }
        if (CREATED.equals(from) && PENDING_PAYMENT.equals(to)) {
            return true;
        }
        if (PENDING_PAYMENT.equals(from) && PAID.equals(to)) {
            return true;
        }
        String n = next(from);
        return n != null && n.equals(to);
    }

    /**
     * 客户能否取消（C.1：{@code shipped} 之前，含已支付的单）。
     *
     * <p>{@code paid} 起取消要先原路退款，退款动作由
     * {@code OrderStatusService} 在取消流程里触发，见 {@code PaymentRefundPort}。</p>
     *
     * @param status 当前状态
     * @return 可取消返回 true
     */
    public static boolean canBuyerCancel(String status) {
        return CREATED.equals(status) || PENDING_PAYMENT.equals(status) || PAID.equals(status)
                || CONFIRMED.equals(status) || PREPARED.equals(status);
    }

    /**
     * 商家能否取消（B.1.3：交易完成<b>之前</b>，含 shipped）。
     *
     * @param status 当前状态
     * @return 可取消返回 true
     */
    public static boolean canSellerCancel(String status) {
        return canBuyerCancel(status) || SHIPPED.equals(status);
    }

    /**
     * 系统能否取消——只允许待支付超时这一种情况。
     *
     * @param status 当前状态
     * @return 可取消返回 true
     */
    public static boolean canSystemCancel(String status) {
        return PENDING_PAYMENT.equals(status);
    }

    /**
     * 是否「进行中」（未到终局）：我的订单页的进行中区块按此分区。
     *
     * @param status 状态值
     * @return 进行中返回 true
     */
    public static boolean isActive(String status) {
        return CREATED.equals(status) || PENDING_PAYMENT.equals(status) || PAID.equals(status)
                || CONFIRMED.equals(status) || PREPARED.equals(status) || SHIPPED.equals(status);
    }

    /**
     * 是否终局（completed / cancelled，含存量 success / failed）。
     *
     * @param status 状态值
     * @return 终局返回 true
     */
    public static boolean isTerminal(String status) {
        return COMPLETED.equals(status) || CANCELLED.equals(status)
                || SUCCESS.equals(status) || FAILED.equals(status);
    }

    /**
     * 是否已付款（{@link #PAID} 及其之后的流转态）。
     *
     * <p>取消时是否需要退款、商家能否推进，都以此为准。</p>
     *
     * @param status 状态值
     * @return 已付款返回 true
     */
    public static boolean isPaidOrLater(String status) {
        return PAID.equals(status) || CONFIRMED.equals(status) || PREPARED.equals(status)
                || SHIPPED.equals(status) || COMPLETED.equals(status);
    }

    /**
     * 是否可撤销——<b>过渡期兼容方法</b>。
     *
     * @param status 状态值
     * @return 可撤销返回 true
     */
    public static boolean cancellable(String status) {
        return canBuyerCancel(status) || PENDING.equals(status);
    }

    // ==================================================================
    // 迁移映射
    // ==================================================================

    /**
     * 旧状态值 → 新状态值。
     *
     * <ul>
     *   <li>{@code pending → pending_payment}：迭代 3 的「排队中」是已下单未成交，归入待支付</li>
     *   <li>{@code trading → paid}：迭代 3 走到「交易中」说明钱已经收过，归入已支付</li>
     *   <li>{@code success → completed}</li>
     *   <li>{@code failed  → cancelled}：B 里取消与失败合并</li>
     * </ul>
     *
     * @param legacy 旧状态值
     * @return 新状态值；已是新值则原样返回
     */
    public static String fromLegacy(String legacy) {
        if (legacy == null) {
            return PENDING_PAYMENT;
        }
        return switch (legacy) {
            case PENDING -> PENDING_PAYMENT;
            case TRADING -> PAID;
            case SUCCESS -> COMPLETED;
            case FAILED -> CANCELLED;
            default -> legacy;
        };
    }
}
