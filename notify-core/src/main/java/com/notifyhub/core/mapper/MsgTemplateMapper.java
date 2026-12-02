package com.notifyhub.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.model.entity.MsgTemplate;
import org.apache.ibatis.annotations.Mapper;

/**
 * 消息模板 Mapper。
 */
@Mapper
public interface MsgTemplateMapper extends BaseMapper<MsgTemplate> {

    /**
     * 按模板唯一编码查询模板。
     */
    default MsgTemplate selectByTemplateCode(String templateCode) {
        return selectOne(Wrappers.<MsgTemplate>lambdaQuery()
                .eq(MsgTemplate::getTemplateCode, templateCode));
    }
}
