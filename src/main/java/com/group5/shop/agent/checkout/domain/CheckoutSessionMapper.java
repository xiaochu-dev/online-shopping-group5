package com.group5.shop.agent.checkout.domain;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 结算会话 Mapper。表 owner 是结算模块（周到），字段以 {@code schema/09-agent-checkout.sql} 为准。
 *
 * <p>没有自定义 SQL：会话的读写都是「按主键」和「带状态条件更新」，
 * 后者用 {@code Wrappers.lambdaUpdate()} 写，看得见条件，不用去翻 XML。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Mapper
public interface CheckoutSessionMapper extends BaseMapper<CheckoutSession> {
}
