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
