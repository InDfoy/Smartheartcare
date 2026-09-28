-- =====================================================================
-- 物联网设备上报数据表
-- 说明：阿里云 IoT 设备上报数据落库存储，用于数据追溯与统计。
-- 幂等保障：唯一索引 uk_device_time(device_id, timestamp) 配合
--           INSERT ... ON DUPLICATE KEY UPDATE 杜绝重复数据入库。
-- 注意：timestamp 为 MySQL 关键字，建表与 SQL 中使用反引号包裹。
-- =====================================================================

DROP TABLE IF EXISTS `iot_device_data`;

CREATE TABLE `iot_device_data` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `msg_id`      VARCHAR(64)  NOT NULL COMMENT '消息ID（消息唯一标识，用于消费端幂等追溯）',
    `device_id`   VARCHAR(64)  NOT NULL COMMENT '设备ID',
    `timestamp`   BIGINT       NOT NULL COMMENT '设备上报时间戳（毫秒）',
    `data`        JSON         NOT NULL COMMENT '设备上报的全量JSON数据',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_device_time` (`device_id`, `timestamp`),
    KEY `idx_device_id` (`device_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci
  COMMENT = '物联网设备上报数据表';
