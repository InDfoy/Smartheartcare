package com.smarthc.nursing.service;

import java.util.List;
import com.smarthc.nursing.domain.HealthAssessment;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 健康评估Service接口
 * 
 * @author alexis
 * @date 2025-06-22
 */
public interface IHealthAssessmentService extends IService<HealthAssessment>
{
    /**
     * 查询健康评估
     * 
     * @param id 健康评估主键
     * @return 健康评估
     */
    public HealthAssessment selectHealthAssessmentById(Long id);

    /**
     * 查询健康评估列表
     * 
     * @param healthAssessment 健康评估
     * @return 健康评估集合
     */
    public List<HealthAssessment> selectHealthAssessmentList(HealthAssessment healthAssessment);

    /**
     * 新增健康评估（异步提交）
     *
     * <p>提交评估任务后立即返回评估记录主键，AI 解析在后台线程池异步执行，
     * 前端通过 {@link #selectHealthAssessmentById(Long)} 轮询评估状态。</p>
     *
     * @param healthAssessment 健康评估
     * @return 评估记录主键
     */
    public Long insertHealthAssessment(HealthAssessment healthAssessment);

    /**
     * 重新评估（人工补偿入口）
     *
     * <p>针对评估失败（evaluateStatus=3）的记录，重新触发异步评估。</p>
     *
     * @param id 评估记录主键
     */
    public void reEvaluate(Long id);

    /**
     * 修改健康评估
     * 
     * @param healthAssessment 健康评估
     * @return 结果
     */
    public int updateHealthAssessment(HealthAssessment healthAssessment);

    /**
     * 批量删除健康评估
     * 
     * @param ids 需要删除的健康评估主键集合
     * @return 结果
     */
    public int deleteHealthAssessmentByIds(Long[] ids);

    /**
     * 删除健康评估信息
     * 
     * @param id 健康评估主键
     * @return 结果
     */
    public int deleteHealthAssessmentById(Long id);
}
