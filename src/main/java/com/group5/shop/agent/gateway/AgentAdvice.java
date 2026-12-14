package com.group5.shop.agent.gateway;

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

    @ExceptionHandler({HttpMessageNotReadableException.class, BindException.class,
            ServletRequestBindingException.class, TypeMismatchException.class})
    ResponseEntity<AgentFailure.Error> malformed() {
        return failure(AgentFailure.invalid("$", "请检查 JSON 结构、字段类型和必填参数"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<AgentFailure.Error> unexpected() {
        return failure(AgentFailure.internal());
    }
}
