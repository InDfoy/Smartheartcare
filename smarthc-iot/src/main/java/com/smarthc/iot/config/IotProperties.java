package com.smarthc.iot.config;

import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 物联网设备数据上报模块配置项
 * <p>
 * 所有可配置参数统一收敛到 application.yml 的 {@code iot} 前缀下，
 * 与项目原有线程池、业务配置物理隔离，互不影响。
 *
 * @author smarthc
 */
@Data
@NoArgsConstructor
@Configuration
@ConfigurationProperties(prefix = "iot")
public class IotProperties {

    /** 异步处理线程池：核心线程数 */
    private int threadPoolCoreSize = 8;

    /** 异步处理线程池：最大线程数 */
    private int threadPoolMaxSize = 16;

    /** 异步处理线程池：任务队列容量 */
    private int threadPoolQueueCapacity = 2000;

    /** 异步处理线程池：非核心线程空闲存活时间（秒） */
    private int threadPoolKeepAliveSeconds = 60;

    /** 消息最大重试次数，超过后进入死信队列 */
    private int messageMaxRetryCount = 3;

    /** 设备最新数据在 Redis 中的过期天数 */
    private int redisLatestTtlDays = 7;

    /** 消费幂等 key 的过期小时数 */
    private int idempotentTtlHours = 24;

    /** 数据库批量写入的条数阈值 */
    private int batchSize = 20;

    /** 数据库批量写入的时间间隔（毫秒），达到该间隔触发一次落库 */
    private long batchFlushIntervalMs = 5000L;

    /** 数据库写入失败后的最大重试次数 */
    private int dbRetryCount = 2;

    /** 单轮落库最多处理的批次数量（防止缓冲积压时单轮执行过久） */
    private int flushMaxBatchesPerRound = 50;

    /** 是否启用 Redis 与 MySQL 双写对账任务 */
    private boolean reconcileEnabled = true;

    /** 对账任务执行间隔（毫秒），默认 1 小时 */
    private long reconcileIntervalMs = 3600000L;

    /** 明细数据保留月数（保留当前月与之前 N-1 个月，更早的月表归档后删除），默认 2 个月 */
    private int dataRetentionMonths = 2;

    /** 是否启用分区维护任务（预建月表 + 归档 + 清理过期表） */
    private boolean partitionMaintainEnabled = true;

    /** 分区维护任务执行间隔（毫秒），默认每天一次 */
    private long cleanupIntervalMs = 86400000L;

    /** 过期数据归档开关：开启时归档成功后才允许删表（推荐）；关闭时依据 dropWithoutArchive 决定是否直接删表 */
    private boolean archiveEnabled = true;

    /** 归档文件目录（本地 JSONL 文件），可扩展对接 OSS */
    private String archivePath = "./iot-archive";

    /** 危险开关：无归档直接删除过期表（默认关闭，仅在确认数据可丢弃时开启） */
    private boolean dropWithoutArchive = false;

    /** RabbitMQ 交换机、队列相关配置 */
    private RabbitMq rabbitMq = new RabbitMq();

    /**
     * RabbitMQ 配置子项
     */
    @Data
    public static class RabbitMq {

        /** 业务交换机 */
        private String businessExchange = "iot.device.exchange";

        /** 业务队列 */
        private String businessQueue = "iot.device.queue";

        /** 业务路由键 */
        private String businessRoutingKey = "iot.device.routing";

        /** 死信交换机 */
        private String deadLetterExchange = "iot.deadletter.exchange";

        /** 死信队列 */
        private String deadLetterQueue = "iot.deadletter.queue";

        /** 死信路由键 */
        private String deadLetterRoutingKey = "iot.deadletter.routing";
    }
}
