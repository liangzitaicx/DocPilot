package com.docpilot.kb;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.messages.Item;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/**
 * MinIO 对象存储实现，以单趟流式计算 SHA-256 并上传对象，同时提供受控读取与按知识库前缀清理能力。
 */
@Component
@ConditionalOnProperty(name = "docpilot.storage.type", havingValue = "minio", matchIfMissing = true)
public class MinioFileStorage implements FileStorage {

    private static final Logger log = LoggerFactory.getLogger(MinioFileStorage.class);
    private static final int BUFFER_SIZE = 8 * 1024;
    private static final String TEMP_FILE_PREFIX = "docpilot-minio-";

    private final MinioClient minioClient;
    private final String bucket;
    private volatile boolean bucketReady;

    /**
     * 创建 MinIO 存储实现并构建客户端，凭据缺失时在启用 minio 模式后快速失败。
     *
     * @param endpoint MinIO 服务地址
     * @param accessKey MinIO Access Key
     * @param secretKey MinIO Secret Key
     * @param bucket 存储桶名称
     * @throws IllegalStateException 配置为空或客户端参数非法时抛出
     */
    @Autowired
    public MinioFileStorage(
            @Value("${docpilot.storage.minio.endpoint:http://localhost:9000}") String endpoint,
            @Value("${docpilot.storage.minio.access-key:}") String accessKey,
            @Value("${docpilot.storage.minio.secret-key:}") String secretKey,
            @Value("${docpilot.storage.minio.bucket:docpilot}") String bucket) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalStateException("启用 MinIO 存储时必须配置 docpilot.storage.minio.endpoint");
        }
        if (accessKey == null || accessKey.isBlank() || secretKey == null || secretKey.isBlank()) {
            // 生产配置不内置默认凭据；只有真正激活 minio 实现时才要求注入，local 模式不会触发此校验。
            throw new IllegalStateException("启用 MinIO 存储时必须配置 DOCPILOT_MINIO_ACCESS_KEY 与 DOCPILOT_MINIO_SECRET_KEY");
        }
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalStateException("启用 MinIO 存储时必须配置 docpilot.storage.minio.bucket");
        }
        try {
            this.minioClient = MinioClient.builder()
                    .endpoint(endpoint)
                    .credentials(accessKey, secretKey)
                    .build();
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("MinIO 客户端配置非法", ex);
        }
        this.bucket = bucket;
    }

    /**
     * 使用已构建的 MinioClient 创建存储实现，供单元测试注入 Mock 客户端。
     *
     * @param minioClient MinIO 客户端
     * @param bucket 存储桶名称
     */
    MinioFileStorage(MinioClient minioClient, String bucket) {
        if (minioClient == null) {
            throw new IllegalArgumentException("MinioClient 不能为空");
        }
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("MinIO Bucket 不能为空");
        }
        this.minioClient = minioClient;
        this.bucket = bucket;
    }

    /**
     * 将输入流先流式写入临时文件并同步计算 SHA-256 与字节数，再上传到 MinIO 的 {@code <kbId>/<uuid>.<ext>} 对象。
     *
     * @param in 待保存文件的输入流，由本方法负责关闭
     * @param kbId 所属知识库主键
     * @param extension 文件扩展名，只允许字母或数字
     * @return 包含相对对象 Key、SHA-256 摘要和字节数的存储结果
     * @throws IOException 创建临时文件、读取输入流或上传对象失败时抛出
     */
    @Override
    public FileStorage.StoredFile saveAndHash(InputStream in, Long kbId, String extension) throws IOException {
        if (kbId == null) {
            throw new IllegalArgumentException("知识库主键不能为空");
        }
        if (extension == null || !extension.matches("[a-zA-Z0-9]+")) {
            throw new IllegalArgumentException("文件扩展名不合法");
        }

        // 首次真实写入前幂等检查 Bucket；只有确认桶可用后才读取输入流，避免无效外部配置消耗上传流。
        ensureBucketExists();
        String objectKey = kbId + "/" + UUID.randomUUID() + "." + extension;
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is not available", ex);
        }

        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(TEMP_FILE_PREFIX, ".upload");
            long size = 0;
            try (DigestInputStream digestIn = new DigestInputStream(in, digest);
                 OutputStream out = Files.newOutputStream(tempFile)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                // putObject 需要可读取的对象长度；先单趟写入临时文件并同步更新摘要，避免读取两次输入流或整文件载入内存。
                while ((read = digestIn.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    size += read;
                }
            }

            String sha256Hex = HexFormat.of().formatHex(digest.digest());
            try (InputStream uploadStream = Files.newInputStream(tempFile)) {
                minioClient.putObject(PutObjectArgs.builder()
                        .bucket(bucket)
                        .object(objectKey)
                        .stream(uploadStream, size, -1)
                        .contentType(contentTypeForExtension(extension))
                        .build());
            } catch (Exception ex) {
                throw new IOException("上传对象到 MinIO 失败: " + objectKey, ex);
            }
            return new FileStorage.StoredFile(objectKey, sha256Hex, size);
        } finally {
            // 临时文件只用于计算长度并满足 MinIO 上传 SDK；无论上传成功与否都必须删除，防止磁盘残留副本。
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException cleanupEx) {
                    log.warn("删除 MinIO 上传临时文件失败: {}", tempFile, cleanupEx);
                }
            }
        }
    }

    /**
     * 按相对对象 Key 打开 MinIO 读取流，调用方负责关闭。
     *
     * @param storedKey MinIO 对象 Key
     * @return 对象输入流
     * @throws IOException 读取对象失败时抛出
     * @throws IllegalArgumentException Key 为空或包含非法路径片段时抛出
     */
    @Override
    public InputStream openStream(String storedKey) throws IOException {
        validateStoredKey(storedKey);
        try {
            GetObjectResponse response = minioClient.getObject(
                    GetObjectArgs.builder().bucket(bucket).object(storedKey).build());
            if (response == null) {
                throw new IOException("读取 MinIO 对象返回空流: " + storedKey);
            }
            return response;
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException("读取 MinIO 对象失败: " + storedKey, ex);
        }
    }

    /**
     * 按 UTF-8 读取完整 MinIO 对象文本，并通过 try-with-resources 自动关闭底层流。
     *
     * @param storedKey MinIO 对象 Key
     * @return 文本内容
     * @throws IOException 读取对象失败时抛出
     */
    @Override
    public String readUtf8(String storedKey) throws IOException {
        try (InputStream in = openStream(storedKey)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * 删除单个 MinIO 对象，Key 非法或删除失败时仅记录告警日志。
     *
     * @param storedKey MinIO 对象 Key
     */
    @Override
    public void deleteQuietly(String storedKey) {
        try {
            validateStoredKey(storedKey);
            minioClient.removeObject(
                    RemoveObjectArgs.builder().bucket(bucket).object(storedKey).build());
        } catch (Exception ex) {
            // 清理属于事务提交后的尽力而为操作，失败不回滚数据库，仅记录告警供后续巡检处理。
            log.warn("删除 MinIO 对象失败，已忽略: bucket={}, key={}", bucket, storedKey, ex);
        }
    }

    /**
     * 递归列举并逐个静默删除指定知识库前缀下的全部 MinIO 对象，失败不向主流程抛出。
     *
     * @param kbId 知识库主键
     */
    @Override
    public void deleteKbDirectoryQuietly(Long kbId) {
        if (kbId == null) {
            return;
        }
        String prefix = kbId + "/";
        try {
            Iterable<Result<Item>> results = minioClient.listObjects(
                    ListObjectsArgs.builder()
                            .bucket(bucket)
                            .prefix(prefix)
                            .recursive(true)
                            .build());
            if (results == null) {
                return;
            }
            for (Result<Item> result : results) {
                try {
                    Item item = result.get();
                    if (item == null || item.objectName() == null || item.objectName().isBlank()) {
                        continue;
                    }
                    minioClient.removeObject(
                            RemoveObjectArgs.builder().bucket(bucket).object(item.objectName()).build());
                } catch (Exception ex) {
                    // 单个对象删除失败不阻断同一前缀下其他对象清理，记录降级告警即可。
                    log.warn("删除 MinIO 对象失败，已忽略: bucket={}, prefix={}", bucket, prefix, ex);
                }
            }
        } catch (Exception ex) {
            log.warn("列举 MinIO 对象失败，已忽略: bucket={}, prefix={}", bucket, prefix, ex);
        }
    }

    /**
     * 校验 MinIO 对象 Key，禁止空 Key、前导斜杠、反斜杠和路径穿越片段。
     *
     * @param storedKey 待校验的 MinIO 对象 Key
     * @throws IllegalArgumentException Key 不合法时抛出
     */
    static void validateStoredKey(String storedKey) {
        if (storedKey == null || storedKey.isBlank()) {
            throw new IllegalArgumentException("对象 Key 不能为空");
        }
        if (storedKey.startsWith("/")) {
            throw new IllegalArgumentException("对象 Key 不能以斜杠开头");
        }
        if (storedKey.contains("\\")) {
            throw new IllegalArgumentException("对象 Key 不能包含反斜杠");
        }
        if (storedKey.contains("..")) {
            throw new IllegalArgumentException("对象 Key 不能包含 .. 路径片段");
        }
    }

    /**
     * 首次写入时幂等检查并创建 Bucket，使用双重检查与实例锁避免并发重复建桶。
     *
     * @throws IOException 检查或创建 Bucket 失败时抛出
     */
    private void ensureBucketExists() throws IOException {
        if (bucketReady) {
            return;
        }
        synchronized (this) {
            if (bucketReady) {
                return;
            }
            try {
                boolean exists = minioClient.bucketExists(
                        BucketExistsArgs.builder().bucket(bucket).build());
                if (!exists) {
                    try {
                        minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                    } catch (Exception createEx) {
                        // 多实例同时首次写入时可能都尝试建桶；只有重查后仍不存在才视为真正的初始化失败。
                        if (!minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                            throw createEx;
                        }
                    }
                }
                bucketReady = true;
            } catch (Exception ex) {
                throw new IOException("初始化 MinIO Bucket 失败: " + bucket, ex);
            }
        }
    }

    /**
     * 根据扩展名推断上传对象的内容类型，便于在 MinIO 控制台或下载时识别文件类型。
     *
     * @param extension 已校验的文件扩展名
     * @return 对应的 MIME 类型
     */
    private static String contentTypeForExtension(String extension) {
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "pdf" -> "application/pdf";
            case "md" -> "text/markdown; charset=utf-8";
            case "txt" -> "text/plain; charset=utf-8";
            default -> "application/octet-stream";
        };
    }
}
