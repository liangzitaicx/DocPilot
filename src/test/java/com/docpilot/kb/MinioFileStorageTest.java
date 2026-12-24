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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link MinioFileStorage} 单元测试，使用 Mock MinioClient 验证 Key 校验、流式摘要上传、读取关闭与前缀清理。
 */
class MinioFileStorageTest {

    private MinioClient minioClient;
    private MinioFileStorage storage;

    /**
     * 为每个测试创建独立的 MinioClient Mock 与 MinIO 文件存储实现。
     */
    @BeforeEach
    void setUp() {
        minioClient = mock(MinioClient.class);
        storage = new MinioFileStorage(minioClient, "docpilot");
    }

    /**
     * 验证非法对象 Key 在访问 MinIO 前即被拒绝，删除方法则保持静默不抛出。
     */
    @Test
    void rejectsUnsafeObjectKeys() {
        List<String> invalidKeys = Arrays.asList(null, "", "   ", "/leading", "dir\\file.txt", "kb/../secret", "a..b");

        for (String key : invalidKeys) {
            assertThrows(IllegalArgumentException.class, () -> storage.openStream(key));
            assertDoesNotThrow(() -> storage.deleteQuietly(key));
        }

        verifyNoInteractions(minioClient);
    }

    /**
     * 验证首次写入会检查并创建 Bucket，随后单趟计算正确 SHA-256、上传携带完整内容的对象并清理临时文件。
     */
    @Test
    void saveAndHashStreamsToTempFileUploadsObjectAndCleansTempFile() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);
        AtomicReference<String> uploadedBucket = new AtomicReference<>();
        AtomicReference<String> uploadedObject = new AtomicReference<>();
        AtomicReference<byte[]> uploadedBytes = new AtomicReference<>();
        when(minioClient.putObject(any(PutObjectArgs.class))).thenAnswer(invocation -> {
            PutObjectArgs args = invocation.getArgument(0);
            uploadedBucket.set(args.bucket());
            uploadedObject.set(args.object());
            uploadedBytes.set(args.stream().readAllBytes());
            return null;
        });
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        Set<String> tempFilesBefore = listMinioTempFiles();

        FileStorage.StoredFile stored = storage.saveAndHash(
                new ByteArrayInputStream(content), 42L, "txt");

        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", stored.sha256());
        assertEquals(5L, stored.sizeBytes());
        assertTrue(stored.relativePath().matches("42/[0-9a-f-]{36}\\.txt"));
        assertEquals("docpilot", uploadedBucket.get());
        assertEquals(stored.relativePath(), uploadedObject.get());
        assertEquals("hello", new String(uploadedBytes.get(), StandardCharsets.UTF_8));
        verify(minioClient).bucketExists(any(BucketExistsArgs.class));
        verify(minioClient).makeBucket(any(MakeBucketArgs.class));
        verify(minioClient).putObject(any(PutObjectArgs.class));
        assertEquals(tempFilesBefore, listMinioTempFiles());
    }

    /**
     * 验证 Bucket 已存在时不执行建桶，且同一实例后续写入不会重复检查 Bucket。
     */
    @Test
    void initializesBucketOnlyOnceAcrossWrites() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        storage.saveAndHash(new ByteArrayInputStream("one".getBytes(StandardCharsets.UTF_8)), 1L, "md");
        storage.saveAndHash(new ByteArrayInputStream("two".getBytes(StandardCharsets.UTF_8)), 1L, "md");

        verify(minioClient, times(1)).bucketExists(any(BucketExistsArgs.class));
        verify(minioClient, never()).makeBucket(any(MakeBucketArgs.class));
        verify(minioClient, times(2)).putObject(any(PutObjectArgs.class));
    }

    /**
     * 验证 readUtf8 使用 UTF-8 解码并自动关闭 MinIO 返回的对象流。
     */
    @Test
    void readUtf8ReadsObjectAndClosesStream() throws Exception {
        GetObjectResponse response = mock(GetObjectResponse.class);
        when(response.readAllBytes()).thenReturn("你好，DocPilot".getBytes(StandardCharsets.UTF_8));
        when(minioClient.getObject(any(GetObjectArgs.class))).thenReturn(response);

        String text = storage.readUtf8("5/doc.md");

        assertEquals("你好，DocPilot", text);
        verify(response).close();
        ArgumentCaptor<GetObjectArgs> captor = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(minioClient).getObject(captor.capture());
        assertEquals("docpilot", captor.getValue().bucket());
        assertEquals("5/doc.md", captor.getValue().object());
    }

    /**
     * 验证 openStream 在 Key 合法时直接返回 MinIO 对象流。
     */
    @Test
    void openStreamReturnsMinioObjectStream() throws Exception {
        GetObjectResponse response = mock(GetObjectResponse.class);
        when(minioClient.getObject(any(GetObjectArgs.class))).thenReturn(response);

        assertSame(response, storage.openStream("5/doc.md"));
    }

    /**
     * 验证按知识库清理时递归列举 {@code kbId/} 前缀，并逐个删除列举出的全部对象。
     */
    @Test
    void deleteKbDirectoryListsPrefixRecursivelyAndRemovesEachObject() throws Exception {
        List<Result<Item>> results = List.of(
                new Result<>(new Item("7/a.txt") {
                }),
                new Result<>(new Item("7/sub/b.md") {
                }));
        when(minioClient.listObjects(any(ListObjectsArgs.class))).thenReturn(results);

        storage.deleteKbDirectoryQuietly(7L);

        ArgumentCaptor<ListObjectsArgs> listCaptor = ArgumentCaptor.forClass(ListObjectsArgs.class);
        verify(minioClient).listObjects(listCaptor.capture());
        assertEquals("docpilot", listCaptor.getValue().bucket());
        assertEquals("7/", listCaptor.getValue().prefix());
        assertTrue(listCaptor.getValue().recursive());

        ArgumentCaptor<RemoveObjectArgs> removeCaptor = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minioClient, times(2)).removeObject(removeCaptor.capture());
        assertEquals(
                List.of("7/a.txt", "7/sub/b.md"),
                removeCaptor.getAllValues().stream().map(RemoveObjectArgs::object).toList());
    }

    /**
     * 验证单对象删除失败只记录告警而不向主流程抛出异常。
     */
    @Test
    void deleteQuietlySwallowsMinioFailure() throws Exception {
        doThrow(new IOException("minio down"))
                .when(minioClient).removeObject(any(RemoveObjectArgs.class));

        assertDoesNotThrow(() -> storage.deleteQuietly("1/a.txt"));
    }

    /**
     * 列出系统临时目录中由 MinIO 上传实现创建的临时文件，用于验证 finally 清理效果。
     *
     * @return 临时文件名集合
     * @throws IOException 遍历临时目录失败时抛出
     */
    private static Set<String> listMinioTempFiles() throws IOException {
        Path tempDir = Path.of(System.getProperty("java.io.tmpdir"));
        try (Stream<Path> files = Files.list(tempDir)) {
            return files
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("docpilot-minio-"))
                    .collect(Collectors.toSet());
        }
    }
}
