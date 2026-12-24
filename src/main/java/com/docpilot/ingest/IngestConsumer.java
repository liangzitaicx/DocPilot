package com.docpilot.ingest;

import com.docpilot.kb.FileStorage;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * 文档摄取消费者，手动确认 RabbitMQ 消息并编排解析、切片、向量化和原子落库，按异常类型分流重试与死信。
 */
@Component
public class IngestConsumer {

    private static final int MAX_RETRIES = 3;

    private static final String SELECT_DOCUMENT_SQL =
            "SELECT title, file_type, file_path, retry_count FROM document WHERE id = ?";

    private final IngestTransactionService ingestTransactionService;
    private final JdbcTemplate jdbcTemplate;
    private final DocumentParser documentParser;
    private final TextChunker textChunker;
    private final EmbeddingClient embeddingClient;
    private final IngestProducer ingestProducer;
    private final FileStorage fileStorage;

    /**
     * 创建文档摄取消费者。
     *
     * @param ingestTransactionService 用于原子更新文档状态和落库切片
     * @param jdbcTemplate 用于读取文档元数据
     * @param documentParser 用于解析 MD、TXT 和 PDF 文本
     * @param textChunker 用于将解析文本切分为带上下文的切片
     * @param embeddingClient 用于批量生成切片向量
     * @param ingestProducer 用于重试时重新投递摄取消息
     * @param fileStorage 可插拔文件存储，用于统一读取本地或 MinIO 中的原始文档流
     */
    public IngestConsumer(IngestTransactionService ingestTransactionService,
                          JdbcTemplate jdbcTemplate,
                          DocumentParser documentParser,
                          TextChunker textChunker,
                          EmbeddingClient embeddingClient,
                          IngestProducer ingestProducer,
                          FileStorage fileStorage) {
        this.ingestTransactionService = ingestTransactionService;
        this.jdbcTemplate = jdbcTemplate;
        this.documentParser = documentParser;
        this.textChunker = textChunker;
        this.embeddingClient = embeddingClient;
        this.ingestProducer = ingestProducer;
        this.fileStorage = fileStorage;
    }

    /**
     * 消费文档摄取消息，完整执行抢占、解析、切片、向量化、落库及手动 ACK；失败时按异常类型重试或进入死信队列。
     *
     * @param message 摄取消息，只包含文档和知识库主键
     * @param channel RabbitMQ 通道，用于手动确认或拒绝消息
     * @param deliveryTag 当前消息的投递标签
     * @throws IOException 手动 ACK/NACK 与 Broker 通信失败时抛出
     */
    @RabbitListener(queues = IngestRabbitConfig.INGEST_QUEUE)
    public void consume(IngestMessage message, Channel channel,
                        @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        Long documentId = message.documentId();
        Long kbId = message.kbId();
        int retryCount = 0;
        Path tempFile = null;
        try {
            if (!ingestTransactionService.tryClaimForParsing(documentId)) {
                // 已被其他消费者抢占、已经 READY 或文档已删除时没有可处理任务，确认旧消息避免反复重投。
                channel.basicAck(deliveryTag, false);
                return;
            }

            DocumentRow document = findDocument(documentId);
            if (document == null) {
                // 文档可能在抢占后、查询前被删除，继续处理没有意义，直接确认消息避免在队列中无限回绕。
                channel.basicAck(deliveryTag, false);
                return;
            }
            retryCount = document.retryCount();

            try {
                // 通过 FileStorage 统一打开本地或 MinIO 对象流，并落成短生命周期临时文件，避免改动只接收 Path 的解析器。
                tempFile = Files.createTempFile("docpilot-ingest-", ".document");
                try (InputStream in = fileStorage.openStream(document.filePath())) {
                    Files.copy(in, tempFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ex) {
                // 存储读取失败交给统一不可重试兜底，确保文档标记 FAILED 并进入死信队列，而不是让消息悬空重投。
                throw new UncheckedIOException("读取文档存储内容失败", ex);
            }
            String rawText = documentParser.parse(tempFile, document.fileType());
            List<TextChunker.ChunkResult> chunks = textChunker.chunk(document.title(), rawText);
            if (chunks == null || chunks.isEmpty()) {
                throw new IllegalArgumentException("切片结果为空");
            }

            ingestTransactionService.markIndexing(documentId);
            List<String> texts = chunks.stream().map(TextChunker.ChunkResult::content).toList();
            // Embedding 是耗时的外部 HTTP 调用，必须在数据库事务之外执行，避免长时间占用数据库连接和行锁。
            List<float[]> vectors = embeddingClient.embedAll(texts);

            // 切片删除、批量写入、文档 READY 和知识库缓存版本递增由该短事务原子提交。
            ingestTransactionService.replaceChunksAndMarkReady(documentId, kbId, chunks, vectors);
            channel.basicAck(deliveryTag, false);
        } catch (RetryableIngestException ex) {
            String errorMsg = errorMessage(ex);
            if (retryCount < MAX_RETRIES) {
                ingestTransactionService.incrementRetryAndResetPending(documentId, errorMsg);
                // 先确认旧消息，防止 Broker 重复投递旧消息；数据库重置为 PENDING 后再发送一条新消息进入下一轮抢占。
                channel.basicAck(deliveryTag, false);
                // 复用生产者的事务后发送语义：当前无事务时立即发送，未来外层包裹事务时则严格等提交后再发送。
                ingestProducer.publishAfterCommit(documentId, kbId);
            } else {
                ingestTransactionService.markFailed(documentId, errorMsg);
                // requeue=false 让达到重试上限的消息进入死信队列，保留现场并避免无限重试阻塞主队列。
                channel.basicNack(deliveryTag, false, false);
            }
        } catch (IOException ex) {
            // 通道确认失败属于 Broker 通信故障，此时不能修改文档状态，直接抛出交由容器处理未确认消息。
            throw ex;
        } catch (Exception ex) {
            // 解析失败、空切片、配置错误等确定性异常直接失败，不消耗重试次数且 requeue=false 进入死信队列。
            ingestTransactionService.markFailed(documentId, errorMessage(ex));
            channel.basicNack(deliveryTag, false, false);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // 临时文件清理失败不覆盖主流程或 ACK/NACK 结果，可由系统临时目录清理策略兜底。
                }
            }
        }
    }

    /**
     * 查询摄取所需的文档元数据快照。
     *
     * @param documentId 文档主键
     * @return 文档元数据，文档不存在时返回 {@code null}
     */
    private DocumentRow findDocument(Long documentId) {
        return jdbcTemplate.query(
                        SELECT_DOCUMENT_SQL,
                        (rs, rowNum) -> new DocumentRow(
                                rs.getString("title"),
                                rs.getString("file_type"),
                                rs.getString("file_path"),
                                rs.getInt("retry_count")),
                        documentId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    /**
     * 提取适合写入数据库的错误信息，异常没有消息时退回异常类名。
     *
     * @param ex 捕获到的异常
     * @return 非空的错误描述
     */
    private static String errorMessage(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    /**
     * 摄取所需的文档元数据快照。
     *
     * @param title 文档标题
     * @param fileType 文件类型
     * @param filePath 相对于存储根目录的文件路径
     * @param retryCount 当前已重试次数
     */
    private record DocumentRow(String title, String fileType, String filePath, int retryCount) {
    }
}
