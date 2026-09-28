package com.smarthc.iot.service.impl;

import com.alibaba.fastjson2.JSON;
import com.smarthc.iot.config.IotProperties;
import com.smarthc.iot.constant.IotConstants;
import com.smarthc.iot.domain.IotDeviceData;
import com.smarthc.iot.domain.IotDeviceMessage;
import com.smarthc.iot.service.IIotDeviceDataService;
import com.smarthc.iot.service.batch.IotDeviceDataBatchWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.Date;
import java.util.concurrent.TimeUnit;

/**
 * 物联网设备数据服务实现
 * <p>
 * 双写策略：
 * <ol>
 *     <li>Redis：以单条 set 命令覆盖写入设备最新状态，失败仅记录 error 日志，不阻塞主流程；</li>
 *     <li>MySQL：交给批量写入器异步累积（20 条或 5 秒），降低数据库 IO 压力。</li>
 * </ol>
 *
 * @author smarthc
 */
@Slf4j
@Service
public class IotDeviceDataServiceImpl implements IIotDeviceDataService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IotDeviceDataBatchWriter batchWriter;

    @Resource
    private IotProperties iotProperties;

    /**
     * 处理设备上报消息
     *
     * @param message 解析后的设备消息
     */
    @Override
    public void process(IotDeviceMessage message) {
        // 1. 实时最新状态写入 Redis（失败不阻塞主流程）
        saveLatestToRedis(message);

        // 2. 全量历史数据异步批量写入 MySQL（阈值触发时同步落库，失败会抛异常交给消费端 NACK 重试）
        batchWriter.add(toEntity(message));
    }

    /**
     * 将设备最新数据写入 Redis，key = iot:device:latest:{deviceId}
     * <p>
     * 使用单条 set 命令完成覆盖，保证更新原子性；设置默认 7 天过期，长期不上线设备自动清理。
     * Redis 写入失败仅记录 error 日志，继续执行数据库写入，不阻塞主流程。
     */
    private void saveLatestToRedis(IotDeviceMessage message) {
        try {
            String key = IotConstants.DEVICE_LATEST_KEY_PREFIX + message.getDeviceId();
            stringRedisTemplate.opsForValue().set(key, JSON.toJSONString(message),
                    iotProperties.getRedisLatestTtlDays(), TimeUnit.DAYS);
        } catch (Exception e) {
            log.error("[IoT] 设备最新数据写入 Redis 失败，跳过并继续写入数据库，deviceId={}", message.getDeviceId(), e);
        }
    }

    /**
     * 构造数据库实体
     */
    private IotDeviceData toEntity(IotDeviceMessage message) {
        return IotDeviceData.builder()
                .msgId(message.getMsgId())
                .deviceId(message.getDeviceId())
                .timestamp(message.getTimestamp())
                .data(message.getData())
                .createTime(new Date())
                .build();
    }
}
