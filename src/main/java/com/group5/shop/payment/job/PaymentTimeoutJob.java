package com.group5.shop.payment.job;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.group5.shop.common.constant.IntentStatus;
import com.group5.shop.common.util.TimeUtils;
import com.group5.shop.payment.service.PaymentService;
import com.group5.shop.portal.domain.Intent;
import com.group5.shop.portal.domain.IntentMapper;
import com.group5.shop.portal.service.OrderStatusService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 待支付超时取消（挑战需求 C.1）。
 *
 * <p>口径：待支付超过 <b>24 小时</b>未付款，系统自动取消订单并回补库存。
 * 时长做成配置项 {@code payment.timeout-minutes}，验收时用
 * {@code --payment.timeout-minutes=1} 启动，不用改代码也不用等一天。</p>
 *
 * <h2>为什么扫表而不是给每单排一个定时器</h2>
 * <p>订单是从数据库恢复的，进程重启后内存里的定时器全部丢失；扫表不依赖任何内存状态，
 * 重启多少次都不会漏单。单表量级在课程场景下很小，一次 {@code LIMIT} 足够。</p>
 *
 * <h2>为什么逐单调用状态机</h2>
 * <p>取消要连带回补库存、写回补台账、记取消方。这些逻辑只在 {@code OrderStatusService}
 * 里有一份，这里若直接 UPDATE {@code intent} 就会多出第二份规则，早晚不一致。</p>
 *
 * @author 周到（迭代 5 · C.1）
 */
@Component
public class PaymentTimeoutJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentTimeoutJob.class);

    /** 单轮最多处理多少单：防止积压时一次扫全表把请求线程占住 */
    private static final int BATCH = 200;

    private final IntentMapper intentMapper;
    private final OrderStatusService orderStatusService;
    private final PaymentService paymentService;

    /** 超时时长（分钟），默认 24 小时 */
    @Value("${payment.timeout-minutes:1440}")
    private long timeoutMinutes;

    public PaymentTimeoutJob(IntentMapper intentMapper,
                             OrderStatusService orderStatusService,
                             PaymentService paymentService) {
        this.intentMapper = intentMapper;
        this.orderStatusService = orderStatusService;
        this.paymentService = paymentService;
    }

    /**
     * 定时扫描待支付超时的订单。
     *
     * <p>{@code fixedDelay} 用「上一轮结束后再等」而不是 {@code fixedRate}：
     * 积压时不会因为上一轮没跑完就并发起第二轮。</p>
     */
    @Scheduled(fixedDelayString = "${payment.timeout-scan-ms:60000}",
            initialDelayString = "${payment.timeout-scan-initial-ms:30000}")
    public void cancelExpired() {
        if (timeoutMinutes <= 0) {
            return;
        }
        long deadline = TimeUtils.nowMillis() - timeoutMinutes * 60_000L;
        List<Intent> expired = intentMapper.selectList(Wrappers.<Intent>lambdaQuery()
                .eq(Intent::getStatus, IntentStatus.PENDING_PAYMENT)
                .lt(Intent::getCreatedAt, deadline)
                .last("LIMIT " + BATCH));
        if (expired.isEmpty()) {
            return;
        }

        int cancelled = 0;
        for (Intent intent : expired) {
            try {
                orderStatusService.cancelBySystem(intent.getId(), null);
                // 支付单一起置为失败，避免留下永远待支付的僵尸流水
                paymentService.closeForTimeout(intent.getId());
                cancelled++;
            } catch (RuntimeException e) {
                // 单张失败不能拖垮整轮：下一轮还会扫到它
                log.warn("超时取消订单 {} 失败：{}", intent.getId(), e.getMessage());
            }
        }
        log.info("待支付超时扫描：命中 {} 单，成功取消 {} 单（阈值 {} 分钟）",
                expired.size(), cancelled, timeoutMinutes);
    }
}
