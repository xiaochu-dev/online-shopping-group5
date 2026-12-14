package com.group5.shop.agent.selection;

import com.group5.shop.agent.gateway.AgentFailure;

/** 复用网关的错误响应结构，HTTP 状态只在选购控制器中处理。 */
final class SelectionError extends RuntimeException {
    final int status;
    final AgentFailure.Error body;

    SelectionError(int status, String code, String message, String param) {
        super(message);
        this.status = status;
        this.body = new AgentFailure.Error(status >= 500 ? "processing_error" : "invalid_request",
                code, message, param);
    }

    static SelectionError invalid(String param, String reason) {
        return new SelectionError(400, "INVALID_PARAMS", reason, param);
    }
}
