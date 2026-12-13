package com.group5.shop.agent.checkout.support;

/**
 * 商品 id 编解码（第 6 次迭代）。
 *
 * <p>协议里 {@code id} 是「全局唯一字符串」，示例是 {@code P-1002}；我们库里的商品主键是
 * 自增整数。两种写法都能被本类认出来：{@code "12"}、{@code "P-12"}、{@code "p-12"}
 * 都解析成 12，对外统一输出 {@code "12"}。</p>
 *
 * <p><b>组内约定</b>：feed（6-01）与结算（6-03）必须用同一套 id。当前约定是
 * 「商品主键的十进制字符串」，避免前端或智能体拿到两套编号。宽容解析只是为了
 * 兼容黄程宇可能采用的 {@code P-} 前缀写法，输出端不加前缀。</p>
 *
 * @author 周到（第 6 次迭代）
 */
public final class ProductIdCodec {

    private ProductIdCodec() {
        throw new UnsupportedOperationException("工具类不允许实例化");
    }

    /**
     * 解析智能体传来的商品 id。
     *
     * @param agentId 形如 {@code "12"} / {@code "P-12"} / {@code "p-12"}
     * @return 本地商品主键；无法解析时返回 {@code null}（由调用方报 PRODUCT_NOT_FOUND）
     */
    public static Long parse(String agentId) {
        if (agentId == null) {
            return null;
        }
        String value = agentId.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > 2 && (value.startsWith("P-") || value.startsWith("p-"))) {
            value = value.substring(2);
        }
        if (value.isEmpty() || value.length() > 18) {
            return null;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return null;
            }
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 对外输出：商品主键的十进制字符串 */
    public static String format(Long productId) {
        return productId == null ? "" : String.valueOf(productId);
    }
}
