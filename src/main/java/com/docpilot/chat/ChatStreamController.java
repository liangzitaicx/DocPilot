package com.docpilot.chat;

import com.docpilot.auth.AuthUser;
import com.docpilot.eval.AuditLogService;
import com.docpilot.kb.KnowledgeBaseDtos;
import com.docpilot.kb.KnowledgeBaseService;
import com.docpilot.retrieval.HybridRetrievalService;
import com.docpilot.retrieval.RetrievedChunk;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 流式问答控制器，在独立虚拟线程中编排可见知识库交集、缓存查询、混合检索、短路拒答、LLM 流式生成、引用校验、审计与 SSE 事件推送。
 */
@RestController
@RequestMapping("/api/chat")
public class ChatStreamController {

    private static final long SSE_TIMEOUT_MILLIS = 120_000L;
    private static final int SNIPPET_MAX_LENGTH = 200;

    private final HybridRetrievalService hybridRetrievalService;
    private final LlmStreamClient llmStreamClient;
    private final PromptBuilder promptBuilder;
    private final CitationValidator citationValidator;
    private final KnowledgeBaseService knowledgeBaseService;
    private final ChatCacheService chatCacheService;
    private final AuditLogService auditLogService;
    private final ExecutorService executorService;

    /**
     * 创建流式问答控制器并初始化独立的虚拟线程执行器。
     *
     * @param hybridRetrievalService 用于执行带权限前置过滤的混合检索
     * @param llmStreamClient 用于流式调用大模型
     * @param promptBuilder 用于构造带参考资料的用户提示词
     * @param citationValidator 用于校验回答引用和关键数字
     * @param knowledgeBaseService 用于查询当前用户实际有权访问的知识库
     * @param chatCacheService 用于构建版本化缓存键并读写高置信问答缓存
     * @param auditLogService 用于静默记录问答调用审计日志
     */
    public ChatStreamController(HybridRetrievalService hybridRetrievalService,
                                LlmStreamClient llmStreamClient,
                                PromptBuilder promptBuilder,
                                CitationValidator citationValidator,
                                KnowledgeBaseService knowledgeBaseService,
                                ChatCacheService chatCacheService,
                                AuditLogService auditLogService) {
        this.hybridRetrievalService = hybridRetrievalService;
        this.llmStreamClient = llmStreamClient;
        this.promptBuilder = promptBuilder;
        this.citationValidator = citationValidator;
        this.knowledgeBaseService = knowledgeBaseService;
        this.chatCacheService = chatCacheService;
        this.auditLogService = auditLogService;
        // 每次问答包含检索和外部 LLM 流式 IO，使用独立虚拟线程避免长时间占用 Tomcat 请求线程。
        this.executorService = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 创建 SSE 连接并在虚拟线程中异步执行完整问答链路。
     *
     * @param req 流式问答请求
     * @param user 当前登录用户
     * @return 超时时间为 120 秒的 SSE 发射器
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@Valid @RequestBody ChatDtos.ChatRequest req,
                             @AuthenticationPrincipal AuthUser user) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        String sessionId = req.sessionId() == null || req.sessionId().isBlank()
                ? "s-" + UUID.randomUUID()
                : req.sessionId();
        long startNanos = System.nanoTime();
        // 立即返回 SseEmitter，把检索与第三方流式读取交由虚拟线程执行，避免阻塞 Tomcat 主请求线程。
        executorService.execute(() -> streamAnswer(emitter, req, user, sessionId, startNanos));
        return emitter;
    }

    /**
     * 在异步线程中执行检索、拒答判断、LLM 流式转发、引用校验和最终事件发送。
     *
     * @param emitter SSE 发射器
     * @param req 问答请求
     * @param user 当前登录用户
     * @param sessionId 已确定的会话标识
     * @param startNanos 本次请求开始时的单调时钟纳秒值
     */
    private void streamAnswer(SseEmitter emitter, ChatDtos.ChatRequest req, AuthUser user,
                              String sessionId, long startNanos) {
        try {
            List<KnowledgeBaseDtos.KbResponse> visibleKbs = knowledgeBaseService.listVisible(user);
            Set<Long> visibleKbIds = visibleKbs == null
                    ? Set.of()
                    : visibleKbs.stream()
                            .map(KnowledgeBaseDtos.KbResponse::id)
                            .filter(Objects::nonNull)
                            .collect(Collectors.toSet());
            List<Long> requestedKbIds = req.kbIds() == null ? List.of() : req.kbIds();
            List<Long> allowedKbIds = requestedKbIds.stream()
                    .filter(Objects::nonNull)
                    .filter(visibleKbIds::contains)
                    .distinct()
                    .sorted()
                    .toList();
            Long[] allowedKbIdsArray = allowedKbIds.toArray(Long[]::new);

            // 缓存键必须使用“用户可见知识库 ∩ 请求知识库”的交集，绝不能用原始 req.kbIds()，否则跨部门请求可越权命中他人缓存。
            String cacheKey = chatCacheService.buildCacheKey(req.question(), allowedKbIds);
            Optional<ChatCacheService.CachedAnswer> cachedAnswer = chatCacheService.get(cacheKey);
            if (cachedAnswer != null && cachedAnswer.isPresent()) {
                ChatCacheService.CachedAnswer cached = cachedAnswer.get();
                List<ChatDtos.CitationCard> cachedCitations =
                        cached.citations() == null ? List.of() : cached.citations();
                sendEvent(emitter, "meta", new MetaPayload(sessionId, true, false));
                sendEvent(emitter, "delta", new DeltaPayload(cached.answer()));
                sendEvent(emitter, "citations", cachedCitations);
                int latencyMs = (int) elapsedMillis(startNanos);
                sendEvent(emitter, "done", new DonePayload(latencyMs, 0, List.of(), false));
                // 缓存命中仍需记审计，且知识库数组同样使用权限交集，便于管理员还原本次真实检索范围。
                auditLogService.recordQuietly(
                        sessionId,
                        user.userId(),
                        allowedKbIdsArray,
                        req.question(),
                        cached.answer(),
                        citedChunkIds(cachedCitations),
                        0,
                        false,
                        true,
                        (float) cached.topSimilarity(),
                        latencyMs);
                emitter.complete();
                return;
            }

            HybridRetrievalService.RetrievalResult retrieval =
                    hybridRetrievalService.retrieve(req.question(), allowedKbIds, user);
            List<RetrievedChunk> chunks = retrieval.chunks() == null ? List.of() : retrieval.chunks();

            if (retrieval.shouldRefuse()) {
                // 检索没有足够依据时直接短路拒答，不调用 DeepSeek，避免无依据生成和额外外部请求延迟。
                sendEvent(emitter, "meta", new MetaPayload(sessionId, false, true));
                sendEvent(emitter, "delta", new DeltaPayload(PromptBuilder.REFUSAL_MESSAGE));
                sendEvent(emitter, "citations", List.of());
                int latencyMs = (int) elapsedMillis(startNanos);
                sendEvent(emitter, "done", new DonePayload(latencyMs, 0, List.of(), true));
                // 拒答同样记录完整审计并标记 refused=true，便于管理员统计拒答率与分析召回质量。
                auditLogService.recordQuietly(
                        sessionId,
                        user.userId(),
                        allowedKbIdsArray,
                        req.question(),
                        PromptBuilder.REFUSAL_MESSAGE,
                        new Long[0],
                        0,
                        true,
                        false,
                        (float) retrieval.topSimilarity(),
                        latencyMs);
                emitter.complete();
                return;
            }

            sendEvent(emitter, "meta", new MetaPayload(sessionId, false, false));
            String userPrompt = promptBuilder.buildUserPrompt(req.question(), chunks);
            StringBuilder fullAnswer = new StringBuilder();
            llmStreamClient.streamChat(PromptBuilder.SYSTEM_PROMPT, userPrompt, delta -> {
                fullAnswer.append(delta);
                try {
                    sendEvent(emitter, "delta", new DeltaPayload(delta));
                } catch (IOException ex) {
                    // 客户端提前断开时用非受检异常终止继续读取上游流，外层兜底会安全收尾。
                    throw new UncheckedIOException(ex);
                }
            });

            // 必须等完整回答收集完毕后再做白名单与数字核验，引用卡片和校验结果只在流结束后发送一次。
            CitationValidator.ValidationResult validation =
                    citationValidator.validate(fullAnswer.toString(), chunks);
            List<ChatDtos.CitationCard> citations = buildCitationCards(validation.validIndices(), chunks);
            sendEvent(emitter, "citations", citations);
            int latencyMs = (int) elapsedMillis(startNanos);
            String finalAnswer = validation.cleanedAnswer();
            // 仅匹配开头是否为拒答文案：不能用 contains，否则完整回答末尾附带免责声明时会被误判为拒答并阻止写入缓存。
            boolean llmRefused = isRefusalAnswer(finalAnswer);
            sendEvent(emitter, "done", new DonePayload(
                    latencyMs, validation.invalidRemovedCount(), validation.unverifiedTokens(), llmRefused));
            chatCacheService.putIfEligible(
                    cacheKey,
                    finalAnswer,
                    citations,
                    retrieval.topSimilarity(),
                    llmRefused,
                    validation.invalidRemovedCount(),
                    validation.unverifiedTokens());
            auditLogService.recordQuietly(
                    sessionId,
                    user.userId(),
                    allowedKbIdsArray,
                    req.question(),
                    finalAnswer,
                    citedChunkIds(citations),
                    validation.invalidRemovedCount(),
                    llmRefused,
                    false,
                    (float) retrieval.topSimilarity(),
                    latencyMs);
            emitter.complete();
        } catch (Exception ex) {
            // 统一异步兜底：即使客户端提前断开，尝试发送错误事件或 completeWithError 也不能抛出二次异常。
            sendErrorAndComplete(emitter, ex);
        }
    }

    /**
     * 判断模型回答是否为拒答：仅当去首尾空白后以标准拒答文案开头时才视为拒答。
     *
     * @param answer 模型最终回答文本，可为空
     * @return 为标准拒答时返回 {@code true}，其余情况返回 {@code false}
     */
    static boolean isRefusalAnswer(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        return answer.trim().startsWith(PromptBuilder.REFUSAL_MESSAGE);
    }

    /**
     * 按引用编号白名单组装引用卡片，并将切片正文截取为前 200 字摘要。
     *
     * @param validIndices 校验通过且按首次出现顺序去重的引用编号
     * @param chunks 本次召回的切片列表
     * @return 引用卡片列表
     */
    private static List<ChatDtos.CitationCard> buildCitationCards(List<Integer> validIndices,
                                                                  List<RetrievedChunk> chunks) {
        List<ChatDtos.CitationCard> cards = new ArrayList<>(validIndices.size());
        for (Integer index : validIndices) {
            RetrievedChunk chunk = chunks.get(index - 1);
            String content = chunk.content() == null ? "" : chunk.content();
            // 引用卡片只需展示正文摘要，截取前 200 字避免 SSE 尾部负载过大。
            String snippet = content.length() > SNIPPET_MAX_LENGTH
                    ? content.substring(0, SNIPPET_MAX_LENGTH)
                    : content;
            cards.add(new ChatDtos.CitationCard(
                    index,
                    chunk.chunkId(),
                    chunk.documentId(),
                    chunk.docTitle(),
                    chunk.sectionPath(),
                    snippet,
                    chunk.startLine(),
                    chunk.endLine()));
        }
        return cards;
    }

    /**
     * 提取引用卡片对应的切片主键数组，供审计日志记录实际引用来源。
     *
     * @param citations 引用卡片列表，可为空
     * @return 切片主键数组，无引用时返回空数组
     */
    private static Long[] citedChunkIds(List<ChatDtos.CitationCard> citations) {
        if (citations == null) {
            return new Long[0];
        }
        return citations.stream()
                .map(ChatDtos.CitationCard::chunkId)
                .toArray(Long[]::new);
    }

    /**
     * 向 SSE 连接发送一个具名 JSON 事件。
     *
     * @param emitter SSE 发射器
     * @param eventName 事件名称
     * @param data 事件数据对象
     * @throws IOException 客户端断开或写入响应失败时抛出
     */
    private static void sendEvent(SseEmitter emitter, String eventName, Object data) throws IOException {
        emitter.send(SseEmitter.event()
                .name(eventName)
                .data(data, MediaType.APPLICATION_JSON));
    }

    /**
     * 尝试发送通用错误事件并以原始异常结束 SSE，忽略客户端已断开导致的二次异常。
     *
     * @param emitter SSE 发射器
     * @param ex 导致本次流式问答失败的业务或系统异常
     */
    private static void sendErrorAndComplete(SseEmitter emitter, Exception ex) {
        try {
            sendEvent(emitter, "error", new ErrorPayload("服务暂时不可用，请稍后重试"));
        } catch (IOException | IllegalStateException sendEx) {
            // 客户端可能已断开或响应已提交，忽略错误事件发送失败，避免异步线程抛出二次异常。
        }
        try {
            emitter.completeWithError(ex);
        } catch (IllegalStateException completeEx) {
            // 发射器已经结束或被容器回收时忽略重复收尾。
        }
    }

    /**
     * 计算从请求开始到当前时刻经过的毫秒数。
     *
     * @param startNanos 开始时的单调时钟纳秒值
     * @return 非负的经过毫秒数
     */
    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /**
     * 应用关闭时停止接收新的流式问答任务，允许已开始的请求自然结束。
     */
    @PreDestroy
    public void shutdownExecutor() {
        executorService.shutdown();
    }

    /**
     * SSE meta 事件数据。
     *
     * @param sessionId 会话标识
     * @param cacheHit 是否命中问答缓存
     * @param refused 是否因检索依据不足而直接拒答
     */
    private record MetaPayload(String sessionId, boolean cacheHit, boolean refused) {
    }

    /**
     * SSE delta 事件数据。
     *
     * @param text 本次增量文本
     */
    private record DeltaPayload(String text) {
    }

    /**
     * SSE done 事件数据。
     *
     * @param latencyMs 本次问答耗时（毫秒）
     * @param invalidCitationsRemoved 被移除的非法引用数量
     * @param unverifiedTokens 未在引用原文中核实的关键标识
     * @param refused 最终是否拒答（含检索短路与模型强约束拒答，与审计日志一致）
     */
    private record DonePayload(long latencyMs, int invalidCitationsRemoved, List<String> unverifiedTokens,
                               boolean refused) {
    }

    /**
     * SSE error 事件数据。
     *
     * @param message 对外展示的通用错误提示
     */
    private record ErrorPayload(String message) {
    }
}
