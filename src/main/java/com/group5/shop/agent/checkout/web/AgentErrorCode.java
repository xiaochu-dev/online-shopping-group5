package com.group5.shop.agent.checkout.web;

import org.springframework.http.HttpStatus;

/**
 * 智能体接口的错误码，取值对齐《智能体接入协议》第 7 节的错误对象表。
 *
 * <p>为什么不复用 {@link com.group5.shop.common.exception.ErrorCode}：协议对外的错误体是
 * {@code {type, code, message, param}}，code 是字符串常量（{@code STOCK_NOT_ENOUGH}），
 * 而公共层那套是 5 位数字业务码，两者是不同的契约，混用会让平台侧解析不到类型。</p>
 *
 * <p>协议表里没有的两种状态（会话已取消、会话不可编辑），这里补了两个自洽的码，
 * 都落在 {@code invalid_request} 类型下——平台按 type 分类处理，不会因为多了个 code 出错。</p>
 *
 * @author 周到（第 6 次迭代）
 */
public enum AgentErrorCode {

    /** 参数非法 */
    INVALID_PARAMS(HttpStatus.BAD_REQUEST, "invalid_request", "INVALID_PARAMS", "参数不合法"),

    /** 鉴权失败（由接入层 6-05 使用，这里保留给本地直连调试） */
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "invalid_request", "UNAUTHORIZED", "鉴权失败"),

    /** 商品不存在 */
    PRODUCT_NOT_FOUND(HttpStatus.NOT_FOUND, "invalid_request", "PRODUCT_NOT_FOUND", "商品不存在"),

    /** 结算会话不存在（含已过期） */
    SESSION_NOT_FOUND(HttpStatus.NOT_FOUND, "invalid_request", "SESSION_NOT_FOUND", "结算会话不存在"),

    /** 库存不足 */
    STOCK_NOT_ENOUGH(HttpStatus.CONFLICT, "invalid_request", "STOCK_NOT_ENOUGH", "库存不足"),

    /** 幂等冲突：会话已经生成过订单，返回原订单 */
    ORDER_ALREADY_EXISTS(HttpStatus.CONFLICT, "request_not_idempotent", "ORDER_ALREADY_EXISTS",
            "该结算会话已生成订单"),

    /** 会话已取消，不能再完成 */
    SESSION_CANCELED(HttpStatus.CONFLICT, "invalid_request", "SESSION_CANCELED",
            "结算会话已取消，无法完成下单"),

    /** 会话不在「进行中」，不能改明细 */
    SESSION_NOT_EDITABLE(HttpStatus.CONFLICT, "invalid_request", "SESSION_NOT_EDITABLE",
            "结算会话已结束，无法修改"),

    /** 协议要求：已 completed / canceled 的会话再取消返回 405 */
    SESSION_NOT_CANCELABLE(HttpStatus.METHOD_NOT_ALLOWED, "invalid_request",
            "SESSION_NOT_CANCELABLE", "结算会话当前状态不可取消"),

    /** 平台买家没有绑定商城账号 */
    BUYER_NOT_BOUND(HttpStatus.BAD_REQUEST, "invalid_request", "BUYER_NOT_BOUND",
            "平台买家尚未绑定商城账号"),

    /** 同一个 Idempotency-Key 被换了一份请求体 */
    IDEMPOTENCY_KEY_REUSED(HttpStatus.CONFLICT, "request_not_idempotent", "IDEMPOTENCY_KEY_REUSED",
            "该请求键已用于另一次请求"),

    /** 服务端内部错误 */
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "processing_error", "INTERNAL_ERROR",
            "服务器内部错误");

    private final HttpStatus httpStatus;
    private final String type;
    private final String code;
    private final String message;

    AgentErrorCode(HttpStatus httpStatus, String type, String code, String message) {
        this.httpStatus = httpStatus;
        this.type = type;
        this.code = code;
        this.message = message;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getType() {
        return type;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
