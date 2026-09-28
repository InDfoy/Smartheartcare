package com.smarthc.iot.task;

import com.alibaba.fastjson2.JSON;
import com.smarthc.iot.config.IotProperties;
import com.smarthc.iot.constant.IotConstants;
import com.smarthc.iot.domain.IotDeviceData;
import com.smarthc.iot.domain.IotDeviceMessage;
import com.smarthc.iot.mapper.IotDeviceDataMapper;
import com.smarthc.iot.service.batch.IotDeviceDataBatchWriter;
import com.smarthc.iot.util.IotTableUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Redis 与 MySQL 双写对账任务：以 MySQL 为真相源，定时比对并修复 Redis 滞后数据。
 * <p>
 * 流程：冲刷缓冲（保证 MySQL 最新）→ 查窗口内（= Redis TTL）每设备最新一条 →
 * 与 Redis 时间戳比对 → 不一致则以 MySQL 数据覆盖回写 Redis → 输出对账统计。
 * Redis 最多落后一个对账周期即被自动修复，保障最终一致。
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

        // 第二步：查询时间窗口内每个设备的最新一条数据（窗口 = Redis 最新数据 TTL）。
        // 分表适配：窗口可能跨月（如 7 天窗口横跨两个月），逐张相关月表查询后按设备合并取最新
        Date startTime = new Date(System.currentTimeMillis()
                - TimeUnit.DAYS.toMillis(iotProperties.getRedisLatestTtlDays()));
        List<IotDeviceData> latestPerDevice = queryLatestPerDeviceAcrossTables(startTime);
        if (latestPerDevice.isEmpty()) {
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
     * 跨月表查询窗口内每个设备的最新一条：按窗口筛选相关月表，逐表查询后按设备合并取最新。
     * 表名来自 information_schema，须经白名单校验。
     */
    private List<IotDeviceData> queryLatestPerDeviceAcrossTables(Date startTime) {
        YearMonth windowStartMonth = YearMonth.from(startTime.toInstant()
                .atZone(java.time.ZoneId.systemDefault()));
        YearMonth currentMonth = YearMonth.now();

        // 查询库中全部月表名，白名单过滤 + 按窗口过滤
        List<String> allTables = iotDeviceDataMapper.selectMonthlyTableNames();
        List<String> relevantTables = new ArrayList<>();
        if (allTables != null) {
            for (String table : allTables) {
                if (!IotTableUtils.isValidMonthlyTable(table)) {
                    continue;
                }
                YearMonth month = IotTableUtils.monthOf(table);
                if (!month.isBefore(windowStartMonth) && !month.isAfter(currentMonth)) {
                    relevantTables.add(table);
                }
            }
        }

        // 逐表查询并按设备合并取最新
        Map<String, IotDeviceData> merged = new HashMap<>();
        for (String table : relevantTables) {
            List<IotDeviceData> list = iotDeviceDataMapper.selectLatestPerDevice(table, startTime);
            if (list == null) {
                continue;
            }
            for (IotDeviceData data : list) {
                merged.merge(data.getDeviceId(), data, (oldOne, newOne) ->
                        newOne.getTimestamp() != null && newOne.getTimestamp() > oldOne.getTimestamp()
                                ? newOne : oldOne);
            }
        }
        return new ArrayList<>(merged.values());
    }

    /**
     * 判断 Redis 缓存是否与 MySQL 一致：缺失、解析失败或时间戳落后均视为不一致。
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
