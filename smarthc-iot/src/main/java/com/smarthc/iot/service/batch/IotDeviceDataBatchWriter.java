package com.smarthc.iot.service.batch;

import com.alibaba.fastjson2.JSON;
import com.smarthc.iot.config.IotProperties;
import com.smarthc.iot.constant.IotConstants;
import com.smarthc.iot.domain.IotDeviceData;
import com.smarthc.iot.exception.IotDbException;
import com.smarthc.iot.mapper.IotDeviceDataMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 设备数据批量写入器（Redis List 持久化缓冲版）
 *
 * <p><b>解决的核心问题：</b>旧实现将待落库数据攒在 JVM 内存 List 中，服务崩溃时未落库的数据会随进程消失，
 * 且消息可能已被 ACK，造成"已确认但未落库"的数据丢失窗口。</p>
 *
 * <p><b>持久化缓冲设计（缺陷 1 解决方案）：</b></p>
 * <ol>
 *     <li>消费侧只做一件事：将数据 {@code RPUSH} 进 Redis List（{@value IotConstants#DATA_BUFFER_KEY}），
 *         Redis 自带 RDB/AOF 持久化，数据入队即落盘，进程崩溃不丢失；</li>
 *     <li>批量落库任务从 List 头部 {@code LRANGE} 取一批（FIFO），<b>落库成功后</b>才 {@code LTRIM} 删除，
 *         "取"与"删"分离，落库失败数据留在 List 中等待下一轮重试；</li>
 *     <li>服务启动时通过 {@link ApplicationReadyEvent} 触发一次冲刷，自动恢复崩溃前遗留在 List 中的数据
 *         （恢复期间若发生重复插入，由数据库唯一索引 {@code uk_device_time} + ON DUPLICATE KEY UPDATE 兜底幂等）；</li>
 *     <li>若 Redis 本身不可用，{@code add()} 抛出异常，由消费端触发消息 NACK 重入队列，
 *         消息仍留在 RabbitMQ 中，待 Redis 恢复后重新消费，保证任何环节不丢数据。</li>
 * </ol>
 *
 * <p><b>并发说明：</b>定时冲刷与对账任务触发的冲刷通过 {@link ReentrantLock} 串行化，
 * 避免"两个线程同时 LRANGE 同一批数据后各自 LTRIM"导致的重复删除。</p>
 *
 * @author smarthc
 */
@Slf4j
@Component
public class IotDeviceDataBatchWriter {

    @Resource
    private IotDeviceDataMapper iotDeviceDataMapper;

    @Resource
    private IotProperties iotProperties;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /** 冲刷互斥锁：串行化定时冲刷、对账前冲刷、启动恢复三条路径 */
    private final ReentrantLock flushLock = new ReentrantLock();

    /**
     * 追加一条设备数据到 Redis 持久化缓冲 List。
     *
     * <p>设计说明：数据入 List 即由 Redis 持久化保障，此后无论服务是否崩溃，数据都不会丢失，
     * 因此本方法成功返回后，消费端即可安全 ACK 消息。数据库写入失败由定时冲刷任务自行重试，
     * 与 MQ 消息生命周期解耦。</p>
     *
     * <p>若 Redis 不可用则抛出 {@link IotDbException}，由消费端 NACK 使消息重入 RabbitMQ 队列，
     * 等待 Redis 恢复后重新消费——消息不丢。</p>
     *
     * @param data 设备数据实体
     */
    public void add(IotDeviceData data) {
        try {
            stringRedisTemplate.opsForList().rightPush(IotConstants.DATA_BUFFER_KEY, JSON.toJSONString(data));
        } catch (Exception e) {
            log.error("[IoT] 数据写入 Redis 持久化缓冲失败，消息将由消费端 NACK 重入队列待重试，deviceId={}",
                    data.getDeviceId(), e);
            throw new IotDbException("设备数据写入 Redis 持久化缓冲失败", e);
        }
    }

    /**
     * 定时批量落库任务（每 batchFlushIntervalMs 毫秒触发一次）。
     *
     * <p>每轮最多处理 {@link IotProperties#getFlushMaxBatchesPerRound()} 个批次，
     * 防止缓冲大量积压时单轮执行过久。落库失败的批次保留在 List 中，等待下一轮重试；
     * 单轮内某批次重试耗尽后中断本轮，避免雪崩式无效重试。</p>
     */
    @Scheduled(fixedDelayString = "${iot.batch-flush-interval-ms:5000}")
    public void scheduledFlush() {
        try {
            flush();
        } catch (Exception e) {
            log.warn("[IoT] 定时批量落库中断，未落库数据保留在 Redis 缓冲中等待下一轮重试", e);
        }
    }

    /**
     * 供对账任务等外部调用：立即冲刷缓冲（对账前必须先落库，保证 MySQL 是最新的）。
     */
    public void flushNow() {
        flush();
    }

    /**
     * 服务启动完成后的崩溃恢复：冲刷上次进程退出前遗留在 Redis 缓冲 List 中的数据。
     *
     * <p>Redis List 跨进程重启存活，因此恢复动作与常规冲刷完全一致，无需特殊逻辑；
     * 若恢复时发生重复插入（上次落库成功但 LTRIM 前崩溃），由唯一索引幂等兜底。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        try {
            Long leftover = stringRedisTemplate.opsForList().size(IotConstants.DATA_BUFFER_KEY);
            if (leftover != null && leftover > 0) {
                log.warn("[IoT] 检测到上次进程遗留的未落库缓冲数据 {} 条，开始启动恢复", leftover);
                flush();
            }
        } catch (Exception e) {
            log.error("[IoT] 启动恢复检查失败，将由定时冲刷任务兜底重试", e);
        }
    }

    /**
     * 冲刷一次：循环从 Redis List 头部取批次落库，直到缓冲清空或达到单轮批次上限。
     *
     * <p>关键顺序：<b>先落库、成功后 LTRIM 删除</b>。若落库成功但 LTRIM 失败（Redis 抖动），
     * 下一轮会重复处理同一批数据，由数据库唯一索引 + ON DUPLICATE KEY UPDATE 保证幂等，不产生重复数据。</p>
     */
    private void flush() {
        flushLock.lock();
        try {
            int round = 0;
            while (round < iotProperties.getFlushMaxBatchesPerRound()) {
                Long len = stringRedisTemplate.opsForList().size(IotConstants.DATA_BUFFER_KEY);
                if (len == null || len == 0) {
                    return;
                }
                int take = (int) Math.min(len, iotProperties.getBatchSize());

                // 从 List 头部取最早的一批（FIFO），此时不删除
                List<String> jsonList = stringRedisTemplate.opsForList()
                        .range(IotConstants.DATA_BUFFER_KEY, 0, take - 1);
                if (jsonList == null || jsonList.isEmpty()) {
                    return;
                }
                List<IotDeviceData> batch = new ArrayList<>(jsonList.size());
                for (String json : jsonList) {
                    batch.add(JSON.parseObject(json, IotDeviceData.class));
                }

                // 落库（含重试）；失败则中断本轮，数据留在 List 中
                insertWithRetry(batch);

                // 落库成功后才删除已处理部分：保留索引 take 及之后的数据
                stringRedisTemplate.opsForList().trim(IotConstants.DATA_BUFFER_KEY, take, -1);
                log.info("[IoT] 设备数据批量落库成功，条数={}，剩余缓冲={}", batch.size(),
                        len - take);
                round++;
            }
        } finally {
            flushLock.unlock();
        }
    }

    /**
     * 带重试的批量写入。
     * 写入失败自动重试 dbRetryCount 次，仍失败则记录错误日志与原始消息内容后抛出异常，
     * 由调用方决定中断本轮冲刷（数据保留在 Redis 缓冲中，等待下一轮重试）。
     *
     * @param batch 待写入批次
     */
    private void insertWithRetry(List<IotDeviceData> batch) {
        int retry = 0;
        while (true) {
            try {
                iotDeviceDataMapper.batchInsertOrUpdate(batch);
                return;
            } catch (Exception e) {
                retry++;
                if (retry > iotProperties.getDbRetryCount()) {
                    // 记录原始消息内容，便于后续人工补偿
                    log.error("[IoT] 设备数据批量落库重试 {} 次后仍失败，数据保留在 Redis 缓冲等待下轮重试，原始消息内容：{}",
                            iotProperties.getDbRetryCount(), JSON.toJSONString(batch), e);
                    throw new IotDbException("设备数据批量写入数据库失败", e);
                }
                log.warn("[IoT] 设备数据批量落库失败，第 {} 次重试（共 {} 次），条数={}",
                        retry, iotProperties.getDbRetryCount(), batch.size(), e);
                sleepQuietly(retry * 500L);
            }
        }
    }

    /**
     * 简单退避等待，忽略中断
     */
    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
