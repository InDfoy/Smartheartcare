package com.smarthc.iot.consumer;

import com.rabbitmq.client.Channel;
import com.smarthc.iot.config.IotProperties;
import com.smarthc.iot.constant.IotConstants;
import com.smarthc.iot.domain.IotDeviceMessage;
import com.smarthc.iot.service.IIotDeviceDataService;
import com.smarthc.iot.util.IotMessageParser;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 设备数据业务消息消费者
 * <p>
 * 完整链路：手动 ACK 消费 -> 幂等校验 -> 提交自定义线程池异步处理 -> 双写存储。
 * <p>
 * 可靠性设计：
 * <ul>
 *     <li>手动 ACK：仅当业务处理完全成功后才确认消息；异常触发 NACK 重试；</li>
 *     <li>重试机制：通过消息头 {@code x-retry-count} 累计重试次数，达到上限后
 *         NACK（不重入队列），由死信交换机路由到死信队列，避免无限重试阻塞队列；</li>
 *     <li>消费幂等：基于 msgId 使用 Redis SETNX 原子去重，过期 24 小时，重复消息直接 ACK 丢弃；</li>
 *     <li>线程池饱和：CallerRunsPolicy 由消费线程同步执行，保证消息不丢失。</li>
 * </ul>
 *
 * @author smarthc
 */
@Slf4j
@Component
public class IotDeviceMessageConsumer {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IotProperties iotProperties;

    @Resource
    private IIotDeviceDataService iotDeviceDataService;

    @Resource
    private RabbitTemplate rabbitTemplate;

    @Resource(name = "iotDeviceExecutor")
    private ThreadPoolExecutor iotDeviceExecutor;

    /**
     * 业务队列监听入口（手动 ACK）。
     * 消费限流（prefetch=10）在 application.yml 的 spring.rabbitmq.listener.simple 中统一配置。
     */
    @RabbitListener(queues = "${iot.rabbit-mq.business-queue}", ackMode = "MANUAL")
    public void onMessage(Message message, Channel channel) {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        String body = new String(message.getBody(), StandardCharsets.UTF_8);

        // 1. 消息解析：解析异常直接 ACK 丢弃，不重试（脏数据重试无意义）
        IotDeviceMessage iotMessage;
        try {
            iotMessage = IotMessageParser.parse(body);
        } catch (Exception e) {
            log.error("[IoT] 消息格式解析异常，直接 ACK 丢弃，不重试。body={}", body, e);
            basicAck(channel, deliveryTag);
            return;
        }

        // 2. 空消息 / 非法设备 ID / 非法时间戳：直接 ACK 丢弃，记录日志
        if (iotMessage == null
                || StringUtils.isBlank(iotMessage.getMsgId())
                || StringUtils.isBlank(iotMessage.getDeviceId())
                || iotMessage.getTimestamp() == null) {
            log.warn("[IoT] 空消息或非法设备ID/时间戳，直接 ACK 丢弃。body={}", body);
            basicAck(channel, deliveryTag);
            return;
        }

        // 3. 读取重试次数（重试消息跳过幂等校验，避免 SETNX 拦截正常重试）
        int retryCount = getRetryCount(message);

        // 4. 消费端幂等：仅首次消费（retryCount == 0）执行 SETNX 去重。
        //    已处理过的消息直接 ACK 丢弃，仅打印 warn 日志，不中断主流程。
        if (retryCount == 0 && !tryMarkConsumed(iotMessage.getMsgId())) {
            log.warn("[IoT] 检测到重复消息，直接 ACK 丢弃。msgId={}", iotMessage.getMsgId());
            basicAck(channel, deliveryTag);
            return;
        }

        // 5. 提交自定义线程池异步处理。
        //    队列满时 CallerRunsPolicy 会由当前消费线程同步执行任务，保证消息不丢失。
        try {
            iotDeviceExecutor.execute(() -> processAndAck(message, channel, deliveryTag, iotMessage, retryCount));
        } catch (Exception e) {
            // 理论上前置拒绝策略不会抛异常，此处兜底处理
            log.error("[IoT] 提交异步任务异常，触发 NACK 重试。msgId={}", iotMessage.getMsgId(), e);
            handleBusinessFailure(message, channel, deliveryTag, retryCount, e);
        }
    }

