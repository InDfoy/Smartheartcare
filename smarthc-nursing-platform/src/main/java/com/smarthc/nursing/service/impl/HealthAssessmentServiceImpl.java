package com.smarthc.nursing.service.impl;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;

import javax.annotation.Resource;

import com.alibaba.fastjson2.JSON;
import com.smarthc.common.ai.AIModelInvoker;
import com.smarthc.common.ai.AiJsonContentCleaner;
import com.smarthc.common.constant.CacheConstants;
import com.smarthc.common.exception.base.BaseException;
import com.smarthc.common.utils.IDCardUtils;
import com.smarthc.common.utils.StringUtils;
import com.smarthc.nursing.vo.healthReport.HealthReportVo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import com.smarthc.nursing.mapper.HealthAssessmentMapper;
import com.smarthc.nursing.domain.HealthAssessment;
import com.smarthc.nursing.service.IHealthAssessmentService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;

/**
 * 健康评估Service业务层处理
 *
 * <p>设计说明：</p>
 * <ol>
 *     <li><b>异步化</b>：AI 调用耗时数秒到数十秒，若同步等待会阻塞接口。这里先落一条"评估中"记录并立即返回，
 *     将 AI 解析提交到独立线程池 {@code aiEvaluateExecutor} 异步执行，前端轮询状态。</li>
 *     <li><b>JSON 解析自愈</b>：大模型返回可能带 Markdown 包裹或字段异常。先本地清洗剥壳，
 *     失败则拼"原始返回 + 解析报错"的修复 Prompt 二次调用模型自纠错。</li>
 *     <li><b>降级补偿</b>：最终仍失败不抛异常阻断业务，而是将记录标记为"失败"并写入错误信息，支持人工重新评估。</li>
 * </ol>
 *
 * @author alexis
 * @date 2025-06-22
 */
@Service
@Slf4j
public class HealthAssessmentServiceImpl extends ServiceImpl<HealthAssessmentMapper, HealthAssessment> implements IHealthAssessmentService
{
    /** 评估状态：评估中 */
    private static final int STATUS_EVALUATING = 1;
    /** 评估状态：已完成 */
    private static final int STATUS_DONE = 2;
    /** 评估状态：失败 */
    private static final int STATUS_FAILED = 3;

    @Autowired
    private HealthAssessmentMapper healthAssessmentMapper;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @Autowired
    private AIModelInvoker aiModelInvoker;

    /** AI 评估异步线程池（与 IoT 线程池物理隔离） */
    @Resource(name = "aiEvaluateExecutor")
    private ExecutorService aiEvaluateExecutor;

    /**
     * 查询健康评估
     *
     * @param id 健康评估主键
     * @return 健康评估
     */
    @Override
    public HealthAssessment selectHealthAssessmentById(Long id)
    {
        return getById(id);
    }

    /**
     * 查询健康评估列表
     *
     * @param healthAssessment 健康评估
     * @return 健康评估
     */
    @Override
    public List<HealthAssessment> selectHealthAssessmentList(HealthAssessment healthAssessment)
    {
        return healthAssessmentMapper.selectHealthAssessmentList(healthAssessment);
    }

    /**
     * 新增健康评估（异步提交）
     *
     * <p>流程：先保存一条"评估中"记录 → 提交线程池异步执行 AI 解析 → 立即返回主键。
     * 前端拿到主键后轮询 {@link #selectHealthAssessmentById(Long)} 获取最终评估状态。</p>
     *
     * @param healthAssessment 健康评估
     * @return 评估记录主键
     */
    @Override
    public Long insertHealthAssessment(HealthAssessment healthAssessment)
    {
        // 从 Redis 读取体检报告内容并组装提示词（此时 Redis 中必须有上传的报告文本）
        String userPrompt = buildUserPrompt(healthAssessment.getIdCard());

        // 先落一条"评估中"记录，保证异步任务有主键可更新，接口立即返回
        healthAssessment.setEvaluateStatus(STATUS_EVALUATING);
        healthAssessment.setAssessmentTime(LocalDateTime.now());
        save(healthAssessment);
        Long id = healthAssessment.getId();

        // 提交异步任务执行 AI 解析
        aiEvaluateExecutor.submit(() -> doEvaluate(id, userPrompt));

        return id;
    }

