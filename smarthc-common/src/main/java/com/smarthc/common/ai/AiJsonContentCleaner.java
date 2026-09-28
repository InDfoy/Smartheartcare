package com.smarthc.common.ai;

/**
 * AI 返回 JSON 内容的清洗工具
 *
 * <p>大模型返回的 JSON 常带有 Markdown 代码块包裹（{@code ```json ... ```}）、
 * 前后多余文字等杂质，直接反序列化会失败。这里提供本地"剥壳"预处理，
 * 在不额外调用模型的前提下修复大部分格式问题。</p>
 *
 * @author alexis
 */
public class AiJsonContentCleaner {

    private AiJsonContentCleaner() {
    }

    /**
     * 清洗模型返回内容，提取首个合法 JSON 对象。
     *
     * @param raw 模型原始返回文本
     * @return 清洗后的 JSON 文本；若无法定位 JSON 对象则返回去除空白后的原文
     */
    public static String extractJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return raw;
        }
        String content = raw.trim();

        // 去掉 Markdown 代码块标记
        content = stripMarkdownFence(content);

        // 定位第一个 '{' 与最后一个 '}' 之间的内容
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return content.substring(start, end + 1);
        }
        return content;
    }

    /**
     * 去除 Markdown 代码块包裹（```json / ``` 等）。
     */
    private static String stripMarkdownFence(String content) {
        String result = content;
        // 去除开头的 ```json / ``` 等标记（含可能的语言标识）
        result = result.replaceFirst("^```[a-zA-Z]*\\s*", "");
        // 去除结尾的 ```
        result = result.replaceFirst("\\s*```$", "");
        return result.trim();
    }
}
