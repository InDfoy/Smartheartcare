package com.smarthc.nursing.controller;

import java.util.List;
import javax.servlet.http.HttpServletResponse;

import com.smarthc.common.constant.CacheConstants;
import com.smarthc.common.core.domain.R;
import com.smarthc.common.utils.PDFUtil;
import com.smarthc.common.utils.file.FileUtils;
import com.smarthc.oss.AliyunOSSOperator;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.smarthc.common.annotation.Log;
import com.smarthc.common.core.controller.BaseController;
import com.smarthc.common.core.domain.AjaxResult;
import com.smarthc.common.enums.BusinessType;
import com.smarthc.nursing.domain.HealthAssessment;
import com.smarthc.nursing.service.IHealthAssessmentService;
import com.smarthc.common.utils.poi.ExcelUtil;
import com.smarthc.common.core.page.TableDataInfo;
import org.springframework.web.multipart.MultipartFile;

/**
 * 健康评估Controller
 * 
 * @author alexis
 * @date 2025-06-22
 */
@Api("健康评估管理")
@RestController
@RequestMapping("/nursing/healthAssessment")
public class HealthAssessmentController extends BaseController
{
    /** 体检报告文本缓存过期时间（分钟），够用户走完录入评估流程即可 */
    private static final long REPORT_CACHE_TTL = 30L;

    @Autowired
    private IHealthAssessmentService healthAssessmentService;

    @Autowired
    private AliyunOSSOperator aliyunOSSOperator;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    /**
     * 查询健康评估列表
     */
    @ApiOperation("查询健康评估列表")
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:list')")
    @GetMapping("/list")
    public TableDataInfo<List<HealthAssessment>> list(@ApiParam("查询条件对象") HealthAssessment healthAssessment)
    {
        startPage();
        List<HealthAssessment> list = healthAssessmentService.selectHealthAssessmentList(healthAssessment);
        return getDataTable(list);
    }

    /**
     * 导出健康评估列表
     */
    @ApiOperation("导出健康评估列表")
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:export')")
    @Log(title = "健康评估", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(@ApiParam("导出的查询条件") HttpServletResponse response, HealthAssessment healthAssessment)
    {
        List<HealthAssessment> list = healthAssessmentService.selectHealthAssessmentList(healthAssessment);
        ExcelUtil<HealthAssessment> util = new ExcelUtil<HealthAssessment>(HealthAssessment.class);
        util.exportExcel(response, list, "健康评估数据");
    }

    /**
     * 获取健康评估详细信息
     */
    @ApiOperation("获取健康评估详细信息")
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:query')")
    @GetMapping(value = "/{id}")
    public R<HealthAssessment> getInfo(@PathVariable("id") @ApiParam("健康评估ID") Long id)
    {
        return R.ok(healthAssessmentService.selectHealthAssessmentById(id));
    }

    /**
     * 新增健康评估
     */
    @ApiOperation("新增健康评估")
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:add')")
    @Log(title = "健康评估", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@RequestBody @ApiParam("新增的健康评估对象") HealthAssessment healthAssessment)
    {
        Long id = healthAssessmentService.insertHealthAssessment(healthAssessment);
        return success(id);
    }

    /**
     * 修改健康评估
     */
    @ApiOperation("修改健康评估")
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:edit')")
    @Log(title = "健康评估", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(@RequestBody @ApiParam("修改的健康评估对象") HealthAssessment healthAssessment)
    {
        return toAjax(healthAssessmentService.updateHealthAssessment(healthAssessment));
    }

    /**
     * 删除健康评估
     */
    @ApiOperation("删除健康评估")
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:remove')")
    @Log(title = "健康评估", businessType = BusinessType.DELETE)
	@DeleteMapping("/{ids}")
    public AjaxResult remove(@PathVariable @ApiParam("要删除的健康评估ID") Long[] ids)
    {
        return toAjax(healthAssessmentService.deleteHealthAssessmentByIds(ids));
    }

    /**
     * 上传体检报告
     */
    @PostMapping("/upload")
    public AjaxResult uploadFile(String idCardNo, MultipartFile file) throws Exception
    {
        try
        {
            String url = aliyunOSSOperator.upload(file.getBytes(), file.getOriginalFilename());
//            String url = serverConfig.getUrl() + fileName;
            AjaxResult ajax = AjaxResult.success();
            ajax.put("url", url);
            ajax.put("fileName", url);
            ajax.put("newFileName", FileUtils.getName(url));
            ajax.put("originalFilename", file.getOriginalFilename());

            // 将体检报告的内容存储到redis，并设置过期时间，避免长期不上报的脏数据滞留内存
            String content = PDFUtil.pdfToString(file.getInputStream());
            redisTemplate.opsForHash().put(CacheConstants.HEALTH_REPORT, idCardNo, content);
            redisTemplate.expire(CacheConstants.HEALTH_REPORT, REPORT_CACHE_TTL, java.util.concurrent.TimeUnit.MINUTES);

            return ajax;
        }
        catch (Exception e)
        {
            return AjaxResult.error(e.getMessage());
        }
    }

    /**
     * 重新评估（人工补偿入口）
     */
    @ApiOperation("重新评估")
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:add')")
    @PostMapping("/reEvaluate/{id}")
    public AjaxResult reEvaluate(@PathVariable("id") Long id)
    {
        healthAssessmentService.reEvaluate(id);
        return success();
    }
}
