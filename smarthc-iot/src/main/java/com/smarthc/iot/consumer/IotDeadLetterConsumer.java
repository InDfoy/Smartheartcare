package com.smarthc.iot.consumer;

import com.alibaba.fastjson2.JSON;
import com.rabbitmq.client.Channel;
import com.smarthc.iot.constant.IotConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 死信队列消费者
 * <p>
 * 监听死信队列，对重试耗尽进入死信的消息打印详细 error 日志（含消息内容、失败原因、重试次数），
 * 便于线上排查与人工补偿。死信消息直接 ACK，不再重试，避免死循环。
 *
 * @author smarthc
 */
@Slf4j
@Component
public class IotDeadLetterConsumer {

    /**
     * 死信队列监听入口（手动 ACK）。
     */
    @RabbitListener(queues = "${iot.rabbit-mq.dead-letter-queue}", ackMode = "MANUAL")
    public void onDeadLetter(Message message, Channel channel) {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        String body = new String(message.getBody(), StandardCharsets.UTF_8);

        // 重试次数
        Object retryCount = message.getMessageProperties().getHeader(IotConstants.RETRY_COUNT_HEADER);
        // 死信原因（RabbitMQ 自动写入的 x-death 头，包含路由历史、失败原因等）
        Object deathInfo = message.getMessageProperties().getHeader(IotConstants.DEATH_HEADER);

        log.error("[IoT] 死信消息：content={}, retryCount={}, deathInfo={}",
                body, retryCount, JSON.toJSONString(deathInfo));

        // 死信消息直接 ACK，不再重试
        try {
            channel.basicAck(deliveryTag, false);
        } catch (IOException | com.rabbitmq.client.ShutdownSignalException e) {
            log.error("[IoT] 死信消息 ACK 失败，deliveryTag={}", deliveryTag, e);
        }
    }
}
