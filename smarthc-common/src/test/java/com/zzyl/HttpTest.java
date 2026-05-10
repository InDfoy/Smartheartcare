package com.smarthc;

import cn.hutool.http.HttpResponse;
import cn.hutool.http.HttpUtil;
import cn.hutool.http.Method;
import cn.hutool.json.JSONUtil;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class HttpTest {
    @Test
    public void testGet() {
        String result = HttpUtil.get("https://www.baidu.com");
        System.out.println(result);
    }

    @Test
    public void testGetByParam() {
        Map<String, Object> paramsMap = new HashMap<>();
        paramsMap.put("pageNum", 1);
        paramsMap.put("pageSize", 5);
        String result = HttpUtil.get("http://localhost:8080/nursing/project/list", paramsMap);
        System.out.println(result);
    }

    @Test
    public void testCreateGetRequest() {
        Map<String, Object> paramsMap = new HashMap<>();
        paramsMap.put("pageNum", 1);
        paramsMap.put("pageSize", 5);
        HttpResponse response = HttpUtil.createRequest(Method.GET, "http://localhost:8080/nursing/project/list")
                .form(paramsMap)
                .header("authorization", "Bearer eyJhbGciOiJIUzUxMiJ9.eyJzdWIiOiJhZG1pbiIsImxvZ2luX3VzZXJfa2V5IjoiZTJhYmZmMzItMThlOC00YTg0LTg1YTMtMjk4MzJhMDA3MzY0In0.NTCqM1YnTuHf_TpSTHSr-rHzlWoLEwb3qqiV-cuiFGVze3XEiBSKCWW8sukbiIs8PHa_VZMOjnm5JrS9KH7QUA")
                .execute();
        if (response.isOk()) {
            System.out.println(response.body());
        }
    }

    @Test
    public void testPost() {
        HashMap<String, Object> paramMap = new HashMap<>();
        paramMap.put("name", "护理项目测试");
        paramMap.put("orderNo", 1);
        paramMap.put("unit", "次");
        paramMap.put("price", 10.00);
        paramMap.put("image", "https://yjy-slwl-oss.oss-cn-hangzhou.aliyuncs.com/ae7cf766-fb7b-49ff-a73c-c86c25f280e1.png");
        paramMap.put("nursingRequirement", "无特殊要求");
        paramMap.put("status", 1);
        String result = HttpUtil.post("http://localhost:8080/nursing/project", JSONUtil.toJsonStr(paramMap));
        System.out.println(result);
    }

    @Test
    public void testCreatePost() {
        HashMap<String, Object> paramMap = new HashMap<>();
        paramMap.put("name", "护理项目测试");
        paramMap.put("orderNo", 1);
        paramMap.put("unit", "次");
        paramMap.put("price", 10.00);
        paramMap.put("image", "https://yjy-slwl-oss.oss-cn-hangzhou.aliyuncs.com/ae7cf766-fb7b-49ff-a73c-c86c25f280e1.png");
        paramMap.put("nursingRequirement", "无特殊要求");
        paramMap.put("status", 1);
        HttpResponse response = HttpUtil.createPost("http://localhost:8080/nursing/project")
                .body(JSONUtil.toJsonStr(paramMap))
                .header("authorization", "Bearer eyJhbGciOiJIUzUxMiJ9.eyJzdWIiOiJhZG1pbiIsImxvZ2luX3VzZXJfa2V5IjoiZTJhYmZmMzItMThlOC00YTg0LTg1YTMtMjk4MzJhMDA3MzY0In0.NTCqM1YnTuHf_TpSTHSr-rHzlWoLEwb3qqiV-cuiFGVze3XEiBSKCWW8sukbiIs8PHa_VZMOjnm5JrS9KH7QUA")
                .execute();
        if (response.isOk()) {
            System.out.println(response.body());
        }
    }
}
