package com.group5.shop.agent.checkout.domain;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 结算明细 Mapper。改数量走「整表替换」：先按会话删干净，再按新明细插入。
 *
 * <p>为什么不做逐行 update：智能体传的是<b>全量</b>期望明细（协议 4.2），
 * 逐行比对反而要处理「哪行删了、哪行加了」，删了再插一行代码就够，且与唯一索引
 * {@code (session_id, product_id)} 天然对齐。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Mapper
public interface CheckoutLineMapper extends BaseMapper<CheckoutLine> {

    /** 某会话的全部明细，按主键升序（即智能体提交的顺序） */
    default List<CheckoutLine> selectBySession(String sessionId) {
        return selectList(Wrappers.<CheckoutLine>lambdaQuery()
                .eq(CheckoutLine::getSessionId, sessionId)
                .orderByAsc(CheckoutLine::getId));
    }

    /** 删除某会话的全部明细 */
    default int deleteBySession(String sessionId) {
        return delete(Wrappers.<CheckoutLine>lambdaQuery()
                .eq(CheckoutLine::getSessionId, sessionId));
    }
}
