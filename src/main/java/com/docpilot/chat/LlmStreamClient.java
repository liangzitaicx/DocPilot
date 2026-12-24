package com.docpilot.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/**
 * 大模型流式聊天客户端，使用 JDK 原生 HttpClient 调用 OpenAI 兼容接口并逐行解析 SSE 文本增量。
 */
@Component
public class LlmStreamClient {

    private static final String DATA_PREFIX = "data:";
    private static final String DONE_MARKER = "[DONE]";

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String endpoint;
    private final String apiKey;
    private final String model;
    private final double temperature;
    private final long timeoutSeconds;

    /**
     * 创建大模型流式客户端。
     *
     * @param baseUrl 大模型服务基础地址
     * @param apiKey 大模型服务访问密钥，可为空以延迟到实际调用时报告配置错误
     * @param model 对话模型名称
     * @param temperature 生成温度，低温度有利于减少自由发挥
     * @param timeoutSeconds 建立连接和等待响应的超时时间（秒）
     */
    public LlmStreamClient(
            @Value("${docpilot.llm.base-url:https://api.deepseek.com}") String baseUrl,
            @Value("${docpilot.llm.api-key:}") String apiKey,
            @Value("${docpilot.llm.model:deepseek-chat}") String model,
            @Value("${docpilot.llm.temperature:0.1}") double temperature,
            @Value("${docpilot.llm.timeout-seconds:60}") long timeoutSeconds) {
        String normalizedBaseUrl = baseUrl == null ? "" : baseUrl;
        while (normalizedBaseUrl.endsWith("/")) {
            normalizedBaseUrl = normalizedBaseUrl.substring(0, normalizedBaseUrl.length() - 1);
        }
        this.endpoint = normalizedBaseUrl + "/chat/completions";
        this.apiKey = apiKey;
        this.model = model;
        this.temperature = temperature;
        this.timeoutSeconds = timeoutSeconds;
        this.objectMapper = new ObjectMapper();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
    }

    /**
     * 以流式方式请求大模型回答，并在收到每个非空文本增量时回调。
     *
     * @param systemPrompt 系统提示词
     * @param userPrompt 包含参考资料和用户问题的用户提示词
     * @param onDelta 文本增量回调
     * @throws IllegalStateException API 密钥未配置、HTTP 状态非 2xx、网络请求失败或响应解析失败时抛出
     */
    public void streamChat(String systemPrompt, String userPrompt, Consumer<String> onDelta) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("未配置 docpilot.llm.api-key");
        }

        String requestJson = buildRequestBody(systemPrompt, userPrompt);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                .build();

        HttpResponse<InputStream> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用 LLM 流式接口被中断", ex);
        } catch (IOException ex) {
            // 不把请求头或 API Key 拼进异常文案，只保留底层原因供服务端日志排查。
            throw new IllegalStateException("调用 LLM 流式接口失败", ex);
        }

        int statusCode = response.statusCode();
        if (statusCode < 200 || statusCode >= 300) {
            try (InputStream errorBody = response.body()) {
                // 主动关闭非 2xx 响应体释放连接；异常只携带状态码，避免泄露密钥或服务端原始响应。
            } catch (IOException ignored) {
                // 关闭错误响应失败不改变“请求失败”的主结论。
            }
            throw new IllegalStateException("LLM API 请求失败，HTTP " + statusCode);
        }

        try (InputStream body = response.body();
             BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // 只处理 OpenAI 兼容 SSE 的 data 行，忽略 event 行、注释心跳和空行分隔符。
                if (!line.startsWith(DATA_PREFIX)) {
                    continue;
                }
                String data = line.substring(DATA_PREFIX.length()).trim();
                if (data.isEmpty()) {
                    continue;
                }
                if (DONE_MARKER.equals(data)) {
                    // 收到 [DONE] 后立即结束读取，不能把结束标记交给 JSON 解析器。
                    break;
                }

                JsonNode contentNode;
                try {
                    JsonNode root = objectMapper.readTree(data);
                    contentNode = root == null
                            ? null
                            : root.path("choices").path(0).path("delta").path("content");
                } catch (JsonProcessingException ex) {
                    throw new IllegalStateException("解析 LLM 流式响应失败", ex);
                }
                // delta.content 在仅含 role 或 finish_reason 的块中可能缺失或为 null，仅在非空文本时回调上游。
                if (contentNode != null && contentNode.isTextual()) {
                    String text = contentNode.asText();
                    if (!text.isEmpty()) {
                        onDelta.accept(text);
                    }
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("读取 LLM 流式响应失败", ex);
        }
    }

    /**
     * 构造 OpenAI 兼容的流式聊天请求体。
     *
     * @param systemPrompt 系统提示词
     * @param userPrompt 用户提示词
     * @return JSON 请求体字符串
     */
    private String buildRequestBody(String systemPrompt, String userPrompt) {
        LlmRequest request = new LlmRequest(
                model,
                temperature,
                true,
                List.of(
                        new LlmMessage("system", systemPrompt),
                        new LlmMessage("user", userPrompt)));
        try {
            return objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("构建 LLM 请求体失败", ex);
        }
    }

    /**
     * OpenAI 兼容的聊天消息。
     *
     * @param role 消息角色
     * @param content 消息文本
     */
    private record LlmMessage(String role, String content) {
    }

    /**
     * OpenAI 兼容的流式聊天请求体。
     *
     * @param model 模型名称
     * @param temperature 生成温度
     * @param stream 是否启用流式响应
     * @param messages 按角色排列的对话消息
     */
    private record LlmRequest(String model, double temperature, boolean stream, List<LlmMessage> messages) {
    }
}
