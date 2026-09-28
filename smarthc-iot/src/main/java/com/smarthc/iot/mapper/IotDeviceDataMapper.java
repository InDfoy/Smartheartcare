package com.smarthc.iot.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smarthc.iot.domain.IotDeviceData;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Date;
import java.util.List;

/**
 * 设备数据 Mapper（按月分表）。
 * <p>
 * 所有操作作用于 {@code iot_device_data_yyyyMM} 月表，表名经 {@code IotTableUtils}
 * 生成或白名单校验后方可传入（XML 中为 {@code ${}} 拼接，防注入）。
 *
 * @author smarthc
 */
@Mapper
public interface IotDeviceDataMapper extends BaseMapper<IotDeviceData> {

    /**
     * 批量插入指定月表，唯一键冲突时更新（依赖 uk_device_time，数据库层幂等）。
     */
    int batchInsertOrUpdate(@Param("tableName") String tableName, @Param("list") List<IotDeviceData> list);

    /**
     * 查询指定月表时间窗口内每个设备的最新一条数据（对账用）。
     */
    List<IotDeviceData> selectLatestPerDevice(@Param("tableName") String tableName,
                                              @Param("startTime") Date startTime);

    /**
     * 创建月表（IF NOT EXISTS，幂等）。
     */
    int createMonthlyTable(@Param("tableName") String tableName);

    /**
     * 查询当前库所有设备数据月表名（调用方须白名单过滤）。
     */
    List<String> selectMonthlyTableNames();

    /**
     * 统计月表总行数（归档校验用）。
     */
    long countAll(@Param("tableName") String tableName);

    /**
     * 按主键游标分批查询月表数据（归档导出用，首批 lastId 传 0）。
     */
    List<IotDeviceData> selectArchiveBatch(@Param("tableName") String tableName,
                                           @Param("lastId") Long lastId,
                                           @Param("limit") int limit);

    /**
     * 删除月表（仅归档校验通过后调用）。
     */
    int dropTable(@Param("tableName") String tableName);
}
