package com.smarthc.iot.service.batch;

import com.alibaba.fastjson2.JSON;
import com.smarthc.iot.config.IotProperties;
import com.smarthc.iot.constant.IotConstants;
import com.smarthc.iot.domain.IotDeviceData;
import com.smarthc.iot.exception.IotDbException;
import com.smarthc.iot.mapper.IotDeviceDataMapper;
import com.smarthc.iot.util.IotTableUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 设备数据批量写入器：Redis List 持久化缓冲 + 按月分表落库。
 * <ul>
 *     <li>缓冲：数据 RPUSH 进 Redis List 即落盘，落库成功后才 LTRIM 删除，崩溃不丢数据；</li>
 *     <li>分表：按数据时间戳路由到月表 {@code iot_device_data_yyyyMM}，单表规模恒定。</li>
 * </ul>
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

    /** 冲刷互斥锁：串行化定时冲刷、对账前冲刷、启动恢复 */
    private final ReentrantLock flushLock = new ReentrantLock();

    /** 已确认存在的月表缓存，避免每批都发 DDL 探测 */
    private final Set<String> knownTables = ConcurrentHashMap.newKeySet();

    /**
     * 追加数据到 Redis 持久化缓冲。
     * <p>入队成功即可由消费端 ACK；Redis 不可用时抛异常，消费端 NACK 使消息重入队列。</p>
     */
    public void add(IotDeviceData data) {
        try {
            stringRedisTemplate.opsForList().rightPush(IotConstants.DATA_BUFFER_KEY, JSON.toJSONString(data));
        } catch (Exception e) {
            log.error("[IoT] 数据写入 Redis 缓冲失败，消息将由消费端 NACK 重试，deviceId={}", data.getDeviceId(), e);
            throw new IotDbException("设备数据写入 Redis 持久化缓冲失败", e);
        }
    }

    /**
     * 定时批量落库，失败不抛异常（数据留在缓冲中等待下轮）。
     */
    @Scheduled(fixedDelayString = "${iot.batch-flush-interval-ms:5000}")
    public void scheduledFlush() {
        try {
            flush();
        } catch (Exception e) {
            log.warn("[IoT] 定时批量落库中断，数据保留在缓冲中等待重试", e);
        }
    }

    /**
     * 立即冲刷缓冲（对账前调用，保证 MySQL 最新）。
     */
    public void flushNow() {
        flush();
    }

    /**
     * 启动恢复：冲刷上次进程遗留的缓冲数据。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        try {
            Long leftover = stringRedisTemplate.opsForList().size(IotConstants.DATA_BUFFER_KEY);
            if (leftover != null && leftover > 0) {
                log.warn("[IoT] 检测到遗留缓冲数据 {} 条，开始启动恢复", leftover);
                flush();
            }
        } catch (Exception e) {
            log.error("[IoT] 启动恢复检查失败，将由定时任务兜底", e);
        }
    }

    /**
     * 冲刷一轮：循环取批 → 按月分组 → 逐表落库 → 成功才删除对应区间。
     * <p>部分分组失败时，失败数据回填缓冲尾部重试；重复插入由唯一索引幂等兜底。</p>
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

                List<String> jsonList = stringRedisTemplate.opsForList()
                        .range(IotConstants.DATA_BUFFER_KEY, 0, take - 1);
                if (jsonList == null || jsonList.isEmpty()) {
                    return;
                }
                List<IotDeviceData> batch = new ArrayList<>(jsonList.size());
                for (String json : jsonList) {
                    batch.add(JSON.parseObject(json, IotDeviceData.class));
                }

                // 按时间戳所在月份分组（一批可能跨月）
                Map<String, List<IotDeviceData>> groups = new LinkedHashMap<>();
                for (IotDeviceData data : batch) {
                    long ts = data.getTimestamp() != null ? data.getTimestamp() : System.currentTimeMillis();
                    if (data.getTimestamp() == null) {
                        log.warn("[IoT] 数据缺少时间戳，按当前时间路由月表，deviceId={}", data.getDeviceId());
                        data.setTimestamp(ts);
                    }
                    groups.computeIfAbsent(IotTableUtils.tableOf(ts), k -> new ArrayList<>()).add(data);
                }

                // 逐表落库，收集失败分组
                List<IotDeviceData> failedItems = new ArrayList<>();
                for (Map.Entry<String, List<IotDeviceData>> entry : groups.entrySet()) {
                    try {
                        ensureTableExists(entry.getKey());
                        insertWithRetry(entry.getKey(), entry.getValue());
                    } catch (RuntimeException e) {
                        failedItems.addAll(entry.getValue());
                    }
                }

                // 失败数据回填尾部（LTRIM 保留区间之外），再删除已处理头部
                if (!failedItems.isEmpty()) {
                    List<String> failedJson = new ArrayList<>(failedItems.size());
                    for (IotDeviceData item : failedItems) {
                        failedJson.add(JSON.toJSONString(item));
                    }
                    stringRedisTemplate.opsForList().rightPushAll(IotConstants.DATA_BUFFER_KEY, failedJson);
                }
                stringRedisTemplate.opsForList().trim(IotConstants.DATA_BUFFER_KEY, take, -1);

                if (!failedItems.isEmpty()) {
                    log.error("[IoT] 本批 {} 条中 {} 条落库失败，已回填缓冲尾部等待重试", batch.size(), failedItems.size());
                    throw new IotDbException("部分月表落库失败，失败数据已回填缓冲尾部");
                }
                log.info("[IoT] 批量落库成功，条数={}，月表={}，剩余缓冲={}", batch.size(), groups.keySet(), len - take);
                round++;
            }
        } finally {
            flushLock.unlock();
        }
    }

    /**
     * 确保月表存在：查缓存，未命中则执行幂等 DDL 并写缓存。
     */
    private void ensureTableExists(String tableName) {
        if (knownTables.contains(tableName)) {
            return;
        }
        iotDeviceDataMapper.createMonthlyTable(tableName);
        knownTables.add(tableName);
        log.info("[IoT] 月表 {} 已就绪", tableName);
    }

    /**
     * 带重试的批量写入：失败重试 dbRetryCount 次，仍失败记录原始内容后抛异常。
     */
    private void insertWithRetry(String tableName, List<IotDeviceData> batch) {
        int retry = 0;
        while (true) {
            try {
                iotDeviceDataMapper.batchInsertOrUpdate(tableName, batch);
                return;
            } catch (Exception e) {
                retry++;
                if (retry > iotProperties.getDbRetryCount()) {
                    log.error("[IoT] 月表 {} 落库重试 {} 次仍失败，原始内容：{}",
                            tableName, iotProperties.getDbRetryCount(), JSON.toJSONString(batch), e);
                    throw new IotDbException("设备数据批量写入失败，月表=" + tableName, e);
                }
                log.warn("[IoT] 月表 {} 落库失败，第 {} 次重试（共 {} 次），条数={}",
                        tableName, retry, iotProperties.getDbRetryCount(), batch.size(), e);
                sleepQuietly(retry * 500L);
            }
        }
    }

    /**
     * 退避等待，忽略中断
     */
    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
