package com.group5.shop.agent.checkout.web;

import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.ErrorResponse;
import com.group5.shop.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 智能体接口的异常出口：只作用于 {@link CheckoutSessionController}（协议端点）。
 *
 * <p>为什么不复用 {@code GlobalExceptionHandler}：那套按「URI 是否 /api/ 开头」分流，
 * 命中不到 {@code /checkout_sessions}；而且它返回的是 {@code {code,message,data}}，
 * 平台侧要的是 {@code {type,code,message,param}}。两套契约混在一个类里，
 * 以后改协议就得动公共层，风险更大。</p>
 *
 * <p>为什么按 {@code assignableTypes} 精确锁定，而不是按包：同包下还有
 * {@code /orders/{orderNo}}、{@code /agent/bind} 两个<b>页面</b>控制器，
 * 它们出错要回错误页；按包扫描会把页面异常也改成 JSON。</p>
 *
 * <p>{@code @Order(HIGHEST_PRECEDENCE)}：保证本 Advice 比公共层先匹配到，
 * 否则业务异常会被公共层按页面请求渲染成错误页。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@RestControllerAdvice(assignableTypes = CheckoutSessionController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AgentApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AgentApiExceptionHandler.class);

    /** 协议内的预期失败：按错误码映射 HTTP 状态与错误对象 */
    @ExceptionHandler(AgentApiException.class)
    public ResponseEntity<ErrorResponse> handleAgentApi(AgentApiException ex) {
        AgentErrorCode code = ex.getErrorCode();
        log.warn("智能体接口失败 [{}] {} param={}", code.getCode(), ex.getMessage(), ex.getParam());
        ErrorResponse body = new ErrorResponse(code.getType(), code.getCode(),
                ex.getMessage() == null ? code.getMessage() : ex.getMessage(),
                ex.getParam(), orderOf(ex));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(code.getHttpStatus());
        if (code == AgentErrorCode.ORDER_ALREADY_EXISTS) {
            // 补充澄清：409 ORDER_ALREADY_EXISTS 返回原订单，响应头同样带重放标志
            builder.header("Idempotent-Replayed", "true");
        }
        return builder.body(body);
    }

    /** 下单链路里透出的页面型业务异常（如地址为空），同样翻成协议错误 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException ex) {
        log.warn("智能体接口业务异常 [{}] {}", ex.getCode(), ex.getMessage());
        AgentErrorCode code = ex.getHttpStatus() == 404
                ? AgentErrorCode.PRODUCT_NOT_FOUND : AgentErrorCode.INVALID_PARAMS;
        return ResponseEntity.status(code.getHttpStatus())
                .body(new ErrorResponse(code.getType(), code.getCode(), ex.getMessage(), null, null));
    }

    /** 请求体不是合法 JSON / 字段类型不对 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException ex) {
        log.warn("智能体接口请求体无法解析：{}", ex.getMessage());
        return ResponseEntity.status(AgentErrorCode.INVALID_PARAMS.getHttpStatus())
                .body(new ErrorResponse(AgentErrorCode.INVALID_PARAMS.getType(),
                        AgentErrorCode.INVALID_PARAMS.getCode(),
                        "请求体不是合法 JSON，或字段类型与协议不符", null, null));
    }

    /** 兜底：日志留全栈，对外只给协议里的 INTERNAL_ERROR，不泄露堆栈 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        log.error("智能体接口未处理异常", ex);
        return ResponseEntity.status(AgentErrorCode.INTERNAL_ERROR.getHttpStatus())
                .body(new ErrorResponse(AgentErrorCode.INTERNAL_ERROR.getType(),
                        AgentErrorCode.INTERNAL_ERROR.getCode(),
                        AgentErrorCode.INTERNAL_ERROR.getMessage(), null, null));
    }

    /** 幂等冲突时把原订单带回去，方便智能体直接告诉顾客「这单已经建好了」 */
    private AgentCheckoutDtos.OrderView orderOf(AgentApiException ex) {
        if (ex.getDetail() == null) {
            return null;
        }
        Object value = ex.getDetail().get("order");
        return value instanceof AgentCheckoutDtos.OrderView view ? view : null;
    }
}
