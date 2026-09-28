package com.smarthc.common.ai;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.ResponseFormatJsonObject;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.time.Duration;

/**
 * AI 大模型调用器（百度千帆）
 *
 * <p>设计说明：</p>
 * <ol>
 *     <li><b>客户端单例复用</b>：{@link OpenAIClient} 底层基于 OkHttp 连接池，若每次调用都 new 一个实例，
 *     会导致连接无法复用、对象创建开销放大。这里在 {@link #init()} 中初始化一次并作为单例使用。</li>
 *     <li><b>超时控制</b>：通过 {@link OpenAIOkHttpClient.Builder#timeout(Duration)} 设置整体请求超时，
 *     避免大模型响应慢时请求无限等待、拖垮调用线程。</li>
 *     <li><b>结构化输出（路线 A + C）</b>：system prompt 中追加 JSON Schema 格式指令（路线 A），
 *     同时通过 {@code responseFormat} 指定 JSON Object 模式（路线 C），双保险约束模型返回合法 JSON。</li>
 * </ol>
 *
 * @author alexis
 */
@Component
@Slf4j
public class AIModelInvoker {

    /** 请求整体超时时间（连接 + 读取） */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

    /** SDK 内置的 HTTP 层重试次数（连接失败等瞬时错误） */
    private static final int SDK_MAX_RETRIES = 2;

    @Autowired
    private BaiduAIProperties baiduAIProperties;

    /** 单例客户端，复用 OkHttp 连接池 */
    private OpenAIClient client;

    /**
     * 初始化单例客户端并配置超时。
     */
    @PostConstruct
    public void init() {
        this.client = OpenAIOkHttpClient.builder()
                .apiKey(baiduAIProperties.getApiKey())
                .baseUrl(baiduAIProperties.getBaseUrl())
                .timeout(REQUEST_TIMEOUT)
                .maxRetries(SDK_MAX_RETRIES)
                .build();
    }

    /**
     * 调用百度千帆大模型（单次，无业务重试）。
     *
     * @param systemPrompt 系统提示词（含 JSON Schema 格式指令）
     * @param userPrompt   用户提示词（含体检报告内容与要求）
     * @return 模型返回的纯文本内容
     */
    public String invoke(String systemPrompt, String userPrompt) {
        ChatCompletionCreateParams.Builder builder = ChatCompletionCreateParams.builder()
                .model(baiduAIProperties.getModel())
                // 路线 C：Strict Mode 基础，强制模型输出合法 JSON 对象
                .responseFormat(ChatCompletionCreateParams.ResponseFormat.ofJsonObject(
                        ResponseFormatJsonObject.builder().build()));
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            builder.addSystemMessage(systemPrompt);
        }
        builder.addUserMessage(userPrompt);

        ChatCompletion chatCompletion = client.chat().completions().create(builder.build());
        return chatCompletion.choices().get(0).message().content().orElseGet(() -> "");
    }

    /**
     * 兼容旧调用方式（单参数 prompt），用于需要显式拆分 system/user 消息的调用方。
     *
     * @param prompt 完整提示词
     * @return 模型返回的纯文本内容
     * @deprecated 建议使用 {@link #invoke(String, String)} 以支持 system prompt 约束
     */
    @Deprecated
    public String qianfanInvoker(String prompt) {
        return invoke(null, prompt);
    }
}