    /**
     * 重新评估（人工补偿入口）
     *
     * <p>评估失败后，管理员可重新触发。报告内容需重新上传到 Redis（沿用 uploadFile 流程）。</p>
     *
     * @param id 评估记录主键
     */
    @Override
    public void reEvaluate(Long id)
    {
        HealthAssessment healthAssessment = getById(id);
        if (healthAssessment == null) {
            throw new BaseException("评估记录不存在");
        }
        String userPrompt = buildUserPrompt(healthAssessment.getIdCard());
        healthAssessment.setEvaluateStatus(STATUS_EVALUATING);
        updateById(healthAssessment);
        aiEvaluateExecutor.submit(() -> doEvaluate(id, userPrompt));
    }

    /**
     * 异步执行 AI 评估核心流程（含 JSON 自愈 + 降级补偿）。
     *
     * @param id         评估记录主键
     * @param userPrompt 用户提示词（含体检内容与提取要求）
     */
    private void doEvaluate(Long id, String userPrompt)
    {
        try {
            // 第一步：调用模型，本地清洗 + 反序列化
            String rawResult = aiModelInvoker.invoke(SYSTEM_SCHEMA_PROMPT, userPrompt);
            HealthReportVo vo = tryParse(rawResult);

            // 第二步：本地解析失败，进行二次纠错调用（让模型自己修复自己的输出）
            if (vo == null) {
                log.warn("[健康评估] 首次解析失败，触发二次纠错调用，评估记录id={}", id);
                String fixPrompt = buildFixPrompt(userPrompt, rawResult);
                String fixedResult = aiModelInvoker.invoke(SYSTEM_SCHEMA_PROMPT, fixPrompt);
                vo = tryParse(fixedResult);
            }

            // 第三步：仍失败，标记失败状态，记录错误信息，支持人工补偿
            if (vo == null) {
                markFailed(id, "AI 返回 JSON 解析失败，已尝试二次纠错仍未成功");
                return;
            }

            // 解析成功，映射并落库（先从库中取回 idCard 以计算年龄/性别等派生字段）
            HealthAssessment dbRecord = getById(id);
            if (dbRecord == null) {
                log.error("[健康评估] 评估记录不存在，评估记录id={}", id);
                return;
            }
            HealthAssessment entity = new HealthAssessment();
            entity.setId(id);
            fillAssessment(entity, vo, dbRecord.getIdCard());
            entity.setEvaluateStatus(STATUS_DONE);
            entity.setEvaluateErrorMsg(null);
            updateById(entity);
            log.info("[健康评估] 评估完成，评估记录id={}", id);
        } catch (Exception e) {
            // 完整捕获异常，避免线程意外销毁；降级为"失败"状态而非抛出
            log.error("[健康评估] 异步评估异常，评估记录id={}", id, e);
            markFailed(id, "AI 评估服务异常：" + e.getMessage());
        }
    }

    /**
     * 尝试清洗并反序列化模型返回内容。
     *
     * @param rawResult 模型原始返回
     * @return 解析成功的 VO；解析失败返回 null
     */
    private HealthReportVo tryParse(String rawResult) {
        if (StringUtils.isEmpty(rawResult)) {
            return null;
        }
        try {
            // 本地"剥壳"：去除 Markdown 代码块、截取首个合法 JSON 对象
            String cleaned = AiJsonContentCleaner.extractJson(rawResult);
            return JSON.parseObject(cleaned, HealthReportVo.class);
        } catch (Exception e) {
            log.warn("[健康评估] JSON 反序列化失败，原文片段：{}", StringUtils.substring(rawResult, 0, 200), e);
            return null;
        }
    }

