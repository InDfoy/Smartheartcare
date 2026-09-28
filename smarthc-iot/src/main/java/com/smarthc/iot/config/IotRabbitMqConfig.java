package com.smarthc.iot.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.annotation.Resource;
import java.util.HashMap;
import java.util.Map;

/**
 * RabbitMQ 配置类
 * <p>
 * 声明业务交换机、业务队列、死信交换机、死信队列及其绑定关系。
 * 关键可靠性设计：
 * <ul>
 *     <li>交换机、队列、消息全部持久化（durable = true），防止 MQ 重启丢失；</li>
 *     <li>业务队列通过 {@code x-dead-letter-exchange} 与 {@code x-dead-letter-routing-key}
 *         关联死信交换机，消息被 NACK（不重入队列）或超过重试次数后自动路由到死信队列；</li>
 *     <li>手动 ACK 与消费限流（prefetch）在 application.yml 中通过
 *         {@code spring.rabbitmq.listener.simple} 统一配置。</li>
 * </ul>
 *
 * @author smarthc
 */
@Configuration
public class IotRabbitMqConfig {

    @Resource
    private IotProperties iotProperties;

    /**
     * 业务交换机（持久化、非自动删除）
     */
    @Bean
    public DirectExchange iotBusinessExchange() {
        return new DirectExchange(iotProperties.getRabbitMq().getBusinessExchange(), true, false);
    }

    /**
     * 业务队列（持久化），并绑定死信交换机。
     * 当消息被 NACK（requeue=false）或达到 TTL 后，将被路由到死信队列。
     */
    @Bean
    public Queue iotBusinessQueue() {
        Map<String, Object> args = new HashMap<>(4);
        args.put("x-dead-letter-exchange", iotProperties.getRabbitMq().getDeadLetterExchange());
        args.put("x-dead-letter-routing-key", iotProperties.getRabbitMq().getDeadLetterRoutingKey());
        return new Queue(iotProperties.getRabbitMq().getBusinessQueue(), true, false, false, args);
    }

    /**
     * 业务交换机与业务队列绑定
     */
    @Bean
    public Binding iotBusinessBinding() {
        return BindingBuilder.bind(iotBusinessQueue())
                .to(iotBusinessExchange())
                .with(iotProperties.getRabbitMq().getBusinessRoutingKey());
    }

    /**
     * 死信交换机（持久化、非自动删除）
     */
    @Bean
    public DirectExchange iotDeadLetterExchange() {
        return new DirectExchange(iotProperties.getRabbitMq().getDeadLetterExchange(), true, false);
    }

    /**
     * 死信队列（持久化）
     */
    @Bean
    public Queue iotDeadLetterQueue() {
        return new Queue(iotProperties.getRabbitMq().getDeadLetterQueue(), true, false, false);
    }

    /**
     * 死信交换机与死信队列绑定
     */
    @Bean
    public Binding iotDeadLetterBinding() {
        return BindingBuilder.bind(iotDeadLetterQueue())
                .to(iotDeadLetterExchange())
                .with(iotProperties.getRabbitMq().getDeadLetterRoutingKey());
    }
}
