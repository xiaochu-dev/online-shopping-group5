package com.group5.shop.payment.constant;

import java.util.List;

/**
 * 支付渠道（挑战需求 C.1：银行卡、信用卡、支付宝、微信四种方式都要能付）。
 *
 * <p>四种取值对应支付页上的四个选项，也是 {@code payment.channel} 的 CHECK 约束范围。
 * 渠道在<b>付款时</b>写入，待支付阶段的支付单还没有渠道——客户还没选。</p>
 *
 * <p>退款必须原路退回（C.1 明确「钱要原路退回」），所以退款时读的是这条流水上的
 * {@code channel}，不允许重新选择。</p>
 *
 * @author 周到（迭代 5 · C.1）
 */
public final class PaymentChannel {

    /** 银行卡（储蓄卡） */
    public static final String BANK_CARD = "bank_card";

    /** 信用卡 */
    public static final String CREDIT_CARD = "credit_card";

    /** 支付宝 */
    public static final String ALIPAY = "alipay";

    /** 微信支付 */
    public static final String WECHAT = "wechat";

    private PaymentChannel() {
        throw new UnsupportedOperationException("常量类不允许实例化");
    }

    /**
     * 支付页上的一个选项。
     *
     * @param value 渠道值（入库用这个）
     * @param label 中文名（页面展示用这个）
     */
    public record Option(String value, String label) {
    }

    /**
     * 支付页要渲染的全部选项，顺序即页面顺序。
     *
     * @return 四个渠道
     */
    public static List<Option> options() {
        return List.of(
                new Option(BANK_CARD, "银行卡"),
                new Option(CREDIT_CARD, "信用卡"),
                new Option(ALIPAY, "支付宝"),
                new Option(WECHAT, "微信支付"));
    }

    /**
     * 是否合法渠道。
     *
     * @param channel 待校验值，可为 null（待支付阶段）
     * @return 合法返回 true
     */
    public static boolean isValid(String channel) {
        return BANK_CARD.equals(channel) || CREDIT_CARD.equals(channel)
                || ALIPAY.equals(channel) || WECHAT.equals(channel);
    }

    /**
     * 渠道值 → 页面展示的中文名。
     *
     * @param channel 渠道值
     * @return 中文名；未知或 null 返回「未选择」
     */
    public static String labelOf(String channel) {
        if (channel == null) {
            return "未选择";
        }
        return switch (channel) {
            case BANK_CARD -> "银行卡";
            case CREDIT_CARD -> "信用卡";
            case ALIPAY -> "支付宝";
            case WECHAT -> "微信支付";
            default -> "未知渠道";
        };
    }
}
