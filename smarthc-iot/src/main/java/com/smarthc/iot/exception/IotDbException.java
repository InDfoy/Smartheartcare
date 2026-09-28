package com.smarthc.iot.exception;

/**
 * 物联网设备数据数据库写入异常
 * <p>
 * 用于标识数据库批量落库最终失败（重试耗尽），供消费端捕获后触发消息 NACK 重试。
 *
 * @author smarthc
 */
public class IotDbException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public IotDbException(String message) {
        super(message);
    }

    public IotDbException(String message, Throwable cause) {
        super(message, cause);
    }
}
