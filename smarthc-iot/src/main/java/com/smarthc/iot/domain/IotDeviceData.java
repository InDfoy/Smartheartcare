package com.smarthc.iot.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Date;

/**
 * 物联网设备上报数据实体，对应表 iot_device_data
 *
 * @author smarthc
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("iot_device_data")
public class IotDeviceData implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 主键 ID，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 消息 ID（用于幂等追溯） */
    private String msgId;

    /** 设备 ID */
    private String deviceId;

    /** 设备上报时间戳（毫秒） */
    private Long timestamp;

    /** 设备全量上报数据（JSON 字符串，映射 MySQL JSON 列） */
    private String data;

    /** 创建时间 */
    private Date createTime;
}