    /**
     * 异步处理业务并确认消息。
     * <p>
     * 任务内部完整捕获异常：业务成功才 ACK，业务异常触发 NACK 重试。
     */
    private void processAndAck(Message message, Channel channel, long deliveryTag,
                               IotDeviceMessage iotMessage, int retryCount) {
        try {
            // 双写存储：Redis 最新状态 + MySQL 批量历史数据
            iotDeviceDataService.process(iotMessage);
            // 业务完全成功后才手动 ACK
            basicAck(channel, deliveryTag);
            log.info("[IoT] 消息处理成功并 ACK。msgId={}, deviceId={}", iotMessage.getMsgId(), iotMessage.getDeviceId());
        } catch (Exception e) {
            log.error("[IoT] 业务处理异常，触发 NACK 重试。msgId={}", iotMessage.getMsgId(), e);
            handleBusinessFailure(message, channel, deliveryTag, retryCount, e);
        }
    }

    /**
     * 业务失败处理：
     * <ul>
     *     <li>未达最大重试次数：将重试次数 +1 后重新投递到业务队列，然后 ACK 原消息；</li>
     *     <li>已达最大重试次数：NACK 且不重入队列，由死信交换机路由到死信队列。</li>
     * </ul>
     */
    private void handleBusinessFailure(Message message, Channel channel, long deliveryTag,
                                       int retryCount, Exception e) {
        if (retryCount < iotProperties.getMessageMaxRetryCount()) {
            int nextRetry = retryCount + 1;
            // 重新投递到业务队列，携带累加后的重试次数
            rabbitTemplate.convertAndSend(
                    iotProperties.getRabbitMq().getBusinessExchange(),
                    iotProperties.getRabbitMq().getBusinessRoutingKey(),
                    message.getBody(),
                    msg -> {
                        msg.getMessageProperties().setHeader(IotConstants.RETRY_COUNT_HEADER, nextRetry);
                        return msg;
                    });
            basicAck(channel, deliveryTag);
            log.warn("[IoT] 业务处理失败，已重新投递进行第 {} 次重试", nextRetry, e);
        } else {
            // 达到重试上限：NACK 且不重入队列 -> 死信队列
            basicNackNoRequeue(channel, deliveryTag);
            log.error("[IoT] 业务处理失败已达最大重试次数 {}，消息进入死信队列",
                    iotProperties.getMessageMaxRetryCount(), e);
        }
    }

    /**
     * 消费端幂等校验：使用 Redis SETNX 原子命令标记消息已处理。
     * <p>
     * 设计说明：setIfAbsent 底层使用 SET NX EX，保证"判断 + 写入 + 过期"的原子性，
     * 并发场景下同一 msgId 仅有一个线程能成功标记。Redis 异常时放行处理（返回 true），
     * 由数据库唯一索引 uk_device_time 兜底幂等，保证消息不丢失。
     *
     * @param msgId 消息 ID
     * @return true=首次消费（可处理）；false=重复消息（应丢弃）
     */
    private boolean tryMarkConsumed(String msgId) {
        try {
            Boolean success = stringRedisTemplate.opsForValue().setIfAbsent(
                    IotConstants.IDEMPOTENT_KEY_PREFIX + msgId, "1",
                    iotProperties.getIdempotentTtlHours(), TimeUnit.HOURS);
            return Boolean.TRUE.equals(success);
        } catch (Exception e) {
            log.warn("[IoT] 幂等校验 Redis 异常，放行处理，由数据库唯一索引兜底。msgId={}", msgId, e);
            return true;
        }
    }

    /**
     * 从消息头读取重试次数
     */
    private int getRetryCount(Message message) {
        Object header = message.getMessageProperties().getHeader(IotConstants.RETRY_COUNT_HEADER);
        if (header instanceof Number) {
            return ((Number) header).intValue();
        }
        if (header instanceof String) {
            try {
                return Integer.parseInt((String) header);
            } catch (NumberFormatException ignore) {
                return 0;
            }
        }
        return 0;
    }

    /**
     * 手动 ACK（成功确认）
     */
    private void basicAck(Channel channel, long deliveryTag) {
        try {
            channel.basicAck(deliveryTag, false);
        } catch (IOException | com.rabbitmq.client.ShutdownSignalException e) {
            log.error("[IoT] ACK 失败，deliveryTag={}", deliveryTag, e);
        }
    }

    /**
     * 手动 NACK（拒绝且不重入队列，进入死信队列）
     */
    private void basicNackNoRequeue(Channel channel, long deliveryTag) {
        try {
            channel.basicNack(deliveryTag, false, false);
        } catch (IOException | com.rabbitmq.client.ShutdownSignalException e) {
            log.error("[IoT] NACK 失败，deliveryTag={}", deliveryTag, e);
        }
    }
}
