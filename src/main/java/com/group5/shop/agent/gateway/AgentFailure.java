package com.group5.shop.agent.gateway;

/** Agent 接口专用错误。选择、结算模块也可抛出，例如 409 / STOCK_NOT_ENOUGH。 */
public final class AgentFailure extends RuntimeException {
    public record Error(String type, String code, String message, String param) {}
    final int status;
    final Error error;

    public AgentFailure(int status, String code, String message, String param) {
        super(message);
        this.status = status;
        String type = status >= 500 ? "processing_error"
                : code.equals("ORDER_ALREADY_EXISTS") || code.equals("IDEMPOTENCY_KEY_REUSED")
                ? "request_not_idempotent" : "invalid_request";
        this.error = new Error(type, code, message, param);
    }

    public static AgentFailure invalid(String param, String message) {
        return new AgentFailure(400, "INVALID_PARAMS", message, param);
    }

    static AgentFailure internal() {
        return new AgentFailure(500, "INTERNAL_ERROR", "服务暂时不可用，请稍后重试", "");
    }
}
