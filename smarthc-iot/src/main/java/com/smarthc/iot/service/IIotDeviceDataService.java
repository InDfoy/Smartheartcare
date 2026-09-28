package com.smarthc.iot.service;

import com.smarthc.iot.domain.IotDeviceMessage;

/**
 * 物联网设备数据服务接口
 * <p>
 * 职责：将解析后的设备消息进行双写存储——
 * <ul>
 *     <li>实时最新状态写入 Redis；</li>
 *     <li>全量历史数据异步批量写入 MySQL。</li>
 * </ul>
 *
 * @author smarthc
 */
public interface IIotDeviceDataService {

    /**
     * 处理单条设备上报消息（双写存储）
     *
     * @param message 解析后的设备消息
     */
    void process(IotDeviceMessage message);
}
