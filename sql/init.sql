CREATE DATABASE IF NOT EXISTS notify_hub DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE notify_hub;

-- 1. 消息模板表
CREATE TABLE `msg_template` (
                                `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
                                `template_code` VARCHAR(64) NOT NULL COMMENT '模板唯一编码',
                                `channel_type` VARCHAR(16) NOT NULL COMMENT '渠道类型: SMS / EMAIL',
                                `priority` TINYINT NOT NULL DEFAULT 1 COMMENT '优先级: 1-高优 2-低优',
                                `ttl_seconds` INT DEFAULT NULL COMMENT '消息有效发送时长(秒)，超时未发出直接作废不补发；为空按渠道/优先级取默认值',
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
                              `channel_type` VARCHAR(16) DEFAULT NULL COMMENT '渠道类型快照: SMS / EMAIL',
                              `priority` TINYINT DEFAULT NULL COMMENT '优先级快照: 1-高优 2-低优',
                              `receiver` VARCHAR(64) NOT NULL COMMENT '接收人(手机号/邮箱)',
                              `rendered_content` VARCHAR(1024) NOT NULL COMMENT '渲染后的最终文案',
                              `vendor_code` VARCHAR(32) DEFAULT NULL COMMENT '实际供应商编码',
                              `vendor_msg_id` VARCHAR(64) DEFAULT NULL COMMENT '供应商返回的外部流水号',
                              `status` TINYINT NOT NULL DEFAULT 10 COMMENT '状态: 10-已受理 15-发送中 20-通道已受理 30-已送达 40-终态失败 45-结果未知',
                              `fail_reason` VARCHAR(255) DEFAULT NULL COMMENT '失败或拦截原因',
                              `error_code` INT DEFAULT NULL COMMENT '失败错误码',
                              `expire_time` DATETIME DEFAULT NULL COMMENT '最晚可发送截止时间，超时未发出直接作废不再重发',
                              `requeue_count` TINYINT NOT NULL DEFAULT 0 COMMENT '后台自动补偿重投次数(覆盖10滞留/15邮件/20与45查无记录/40可重试失败)',
                              `query_count` TINYINT NOT NULL DEFAULT 0 COMMENT '主动反查供应商送达结果次数',
                              `next_query_time` DATETIME DEFAULT NULL COMMENT '下次主动反查时间(阶梯退避)',
                              `next_retry_time` DATETIME DEFAULT NULL COMMENT '下次后台自动重投时间(低优短信/邮件重试耗尽阶梯退避)',
                              `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                              `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                              PRIMARY KEY (`id`),
                              UNIQUE KEY `uk_message_id` (`message_id`),
                              UNIQUE KEY `uk_biz_id` (`biz_id`),
                              KEY `idx_vendor_msg_id` (`vendor_msg_id`),
                              KEY `idx_status_update_time` (`status`, `update_time`),
                              KEY `idx_status_next_query` (`status`, `next_query_time`),
                              KEY `idx_status_next_retry` (`status`, `next_retry_time`),
                              -- 管理端查询索引（ADR-0004）
                              KEY `idx_create_time` (`create_time`),
                              KEY `idx_receiver_create_time` (`receiver`, `create_time`),
                              KEY `idx_template_create_time` (`template_code`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息发送流水明细表';

-- 2.1 群发任务持久化元数据表（ADR-0003）
CREATE TABLE `msg_batch_task` (
                                  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
                                  `task_id` VARCHAR(64) NOT NULL COMMENT '群发任务唯一ID',
                                  `template_code` VARCHAR(64) NOT NULL COMMENT '关联SMS模板编码',
                                  `file_name` VARCHAR(255) DEFAULT NULL COMMENT '上传原始文件名',
                                  `status` VARCHAR(16) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING / COMPLETED / CANCELLED / FAILED',
                                  `total_lines` BIGINT NOT NULL DEFAULT 0 COMMENT '总数据行数',
                                  `valid_count` BIGINT NOT NULL DEFAULT 0 COMMENT '通过校验且未命黑名单的有效行数',
                                  `invalid_count` BIGINT NOT NULL DEFAULT 0 COMMENT '格式/占位符/敏感词/计费非法行数',
                                  `blacklisted_count` BIGINT NOT NULL DEFAULT 0 COMMENT '命中黑名单行数',
                                  `dispatched_batches` INT NOT NULL DEFAULT 0 COMMENT '已投递MQ分片批数',
                                  `dispatched_items` BIGINT NOT NULL DEFAULT 0 COMMENT '已投递MQ消息总数',
                                  `fail_reason` VARCHAR(255) DEFAULT NULL COMMENT '失败原因',
                                  `cancelled_at` DATETIME DEFAULT NULL COMMENT '首次撤回时间',
                                  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                  PRIMARY KEY (`id`),
                                  UNIQUE KEY `uk_task_id` (`task_id`),
                                  KEY `idx_create_time` (`create_time`),
                                  KEY `idx_status_create_time` (`status`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='群发任务元数据与终态统计表';

-- 预置一条登录验证码测试模板（高优验证码有效发送期 60 秒，过期即弃绝不补发）
INSERT INTO `msg_template` (`template_code`, `channel_type`, `priority`, `ttl_seconds`, `content`, `status`)
VALUES ('SMS_LOGIN_OTP', 'SMS', 1, 60, '您的登录验证码是 ${code}，5分钟内有效。', 1);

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
                                      `delivery_status` TINYINT NOT NULL DEFAULT 0 COMMENT '投递结果: 0-待投递(PENDING) 1-已送达(DELIVERED) 2-投递失败(FAILED)',
                                      `fail_reason` VARCHAR(255) DEFAULT NULL COMMENT '投递失败原因',
                                      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                      `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                      PRIMARY KEY (`id`),
                                      UNIQUE KEY `uk_vendor_message` (`vendor_code`, `message_id`),
                                      KEY `idx_status_time` (`status`, `update_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='供应商侧业务幂等表';