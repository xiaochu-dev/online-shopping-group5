package com.group5.shop.shipping.domain;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface OrderDeliveryMapper {

    @Select("SELECT intent_id, without_shipping, received_at FROM order_delivery WHERE intent_id = #{intentId}")
    OrderDelivery selectByIntent(@Param("intentId") Long intentId);

    @Select("<script>SELECT intent_id, without_shipping, received_at FROM order_delivery WHERE intent_id IN "
            + "<foreach collection='intentIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<OrderDelivery> selectByIntents(@Param("intentIds") List<Long> intentIds);

    @Insert("INSERT INTO order_delivery (intent_id, without_shipping) VALUES (#{intentId}, #{withoutShipping})")
    void insert(@Param("intentId") Long intentId, @Param("withoutShipping") boolean withoutShipping);

    @Insert("INSERT INTO order_delivery (intent_id, without_shipping, received_at) VALUES (#{intentId}, 0, #{receivedAt}) "
            + "ON CONFLICT(intent_id) DO UPDATE SET received_at = excluded.received_at")
    void recordReceipt(@Param("intentId") Long intentId, @Param("receivedAt") long receivedAt);
}
