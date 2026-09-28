package com.smarthc.iot.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smarthc.iot.domain.IotDeviceData;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Date;
import java.util.List;

/**
 * 物联网设备上报数据 Mapper 接口
 *
 * @author smarthc
 */
@Mapper
public interface IotDeviceDataMapper extends BaseMapper<IotDeviceData> {

    /**
     * 批量插入，主键/唯一键冲突时更新。
     * <p>
     * 依赖唯一索引 {@code uk_device_time(device_id, timestamp)}，
     * 使用 {@code ON DUPLICATE KEY UPDATE} 实现数据库层幂等，杜绝重复数据入库。
     *
     * @param list 待插入的数据集合
     * @return 影响行数
     */
    int batchInsertOrUpdate(@Param("list") List<IotDeviceData> list);

    /**
     * 查询时间窗口内每个设备的最新一条数据（对账专用）。
     * <p>
     * 用于双写对账：以 MySQL 为数据真相源，取出每台设备的最新数据与 Redis 缓存比对，
     * 发现 Redis 滞后或缺失时用 MySQL 数据修复。
     *
     * @param startTime 查询窗口起点（一般取 Redis 最新数据 TTL 的天数，窗口外的设备缓存已自然过期，无需对账）
     * @return 每个设备最新一条数据集合
     */
    List<IotDeviceData> selectLatestPerDevice(@Param("startTime") Date startTime);
}
