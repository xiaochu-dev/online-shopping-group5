package com.group5.shop.shipping.service;

import com.group5.shop.common.util.TimeUtils;
import com.group5.shop.shipping.domain.Shipment;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/** 由发货时间和买家的实际收货动作生成模拟物流轨迹（胡成溯）。 */
@Service
public class TrackingService {

    private static final long MINUTE_MILLIS = 60_000L;
    private static final long SIGNING_DELAY = 3 * MINUTE_MILLIS;

    /** 单个物流节点 */
    public record TrackingEvent(long at, String title, String detail, boolean done) {

        /**
         * 时间展示。
         *
         * @return 形如 11-20 15:30
         */
        public String timeText() {
            String text = TimeUtils.formatDateTime(at);
            return text == null || text.length() < 16 ? text : text.substring(5, 16);
        }
    }

    public List<TrackingEvent> timeline(Shipment shipment, long now, Long receivedAt) {
        List<TrackingEvent> events = new ArrayList<>(5);
        long base = shipment.getShippedAt();
        String carrier = shipment.carrierLabel();

        events.add(new TrackingEvent(base, "已揽收", carrier + " 已收件，运单号 " + shipment.getTrackingNo(), true));
        events.add(event(base + MINUTE_MILLIS, now, "运输中", "快件已到达【杭州转运中心】"));
        events.add(event(base + 2 * MINUTE_MILLIS, now, "派送中", "快递员正在派送，请保持电话畅通"));
        events.add(event(base + SIGNING_DELAY, now, "待签收", "等待买家签收"));
        if (receivedAt != null) {
            events.add(new TrackingEvent(receivedAt, "已签收", "买家已签收快件", true));
        }
        return events;
    }

    public boolean canReceive(Shipment shipment, long now) {
        return shipment != null && now - shipment.getShippedAt() >= SIGNING_DELAY;
    }

    /** 到下一状态的时间；待签收后只等买家操作。 */
    public long refreshMillis(Shipment shipment, long now) {
        long elapsed = Math.max(0, now - shipment.getShippedAt());
        return elapsed >= SIGNING_DELAY ? 0 : MINUTE_MILLIS - elapsed % MINUTE_MILLIS;
    }

    private TrackingEvent event(long at, long now, String title, String detail) {
        return new TrackingEvent(at, title, detail, at <= now);
    }
}
