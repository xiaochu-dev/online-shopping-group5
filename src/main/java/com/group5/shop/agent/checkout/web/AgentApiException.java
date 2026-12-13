package com.group5.shop.agent.checkout.web;

import java.util.Map;

/**
 * 智能体接口的业务异常：直接携带协议要求的 {@code type / code / message / param}。
 *
 * <p>和公共层的 {@code BusinessException} 分开，是为了让「协议错误」和「页面错误」
 * 各走各的出口：页面那条走全局异常处理器渲染错误页，这条走
 * {@link AgentApiExceptionHandler} 返回 JSON，互不干扰。</p>
 *
 * @author 周到（第 6 次迭代）
 */
public class AgentApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final AgentErrorCode errorCode;

    /** 出问题的字段路径，如 {@code $.line_items[0].quantity}；无则 null */
    private final String param;

    /** 附加信息，目前用于 ORDER_ALREADY_EXISTS 时把原订单一起带回 */
    private final Map<String, Object> detail;

    public AgentApiException(AgentErrorCode errorCode) {
        this(errorCode, errorCode.getMessage(), null, null);
    }

    public AgentApiException(AgentErrorCode errorCode, String message) {
        this(errorCode, message, null, null);
    }

    public AgentApiException(AgentErrorCode errorCode, String message, String param) {
        this(errorCode, message, param, null);
    }

    public AgentApiException(AgentErrorCode errorCode, String message, String param,
                             Map<String, Object> detail) {
        super(message);
        this.errorCode = errorCode;
        this.param = param;
        this.detail = detail;
    }

    public AgentErrorCode getErrorCode() {
        return errorCode;
    }

    public String getParam() {
        return param;
    }

    public Map<String, Object> getDetail() {
        return detail;
    }
}
