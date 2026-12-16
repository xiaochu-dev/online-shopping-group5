package com.group5.shop.agent.gateway;

import com.fasterxml.jackson.databind.JsonMappingException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.beans.TypeMismatchException;

@Order(Ordered.HIGHEST_PRECEDENCE)
// 仅处理接入层的异常。结算 API 与订单回跳页面各有独立的异常处理器。
@RestControllerAdvice(basePackageClasses = AgentAdvice.class)
class AgentAdvice {
    @ExceptionHandler(AgentFailure.class)
    ResponseEntity<AgentFailure.Error> failure(AgentFailure ex) {
        return ResponseEntity.status(ex.status).body(ex.error);
    }

    @ExceptionHandler(BindException.class)
    ResponseEntity<AgentFailure.Error> validation(BindException ex) {
        var field = ex.getFieldError();
        String path = field == null ? "$" : "$." + field.getField()
                .replace("sessionId", "session_id").replace("productId", "product_id");
        return failure(AgentFailure.invalid(path, "请检查该字段的必填项、长度或取值范围"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<AgentFailure.Error> json(HttpMessageNotReadableException ex) {
        // 只返回字段路径。解析异常原文可能带有用户提交的内容。
        StringBuilder path = new StringBuilder("$");
        if (ex.getCause() instanceof JsonMappingException mapping) {
            for (var part : mapping.getPath()) {
                if (part.getFieldName() != null) path.append('.').append(part.getFieldName());
                else if (part.getIndex() >= 0) path.append('[').append(part.getIndex()).append(']');
            }
        }
        return failure(AgentFailure.invalid(path.toString(), "请检查 JSON 结构和字段类型"));
    }

    @ExceptionHandler({ServletRequestBindingException.class, TypeMismatchException.class})
    ResponseEntity<AgentFailure.Error> malformed() {
        return failure(AgentFailure.invalid("$", "请检查 JSON 结构、字段类型和必填参数"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<AgentFailure.Error> unexpected() {
        return failure(AgentFailure.internal());
    }
}
