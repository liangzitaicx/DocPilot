package com.docpilot.ingest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Embedding 服务客户端，通过 OpenAI 兼容接口分批获取文本向量，并负责顺序还原、维度校验和异常分流。
 */
@Component
public class EmbeddingClient {

    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final int READ_TIMEOUT_MILLIS = 30_000;

    private final RestClient restClient;
    private final String apiKey;
    private final String model;
    private final int dimensions;
    private final int batchSize;

    /**
     * 创建 Embedding 客户端并初始化带超时限制的 HTTP 调用器。
     *
     * @param baseUrl Embedding 服务基础地址
     * @param apiKey 服务访问密钥，可为空以延迟到实际调用时报告配置错误
     * @param model 向量模型名称
     * @param dimensions 期望返回的向量维度
     * @param batchSize 单次请求允许包含的最大文本数量
     * @throws IllegalArgumentException dimensions 或 batchSize 非正数时抛出
     */
    public EmbeddingClient(
            @Value("${docpilot.embedding.base-url:https://api.siliconflow.cn/v1}") String baseUrl,
            @Value("${docpilot.embedding.api-key:}") String apiKey,
            @Value("${docpilot.embedding.model:BAAI/bge-m3}") String model,
            @Value("${docpilot.embedding.dimensions:1024}") int dimensions,
            @Value("${docpilot.embedding.batch-size:16}") int batchSize) {
        if (dimensions <= 0) {
            throw new IllegalArgumentException("docpilot.embedding.dimensions 必须大于 0");
        }
        if (batchSize <= 0) {
            // batchSize 同时是分批循环的步长，必须为正数，避免调用陷入死循环。
            throw new IllegalArgumentException("docpilot.embedding.batch-size 必须大于 0");
        }

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        // 显式限制建连和读取耗时，防止外部 Embedding 服务无响应时长时间占用 MQ 消费线程。
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        requestFactory.setReadTimeout(READ_TIMEOUT_MILLIS);
        String normalizedBaseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.restClient = RestClient.builder()
                .baseUrl(normalizedBaseUrl)
                .requestFactory(requestFactory)
                .build();
        this.apiKey = apiKey;
        this.model = model;
        this.dimensions = dimensions;
        this.batchSize = batchSize;
    }

    /**
     * 批量获取文本向量，返回结果与输入文本严格等长且顺序一致。
     *
     * @param texts 待向量化的文本列表
     * @return 与输入顺序对应的向量列表，输入为空时返回空列表
     * @throws IllegalStateException API 密钥未配置、响应结构或维度非法，或其他不可重试的请求错误时抛出
     * @throws RetryableIngestException HTTP 429、5xx 或网络超时等临时故障时抛出
     */
    public List<float[]> embedAll(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        if (apiKey == null || apiKey.isBlank()) {
            // 未配置密钥属于部署配置错误，重试不会恢复且会放大无效请求，因此快速抛出不可重试异常。
            throw new IllegalStateException("未配置 docpilot.embedding.api-key");
        }

        List<float[]> allVectors = new ArrayList<>(texts.size());
        // 按 batch-size 分批，限制单次请求体与响应大小，避免触发服务端批量上限或造成过高内存峰值。
        for (int start = 0; start < texts.size(); start += batchSize) {
            int end = Math.min(texts.size(), start + batchSize);
            allVectors.addAll(requestBatch(texts.subList(start, end)));
        }
        return allVectors;
    }

    /**
     * 获取单条文本的向量，复用批量接口以保持一致的请求与校验逻辑。
     *
     * @param text 待向量化的文本
     * @return 文本对应的向量数组
     * @throws IllegalStateException API 密钥未配置、响应结构或维度非法，或其他不可重试的请求错误时抛出
     * @throws RetryableIngestException HTTP 429、5xx 或网络超时等临时故障时抛出
     */
    public float[] embedOne(String text) {
        return embedAll(List.of(text)).getFirst();
    }

    /**
     * 请求单个批次的文本向量，并按服务端返回的 index 还原输入顺序后校验维度与完整性。
     *
     * @param batch 当前批次的输入文本
     * @return 与当前批次顺序一致的向量列表
     */
    private List<float[]> requestBatch(List<String> batch) {
        EmbeddingResponse response;
        try {
            response = restClient.post()
                    .uri("/embeddings")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .body(new EmbeddingRequest(model, batch))
                    .retrieve()
                    .body(EmbeddingResponse.class);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            // 429 与 5xx 多由限流或服务端瞬时故障引起，包装成可重试异常交给消费者退避重放。
            if (status == 429 || status >= 500) {
                throw new RetryableIngestException("Embedding API 暂时不可用，HTTP " + status, ex);
            }
            // 401 密钥错误、400 请求非法等其余 4xx 属于确定性错误，直接抛出以避免无意义重试。
            throw new IllegalStateException("Embedding API 请求被拒绝，HTTP " + status, ex);
        } catch (ResourceAccessException ex) {
            // 连接或读取超时、网络抖动未获得有效业务响应，属于可恢复的传输故障，交由消费者重试。
            throw new RetryableIngestException("调用 Embedding API 网络异常或超时", ex);
        } catch (RestClientException ex) {
            // 2xx 响应解析失败等客户端侧异常重试也无法修正，保留为不可重试错误。
            throw new IllegalStateException("解析 Embedding API 响应失败", ex);
        }

        if (response == null || response.data() == null) {
            throw new IllegalStateException("Embedding API 返回数据为空");
        }

        int batchLength = batch.size();
        float[][] ordered = new float[batchLength][];
        boolean[] seen = new boolean[batchLength];
        for (EmbeddingData item : response.data()) {
            if (item == null) {
                throw new IllegalStateException("Embedding API 返回数据包含空元素");
            }
            int index = item.index();
            // 按响应 index 回填到输入槽位，不能按数组遍历顺序追加，防止服务端乱序返回导致文本与向量错位。
            if (index < 0 || index >= batchLength) {
                throw new IllegalStateException("Embedding API 返回的 index 超出当前批次范围: " + index);
            }
            if (seen[index]) {
                throw new IllegalStateException("Embedding API 返回重复的 index: " + index);
            }
            float[] vector = item.embedding();
            // 入库前校验维度，避免维度不符的向量直到写入 pgvector 时才失败或污染后续索引。
            if (vector == null || vector.length != dimensions) {
                throw new IllegalStateException("Embedding 向量维度不匹配，期望 " + dimensions
                        + "，实际 " + (vector == null ? 0 : vector.length));
            }
            ordered[index] = vector;
            seen[index] = true;
        }

        for (int i = 0; i < seen.length; i++) {
            if (!seen[i]) {
                throw new IllegalStateException("Embedding API 返回数量与输入不一致，缺少 index: " + i);
            }
        }
        return Arrays.asList(ordered);
    }

    /**
     * OpenAI 兼容的 Embedding 请求体。
     *
     * @param model 模型名称
     * @param input 当前批次的输入文本
     */
    private record EmbeddingRequest(String model, List<String> input) {
    }

    /**
     * OpenAI 兼容的 Embedding 响应体，忽略对象类型、用量等不参与向量还原的扩展字段。
     *
     * @param data 向量数据列表
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EmbeddingResponse(List<EmbeddingData> data) {
    }

    /**
     * 单条向量数据。
     *
     * @param embedding 向量值数组
     * @param index 该向量在本次输入批次中的下标
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EmbeddingData(float[] embedding, int index) {
    }
}
