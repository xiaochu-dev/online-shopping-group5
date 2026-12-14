package com.group5.shop.agent.selection;

import com.fasterxml.jackson.databind.JsonNode;
import com.group5.shop.agent.gateway.AgentFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 鉴权、协议版本和 POST 重放由 AgentFilter 在路由前统一处理。 */
@RestController
public class SelectionController {
    private static final Logger log = LoggerFactory.getLogger(SelectionController.class);
    private final SelectionCatalog catalog;
    private final CartService carts;

    public SelectionController(SelectionCatalog catalog, CartService carts) {
        this.catalog = catalog;
        this.carts = carts;
    }

    @GetMapping("/api/agent/feed")
    SelectionCatalog.Feed feed(@RequestParam(defaultValue = "1") int page,
                               @RequestParam(defaultValue = "50") int size) {
        return catalog.page(page, size);
    }

    @GetMapping("/api/agent/products")
    List<SelectionCatalog.Goods> products(@RequestParam(required = false) List<String> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(String::isBlank)) {
            throw SelectionError.invalid("ids", "请指定 1 至 100 个商品编号");
        }
        return List.copyOf(catalog.findByIds(ids).values());
    }

    @PostMapping("/carts")
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    CartService.Cart create(@RequestBody JsonNode request) {
        return carts.create(request);
    }

    @GetMapping("/carts/{id}")
    CartService.Cart get(@PathVariable String id) {
        return carts.get(id);
    }

    @PutMapping("/carts/{id}")
    CartService.Cart replace(@PathVariable String id, @RequestBody JsonNode request) {
        return carts.replace(id, request);
    }

    @PostMapping("/carts/{id}/cancel")
    CartService.Cart cancel(@PathVariable String id) {
        return carts.cancel(id);
    }

    @ExceptionHandler(SelectionError.class)
    ResponseEntity<AgentFailure.Error> failure(SelectionError e) {
        return ResponseEntity.status(e.status).body(e.body);
    }

    @ExceptionHandler({TypeMismatchException.class, HttpMessageNotReadableException.class,
            HttpMediaTypeNotSupportedException.class, ArithmeticException.class})
    ResponseEntity<AgentFailure.Error> malformed(Exception ex) {
        if (ex instanceof ArithmeticException) {
            return failure(SelectionError.invalid("$.line_items", "整车估价超出范围"));
        }
        return failure(SelectionError.invalid("$", "请检查请求参数和 JSON 格式"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<AgentFailure.Error> unexpected(Exception ex) {
        log.error("商品选购请求处理异常", ex);
        return failure(new SelectionError(500, "INTERNAL_ERROR", "服务暂时不可用", ""));
    }
}