    /**
     * 标记评估失败（降级补偿）。
     *
     * @param id      评估记录主键
     * @param errMsg  失败原因
     */
    private void markFailed(Long id, String errMsg) {
        try {
            HealthAssessment entity = new HealthAssessment();
            entity.setId(id);
            entity.setEvaluateStatus(STATUS_FAILED);
            entity.setEvaluateErrorMsg(errMsg);
            updateById(entity);
        } catch (Exception e) {
            log.error("[健康评估] 标记评估失败状态异常，评估记录id={}", id, e);
        }
    }

    /**
     * 组装二次纠错提示词：将上次失败原因 + 原始返回 + 原始要求拼给模型，让其修正输出。
     */
    private String buildFixPrompt(String userPrompt, String rawResult) {
        return "你上一次针对以下体检报告返回的内容不是合法的 JSON，无法被程序解析。\n"
                + "请严格根据要求，重新输出一份【纯 JSON】，不要包含任何解释文字、不要使用 Markdown 代码块。\n\n"
                + "=== 上一次的错误返回（仅供参考，勿直接复用） ===\n"
                + StringUtils.substring(rawResult, 0, 2000)
                + "\n\n=== 原始要求 ===\n"
                + userPrompt;
    }

    /**
     * 将解析出的 VO 映射到健康评估实体（不含 id、评估状态字段）。
     *
     * @param healthAssessment 目标实体
     * @param vo               解析结果
     * @param idCard           老人身份证号（用于派生出生日期、年龄、性别）
     */
    private void fillAssessment(HealthAssessment healthAssessment, HealthReportVo vo, String idCard) {
        if (StringUtils.isNotEmpty(idCard)) {
            healthAssessment.setBirthDate(IDCardUtils.getBirthDateByIdCard(idCard));
            healthAssessment.setAge(IDCardUtils.getAgeByIdCard(idCard));
            healthAssessment.setGender(IDCardUtils.getGenderFromIdCard(idCard));
        }

        double score = vo.getHealthAssessment().getHealthIndex();
        healthAssessment.setHealthScore(String.valueOf(score));
        healthAssessment.setRiskLevel(vo.getHealthAssessment().getRiskLevel());
        healthAssessment.setSuggestionForAdmission(score >= 60 ? 0 : 1);
        healthAssessment.setNursingLevelName(getNursingLevelName(score));
        healthAssessment.setAdmissionStatus(1);
        healthAssessment.setTotalCheckDate(vo.getTotalCheckDate());
        healthAssessment.setAssessmentTime(LocalDateTime.now());
        healthAssessment.setReportSummary(vo.getSummarize());
        healthAssessment.setDiseaseRisk(JSON.toJSONString(vo.getRiskDistribution()));
        healthAssessment.setAbnormalAnalysis(JSON.toJSONString(vo.getAbnormalData()));
        healthAssessment.setSystemScore(JSON.toJSONString(vo.getSystemScore()));
    }

    /**
     * 获取护理等级名称
     * @param score 健康评分
     * @return  护理等级名称
     */
    private String getNursingLevelName(double score) {
        if (score >= 90) {
            return "四级护理等级";
        } else if (score >= 80) {
            return "三级护理等级";
        } else if (score >= 70) {
            return "二级护理等级";
        } else if (score >= 60) {
            return "一级护理等级";
        } else {
            return "特级护理等级";
        }
    }

