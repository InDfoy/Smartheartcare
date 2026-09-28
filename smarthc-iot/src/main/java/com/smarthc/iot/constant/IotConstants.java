package com.smarthc.iot.constant;

/**
 * 物联网设备数据上报模块常量
 *
 * @author smarthc
 */
public final class IotConstants {

    private IotConstants() {
    }

    /**
     * 消息重试次数消息头。
     * 消息重试时以该头字段累计重试次数，达到上限后由消费者 NACK（不重入队列）进入死信队列。
     */
    public static final String RETRY_COUNT_HEADER = "x-retry-count";

    /**
     * RabbitMQ 死信信息头（由 RabbitMQ 在消息被拒绝/过期时自动写入）。
     */
    public static final String DEATH_HEADER = "x-death";

    /**
     * 消费幂等 Redis key 前缀，格式：iot:device:msg:consume:{msgId}
     */
    public static final String IDEMPOTENT_KEY_PREFIX = "iot:device:msg:consume:";

    /**
     * 设备最新数据 Redis key 前缀，格式：iot:device:latest:{deviceId}
     */
    public static final String DEVICE_LATEST_KEY_PREFIX = "iot:device:latest:";

    /**
     * 设备数据落库前的持久化缓冲 Redis List key。
     * <p>
     * 消息先 RPUSH 进该 List（Redis 持久化，宕机不丢），批量落库成功后再 LTRIM 删除，
     * 解决纯内存缓冲在服务崩溃时丢数据的问题。
     */
    public static final String DATA_BUFFER_KEY = "iot:device:data:buffer";
}
