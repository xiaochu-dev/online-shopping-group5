package com.group5.shop.agent.checkout.web;

import com.group5.shop.agent.checkout.service.CheckoutOrderService;
import com.group5.shop.agent.checkout.service.CheckoutSessionService;
import com.group5.shop.agent.checkout.service.CheckoutSessionService.Outcome;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.CompleteRequest;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.CreateSessionRequest;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.SessionResponse;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.UpdateSessionRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 结算会话的 5 个端点（第 6 次迭代 6-03 / 6-04），路径与协议第 4 节一一对应。
 *
 * <table border="1">
 *   <caption>路由</caption>
 *   <tr><th>方法</th><th>路径</th><th>说明</th></tr>
 *   <tr><td>POST</td><td>/checkout_sessions</td><td>创建，201</td></tr>
 *   <tr><td>POST</td><td>/checkout_sessions/{id}</td><td>全量替换明细</td></tr>
 *   <tr><td>GET</td><td>/checkout_sessions/{id}</td><td>查询权威状态</td></tr>
 *   <tr><td>POST</td><td>/checkout_sessions/{id}/complete</td><td>完成下单</td></tr>
 *   <tr><td>POST</td><td>/checkout_sessions/{id}/cancel</td><td>取消</td></tr>
 * </table>
 *
 * <p><b>鉴权与版本头不在这里做</b>：Bearer 校验、{@code API-Version} 校验、以及
 * 通用的请求重放由接入层（6-05，胡成溯）统一处理，本模块只负责业务。
 * 本地直连调试时不带这两个头也能调通——这是刻意的，方便单测和 curl。</p>
 *
 * <p>重放响应统一加 {@code Idempotent-Replayed: true}（协议第 0 节），
 * 智能体据此判断「这次没有产生新动作」。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@RestController
@RequestMapping("/checkout_sessions")
public class CheckoutSessionController {

    private static final String REPLAY_HEADER = "Idempotent-Replayed";

    private final CheckoutSessionService sessionService;
    private final CheckoutOrderService orderService;

    public CheckoutSessionController(CheckoutSessionService sessionService,
                                     CheckoutOrderService orderService) {
        this.sessionService = sessionService;
        this.orderService = orderService;
    }

    /** 4.1 创建会话 */
    @PostMapping
    public ResponseEntity<SessionResponse> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) CreateSessionRequest request) {
        return respond(HttpStatus.CREATED, sessionService.create(request, idempotencyKey));
    }

    /** 4.3 查询会话 */
    @GetMapping("/{sessionId}")
    public ResponseEntity<SessionResponse> get(@PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(sessionService.get(sessionId));
    }

    /** 4.2 修改明细（全量替换） */
    @PostMapping("/{sessionId}")
    public ResponseEntity<SessionResponse> update(
            @PathVariable("sessionId") String sessionId,
            @RequestBody(required = false) UpdateSessionRequest request) {
        return ResponseEntity.ok(sessionService.update(sessionId, request));
    }

    /** 4.4 完成下单 */
    @PostMapping("/{sessionId}/complete")
    public ResponseEntity<SessionResponse> complete(
            @PathVariable("sessionId") String sessionId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) CompleteRequest request) {
        return respond(HttpStatus.OK, orderService.complete(sessionId, idempotencyKey, request));
    }

    /** 4.5 取消会话 */
    @PostMapping("/{sessionId}/cancel")
    public ResponseEntity<SessionResponse> cancel(
            @PathVariable("sessionId") String sessionId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        Outcome<SessionResponse> outcome = sessionService.cancel(sessionId, idempotencyKey);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.OK);
        if (outcome.replayed()) {
            builder.header(REPLAY_HEADER, "true");
        }
        return builder.body(outcome.value());
    }

    private static ResponseEntity<SessionResponse> respond(HttpStatus status,
                                                            Outcome<SessionResponse> outcome) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (outcome.replayed()) {
            builder.header(REPLAY_HEADER, "true");
        }
        return builder.body(outcome.value());
    }
}
