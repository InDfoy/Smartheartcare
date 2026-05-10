package com.smarthc.nursing.controller.member;

import com.smarthc.nursing.dto.UserLoginRequestDto;
import com.smarthc.nursing.vo.LoginVo;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.smarthc.common.core.controller.BaseController;
import com.smarthc.common.core.domain.AjaxResult;
import com.smarthc.nursing.service.IFamilyMemberService;

/**
 * 老人家属Controller
 * 
 * @author alexis
 * @date 2025-06-28
 */
@Api("老人家属管理")
@RestController
@RequestMapping("/member/user")
public class FamilyMemberController extends BaseController
{
    @Autowired
    private IFamilyMemberService familyMemberService;

    @PostMapping("/login")
    @ApiOperation("小程序登录")
    public AjaxResult login(@RequestBody UserLoginRequestDto userLoginRequestDto) {
        LoginVo loginVo = familyMemberService.login(userLoginRequestDto);
        return success(loginVo);
    }
}
