-- =====================================================================
-- 健康评估 AI 模块升级脚本
-- 说明：为异步评估 + 降级补偿新增评估状态与错误信息字段
-- =====================================================================

-- 1. 评估状态字段：0-待评估, 1-评估中, 2-已完成, 3-失败
ALTER TABLE `health_assessment`
    ADD COLUMN `evaluate_status` int DEFAULT 0 COMMENT '评估状态(0:待评估，1:评估中，2:已完成，3:失败)' AFTER `system_score`;

-- 2. 评估失败原因字段（降级补偿时写入，便于排查）
ALTER TABLE `health_assessment`
    ADD COLUMN `evaluate_error_msg` varchar(500) DEFAULT NULL COMMENT '评估失败原因' AFTER `evaluate_status`;
