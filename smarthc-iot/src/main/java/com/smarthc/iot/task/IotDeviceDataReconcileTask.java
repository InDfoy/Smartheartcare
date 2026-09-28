package com.smarthc.iot.task;

import com.alibaba.fastjson2.JSON;
import com.smarthc.iot.config.IotProperties;
import com.smarthc.iot.constant.IotConstants;
import com.smarthc.iot.domain.IotDeviceData;
import com.smarthc.iot.domain.IotDeviceMessage;
import com.smarthc.iot.mapper.IotDeviceDataMapper;
import com.smarthc.iot.service.batch.IotDeviceDataBatchWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Redis 与 MySQL 双写对账任务（缺陷 2 解决方案）
 *
 * <p><b>解决的核心问题：</b>设备数据双写（Redis 最新状态 + MySQL 全量历史）之间没有事务保障，
 * 任一路径写入失败会造成两边数据不一致，且原实现没有发现与修复机制。</p>
 *
 * <p><b>对账设计（最终一致 + 以 MySQL 为真相源）：</b></p>
 * <ol>
 *     <li><b>冲刷缓冲</b>：对账前先强制冲刷批量缓冲，保证 MySQL 已包含全部已消费数据，
 *         避免"MySQL 数据还在缓冲中"造成的误判；</li>
 *     <li><b>取真相</b>：查询时间窗口内每个设备在 MySQL 中的最新一条数据
 *         （窗口 = Redis 最新数据 TTL，窗口外的设备缓存已自然过期，无需对账）；</li>
 *     <li><b>逐台比对</b>：解析 Redis 中 {@code iot:device:latest:{deviceId}} 的时间戳，
 *         与 MySQL 侧比对，Redis 缺失、解析失败或时间戳滞后均判定为不一致；</li>
 *     <li><b>以库修缓存</b>：不一致时用 MySQL 数据覆盖回写 Redis（保持原 TTL 策略），
 *         Redis 最多落后一个对账周期即被自动修复；</li>
 *     <li><b>健康度统计</b>：输出对账汇总日志，不一致数突增可作为 Redis/MySQL 故障的预警信号。</li>
 * </ol>
 *
 * <p><b>为什么以 MySQL 为准：</b>双写链路中 Redis 写失败为"跳过继续"策略，
 * MySQL 历史数据总是更完整；Redis 只是加速视图，任何 Redis 数据都可由 MySQL 重建。</p>
 *
 * <p>可通过 {@code iot.reconcile-enabled=false} 关闭。</p>
 *
 * @author smarthc
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "iot.reconcile-enabled", havingValue = "true", matchIfMissing = true)
public class IotDeviceDataReconcileTask {

    @Resource
    private IotDeviceDataMapper iotDeviceDataMapper;

    @Resource
    private IotDeviceDataBatchWriter batchWriter;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IotProperties iotProperties;

    /**
     * 定时对账：默认每小时执行一次，启动 1 分钟后首次执行（避开启动高峰）。
     */
    @Scheduled(initialDelayString = "60000", fixedDelayString = "${iot.reconcile-interval-ms:3600000}")
    public void reconcile() {
        log.info("[IoT对账] 双写对账任务开始执行");

        // 第一步：先冲刷批量缓冲，确保 MySQL 已包含全部已消费数据（MySQL 是对账基准，必须最新）
        try {
            batchWriter.flushNow();
        } catch (Exception e) {
            log.warn("[IoT对账] 对账前缓冲冲刷失败，本轮以 MySQL 当前数据继续对账", e);
        }

        // 第二步：查询时间窗口内每个设备的最新一条数据（窗口 = Redis 最新数据 TTL）
        Date startTime = new Date(System.currentTimeMillis()
                - TimeUnit.DAYS.toMillis(iotProperties.getRedisLatestTtlDays()));
        List<IotDeviceData> latestPerDevice = iotDeviceDataMapper.selectLatestPerDevice(startTime);
        if (latestPerDevice == null || latestPerDevice.isEmpty()) {
            log.info("[IoT对账] 窗口内无设备数据，本轮对账结束");
            return;
        }

        int consistent = 0;
        int fixed = 0;
        int failed = 0;

        // 第三步：逐设备比对 Redis 与 MySQL 的时间戳
        for (IotDeviceData dbData : latestPerDevice) {
            try {
                String key = IotConstants.DEVICE_LATEST_KEY_PREFIX + dbData.getDeviceId();
                String redisValue = stringRedisTemplate.opsForValue().get(key);

                if (isConsistent(redisValue, dbData.getTimestamp())) {
                    consistent++;
                    continue;
                }

                // 第四步：不一致（缺失/解析失败/滞后），以 MySQL 数据修复 Redis
                IotDeviceMessage message = toMessage(dbData);
                stringRedisTemplate.opsForValue().set(key, JSON.toJSONString(message),
                        iotProperties.getRedisLatestTtlDays(), TimeUnit.DAYS);
                fixed++;
                log.warn("[IoT对账] 设备 {} 的 Redis 最新数据滞后或缺失，已用 MySQL 数据修复（dbTimestamp={}）",
                        dbData.getDeviceId(), dbData.getTimestamp());
            } catch (Exception e) {
                // 单台设备异常不中断整轮对账
                failed++;
                log.error("[IoT对账] 设备 {} 对账处理异常", dbData.getDeviceId(), e);
            }
        }

        // 第五步：健康度统计。不一致数突增通常意味着 Redis 或批量落库出现故障，可作为预警信号
        log.info("[IoT对账] 对账完成：比对设备 {} 台，一致 {}，修复 {}，异常 {}",
                latestPerDevice.size(), consistent, fixed, failed);
        if (fixed + failed > latestPerDevice.size() / 2) {
            log.error("[IoT对账] 本轮不一致数量占比过高（{}/{}），请检查 Redis 可用性与批量落链路是否正常",
                    fixed + failed, latestPerDevice.size());
        }
    }

    /**
     * 判断 Redis 缓存与 MySQL 最新数据是否一致。
     *
     * @param redisValue  Redis 中的最新数据 JSON（IotDeviceMessage 序列化结果）
     * @param dbTimestamp MySQL 侧最新数据的时间戳
     * @return true 表示一致（Redis 时间戳不落后于 MySQL）
     */
    private boolean isConsistent(String redisValue, Long dbTimestamp) {
        if (redisValue == null || redisValue.isEmpty()) {
            // Redis 缺失（写入失败或 TTL 过期后 MySQL 又有新数据）
            return false;
        }
        try {
            IotDeviceMessage redisMessage = JSON.parseObject(redisValue, IotDeviceMessage.class);
            if (redisMessage == null || redisMessage.getTimestamp() == null) {
                return false;
            }
            // Redis 时间戳不落后于 MySQL 即视为一致
            return redisMessage.getTimestamp() >= dbTimestamp;
        } catch (Exception e) {
            // Redis 值损坏无法解析，判定不一致并修复
            return false;
        }
    }

    /**
     * 数据库实体转 Redis 存储的消息对象（两者字段一一对应）。
     */
    private IotDeviceMessage toMessage(IotDeviceData dbData) {
        IotDeviceMessage message = new IotDeviceMessage();
        message.setMsgId(dbData.getMsgId());
        message.setDeviceId(dbData.getDeviceId());
        message.setTimestamp(dbData.getTimestamp());
        message.setData(dbData.getData());
        return message;
    }
}