    /**
     * 组装用户提示词（含体检报告内容与提取要求）。
     *
     * @param idCard 身份证号码
     * @return 用户提示词
     */
    private String buildUserPrompt(String idCard) {
        String content = (String) redisTemplate.opsForHash().get(CacheConstants.HEALTH_REPORT, idCard);

        // 判断是否为空
        if (StringUtils.isEmpty(content)) {
            throw new BaseException("文件内容提取失败，请重新上传体检报告");
        }

        // 从redis中删除老人的体检报告
        redisTemplate.opsForHash().delete(CacheConstants.HEALTH_REPORT, idCard);

        return "请以一个专业医生的视角来分析这份体检报告，报告中包含了一些异常数据，我需要您对这些数据进行解读，并给出相应的健康建议。\n" +
                "体检内容如下：\n" +
                content + "    \n" +
                "\n" +
                "要求：\n" +
                "1. 提取体检报告中的“总检日期”；\n" +
                "2. 通过临床医学、疾病风险评估模型和数据智能分析，给该用户的风险等级和健康指数给出结果。风险等级分为：健康、提示、风险、危险、严重危险。健康指数范围为0至100分；\n" +
                "3. 根据用户身体各项指标数据，详细说明该用户各项风险等级的占比是多少，最多保留两位小数。结论格式：该用户健康占比20.00%，提示占比20.00%，风险占比20%，危险占比20%，严重危险占比20%；\n" +
                "4. 对于体检报告中的异常数据，请列出（异常数据的结论、体检项目名称、检查结果、参考值、单位、异常解读、建议）这7字段。解读异常数据，解决这些数据可能代表的健康问题或风险。分析可能的原因，包括但不限于生活习惯、饮食习惯、遗传因素等。基于这些异常数据和可能的原因，请给出具体的健康建议，包括饮食调整、运动建议、生活方式改变以及是否需要进一步检查或治疗等。\n" +
                "结论格式：异常数据的结论：肥胖，体检项目名称：体重指数BMI，检查结果：29.2，参考值>24，单位：-。异常解读：体重超标包括超重与肥胖。体重指数（BMI）=体重（kg）/身⾼（m）的平⽅，BMI≥24为超重，BMI≥28为肥胖；男性腰围≥90cm和⼥性腰围≥85cm为腹型肥胖。体重超标是⼀种由多因素（如遗传、进⻝油脂较多、运动少、疾病等）引起的慢性代谢性疾病，尤其是肥胖，已经被世界卫⽣组织列为导致疾病负担的⼗⼤危险因素之⼀。AI建议：采取综合措施预防和控制体重，积极改变⽣活⽅式，宜低脂、低糖、⾼纤维素膳⻝，多⻝果蔬及菌藻类⻝物，增加有氧运动。若有相关疾病（如⾎脂异常、⾼⾎压、糖尿病等）应积极治疗。\n" +
                "5. 根据这个体检报告的内容，分别给人体的8大系统打分，每项满分为100分，8大系统分别为：呼吸系统、消化系统、内分泌系统、免疫系统、循环系统、泌尿系统、运动系统、感官系统\n" +
                "6. 给体检报告做一个总结，总结格式：体检报告中尿蛋⽩、癌胚抗原、⾎沉、空腹⾎糖、总胆固醇、⽢油三酯、低密度脂蛋⽩胆固醇、⾎清载脂蛋⽩B、动脉硬化指数、⽩细胞、平均红细胞体积、平均⾎红蛋⽩共12项指标提示异常，尿液常规共1项指标处于临界值，⾎脂、⾎液常规、尿液常规、糖类抗原、⾎清酶类等共43项指标提示正常，综合这些临床指标和数据分析：肾脏、肝胆、⼼脑⾎管存在隐患，其中⼼脑⾎管有“⾼危”⻛险；肾脏部位有“中危”⻛险；肝胆部位有“低危”⻛险。\n" +
                "\n" +
                "输出要求：\n" +
                "最后，将以上结果输出为纯JSON格式，不要包含其他的文字说明，也不要出现Markdown语法相关的文字，所有的返回结果都是json，详细格式如下：\n" +
                "\n" +
                "{\n" +
                "  \"totalCheckDate\": \"YYYY-MM-DD\",\n" +
                "  \"healthAssessment\": {\n" +
                "    \"riskLevel\": \"healthy/caution/risk/danger/severeDanger\",\n" +
                "    \"healthIndex\": XX.XX\n" +
                "  },\n" +
                "  \"riskDistribution\": {\n" +
                "    \"healthy\": XX.XX,\n" +
                "    \"caution\": XX.XX,\n" +
                "    \"risk\": XX.XX,\n" +
                "    \"danger\": XX.XX,\n" +
                "    \"severeDanger\": XX.XX\n" +
                "  },\n" +
                "  \"abnormalData\": [\n" +
                "    {\n" +
                "      \"conclusion\": \"异常数据的结论\",\n" +
                "      \"examinationItem\": \"体检项目名称\",\n" +
                "      \"result\": \"检查结果\",\n" +
                "      \"referenceValue\": \"参考值\",\n" +
                "      \"unit\": \"单位\",\n" +
                "      \"interpret\":\"对于异常的结论进一步详细的说明\",\n" +
                "      \"advice\":\"针对于这一项的异常，给出一些健康的建议\"\n" +
                "    }\n" +
                "  ],\n" +
                "  \"systemScore\": {\n" +
                "    \"breathingSystem\": XX,\n" +
                "    \"digestiveSystem\": XX,\n" +
                "    \"endocrineSystem\": XX,\n" +
                "    \"immuneSystem\": XX,\n" +
                "    \"circulatorySystem\": XX,\n" +
                "    \"urinarySystem\": XX,\n" +
                "    \"motionSystem\": XX,\n" +
                "    \"senseSystem\": XX\n" +
                "  },\n" +
                "  \"summarize\": \"体检报告的总结\"\n" +
                "}";
    }

