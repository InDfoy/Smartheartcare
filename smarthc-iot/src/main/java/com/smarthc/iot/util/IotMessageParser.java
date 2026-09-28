package com.smarthc.iot.util;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.smarthc.iot.domain.IotDeviceMessage;

/**
 * 设备上报消息解析工具
 * <p>
 * 将 RabbitMQ 消息体（JSON 字符串）解析为 {@link IotDeviceMessage}。
 * 解析失败（非 JSON、字段缺失导致类型不匹配等）会抛出运行时异常，
 * 由消费端捕获后直接 ACK 丢弃并记录错误日志，不进行重试。
 *
 * @author smarthc
 */
public final class IotMessageParser {

    private IotMessageParser() {
    }

    /**
     * 解析消息体
     *
     * @param body RabbitMQ 消息体字符串
     * @return 解析后的设备消息对象
     */
    public static IotDeviceMessage parse(String body) {
        if (body == null || body.trim().isEmpty()) {
            throw new IllegalArgumentException("消息体为空");
        }
        JSONObject root = JSON.parseObject(body);
        if (root == null) {
            throw new IllegalArgumentException("消息体不是合法 JSON");
        }

        // 消息 ID：兼容 msgId / messageId 两种命名
        String msgId = root.getString("msgId");
        if (msgId == null || msgId.isEmpty()) {
            msgId = root.getString("messageId");
        }

        // 设备 ID：兼容 deviceId / iotId 两种命名
        String deviceId = root.getString("deviceId");
        if (deviceId == null || deviceId.isEmpty()) {
            deviceId = root.getString("iotId");
        }

        Long timestamp = root.getLong("timestamp");

        // 设备全量数据：若 data 为对象则序列化为 JSON 字符串；为空则回退为整条报文
        Object dataObj = root.get("data");
        String data;
        if (dataObj == null) {
            data = root.toJSONString();
        } else if (dataObj instanceof String) {
            data = (String) dataObj;
        } else {
            data = JSON.toJSONString(dataObj);
        }

        IotDeviceMessage message = new IotDeviceMessage();
        message.setMsgId(msgId);
        message.setDeviceId(deviceId);
        message.setTimestamp(timestamp);
        message.setData(data);
        return message;
    }
}
