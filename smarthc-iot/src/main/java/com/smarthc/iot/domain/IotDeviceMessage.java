package com.smarthc.iot.domain;

import lombok.Data;

import java.io.Serializable;

/**
 * 物联网设备上报消息对象
 * <p>
 * 对应阿里云 IoT 平台规则引擎转发到 RabbitMQ 的消息体，标准报文结构示例：
 * <pre>
 * {
 *   "msgId": "唯一消息ID",
 *   "deviceId": "设备ID",
 *   "timestamp": 1724058000000,
 *   "data": { ...设备全量上报数据... }
 * }
 * </pre>
 *
 * @author smarthc
 */
@Data
public class IotDeviceMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 消息唯一 ID（消费端幂等去重依据） */
    private String msgId;

    /** 设备 ID */
    private String deviceId;

    /** 设备上报时间戳（毫秒） */
    private Long timestamp;

    /** 设备全量上报数据（JSON 字符串） */
    private String data;
}
