CREATE DATABASE IF NOT EXISTS notify_hub DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE notify_hub;

-- 1. 消息模板表
CREATE TABLE `msg_template` (
                                `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
                                `template_code` VARCHAR(64) NOT NULL COMMENT '模板唯一编码',
                                `channel_type` VARCHAR(16) NOT NULL COMMENT '渠道类型: SMS / EMAIL',
                                `priority` TINYINT NOT NULL DEFAULT 1 COMMENT '优先级: 1-高优 2-低优',
                                `content` VARCHAR(512) NOT NULL COMMENT '模板正文，支持 ${key} 占位符',
                                `status` TINYINT NOT NULL DEFAULT 1 COMMENT '状态: 1-启用 0-停用',
                                `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                PRIMARY KEY (`id`),
                                UNIQUE KEY `uk_template_code` (`template_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息模板表';

-- 2. 发送流水明细表
CREATE TABLE `msg_record` (
                              `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
                              `message_id` VARCHAR(64) NOT NULL COMMENT '中台全局唯一消息ID',
                              `biz_id` VARCHAR(64) NOT NULL COMMENT '上游业务防重ID',
                              `template_code` VARCHAR(64) NOT NULL COMMENT '模板编码',
                              `receiver` VARCHAR(64) NOT NULL COMMENT '接收人(手机号/邮箱)',
                              `rendered_content` VARCHAR(1024) NOT NULL COMMENT '渲染后的最终文案',
                              `vendor_code` VARCHAR(32) DEFAULT NULL COMMENT '实际供应商编码',
                              `vendor_msg_id` VARCHAR(64) DEFAULT NULL COMMENT '供应商返回的外部流水号',
                              `status` TINYINT NOT NULL DEFAULT 10 COMMENT '状态: 10-已受理 15-发送中 20-通道已受理 30-已送达 40-终态失败 45-结果未知',
                              `fail_reason` VARCHAR(255) DEFAULT NULL COMMENT '失败或拦截原因',
                              `error_code` INT DEFAULT NULL COMMENT '失败错误码',
                              `manual_review` TINYINT NOT NULL DEFAULT 0 COMMENT '是否需要人工介入: 1-是 0-否',
                              `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                              `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                              PRIMARY KEY (`id`),
                              UNIQUE KEY `uk_message_id` (`message_id`),
                              UNIQUE KEY `uk_biz_id` (`biz_id`),
                              KEY `idx_vendor_msg_id` (`vendor_msg_id`),
                              KEY `idx_manual_review` (`manual_review`, `update_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息发送流水明细表';

-- 预置一条登录验证码测试模板
INSERT INTO `msg_template` (`template_code`, `channel_type`, `priority`, `content`, `status`)
VALUES ('SMS_LOGIN_OTP', 'SMS', 1, '您的登录验证码是 ${code}，5分钟内有效。', 1);

-- 3. 模拟供应商侧业务幂等表（独立的 mock_vendor 库，与中台库物理隔离）
CREATE DATABASE IF NOT EXISTS mock_vendor DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE mock_vendor;

CREATE TABLE `vendor_idempotency` (
                                      `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
                                      `vendor_code` VARCHAR(32) NOT NULL COMMENT '供应商编码: VENDOR_A / VENDOR_B',
                                      `message_id` VARCHAR(64) NOT NULL COMMENT '中台全局唯一消息ID，幂等键组成部分',
                                      `receiver` VARCHAR(64) NOT NULL COMMENT '接收人，用于指纹校验',
                                      `content_hash` CHAR(32) NOT NULL COMMENT '文案MD5，用于指纹校验',
                                      `status` TINYINT NOT NULL DEFAULT 0 COMMENT '状态: 0-发送中 1-已受理',
                                      `vendor_msg_id` VARCHAR(64) DEFAULT NULL COMMENT '成功后回填的外部流水号',
                                      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                      `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                      PRIMARY KEY (`id`),
                                      UNIQUE KEY `uk_vendor_message` (`vendor_code`, `message_id`),
                                      KEY `idx_status_time` (`status`, `update_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='供应商侧业务幂等表';