    /**
     * 系统提示词：承载角色设定 + JSON Schema 格式指令（路线 A）。
     *
     * <p>将结构化约束放到 system 层，与业务内容（user）解耦，使模型更稳定地遵循格式要求。</p>
     */
    private static final String SYSTEM_SCHEMA_PROMPT =
            "你是一名专业的体检报告解读医生。你只输出一个合法的 JSON 对象，严格遵守以下 JSON Schema 约束：\n" +
            "{\n" +
            "  \"type\": \"object\",\n" +
            "  \"required\": [\"totalCheckDate\", \"healthAssessment\", \"riskDistribution\", \"abnormalData\", \"systemScore\", \"summarize\"],\n" +
            "  \"properties\": {\n" +
            "    \"totalCheckDate\": {\"type\": \"string\"},\n" +
            "    \"healthAssessment\": {\n" +
            "      \"type\": \"object\",\n" +
            "      \"required\": [\"riskLevel\", \"healthIndex\"],\n" +
            "      \"properties\": {\n" +
            "        \"riskLevel\": {\"type\": \"string\", \"enum\": [\"healthy\", \"caution\", \"risk\", \"danger\", \"severeDanger\"]},\n" +
            "        \"healthIndex\": {\"type\": \"number\"}\n" +
            "      }\n" +
            "    },\n" +
            "    \"riskDistribution\": {\n" +
            "      \"type\": \"object\",\n" +
            "      \"properties\": {\n" +
            "        \"healthy\": {\"type\": \"number\"},\n" +
            "        \"caution\": {\"type\": \"number\"},\n" +
            "        \"risk\": {\"type\": \"number\"},\n" +
            "        \"danger\": {\"type\": \"number\"},\n" +
            "        \"severeDanger\": {\"type\": \"number\"}\n" +
            "      }\n" +
            "    },\n" +
            "    \"abnormalData\": {\"type\": \"array\"},\n" +
            "    \"systemScore\": {\"type\": \"object\"},\n" +
            "    \"summarize\": {\"type\": \"string\"}\n" +
            "  }\n" +
            "}\n" +
            "不要输出任何解释文字、不要使用 Markdown 代码块，只输出 JSON。";

    /**
     * 修改健康评估
     *
     * @param healthAssessment 健康评估
     * @return 结果
     */
    @Override
    public int updateHealthAssessment(HealthAssessment healthAssessment)
    {
        return updateById(healthAssessment) ? 1 : 0;
    }

    /**
     * 批量删除健康评估
     *
     * @param ids 需要删除的健康评估主键集合
     * @return 结果
     */
    @Override
    public int deleteHealthAssessmentByIds(Long[] ids)
    {
        return removeByIds(Arrays.asList(ids)) ? 1 : 0;
    }

    /**
     * 删除健康评估信息
     *
     * @param id 健康评估主键
     * @return 结果
     */
    @Override
    public int deleteHealthAssessmentById(Long id)
    {
        return removeById(id) ? 1 : 0;
    }
}
