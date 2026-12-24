package com.docpilot.kb;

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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 本地磁盘文件存储实现，以单趟流式方式完成上传文件落盘和 SHA-256 计算，并负责安全读取与清理。
 *
 * <p>磁盘路径由服务端根据知识库主键和随机文件名生成，不直接使用客户端原始文件名，避免路径穿越和重名覆盖。
 */
@Component
@ConditionalOnProperty(name = "docpilot.storage.type", havingValue = "local")
public class LocalFileStorage implements FileStorage {

    private static final int BUFFER_SIZE = 8 * 1024;

    private final Path baseDir;

    /**
     * 创建本地文件存储组件。
     *
     * @param baseDir 文件存储根目录，来自 {@code docpilot.storage.base-dir} 配置
     */
    public LocalFileStorage(@Value("${docpilot.storage.base-dir}") String baseDir) {
        // 统一转换为规范化的绝对路径，后续删除校验才能可靠判断目标是否仍位于存储根目录内。
        this.baseDir = Path.of(baseDir).toAbsolutePath().normalize();
    }

    /**
     * 将输入流写入知识库专属目录，并在单趟读取中同步计算 SHA-256 和实际写入字节数。
     *
     * @param in 待保存文件的输入流，由本方法负责关闭
     * @param kbId 所属知识库主键，用于隔离不同知识库的文件
     * @param extension 文件扩展名，只允许字母或数字
     * @return 包含相对路径、SHA-256 摘要和字节数的落盘结果
     * @throws IOException 创建目录、写入文件或关闭流失败时抛出
     * @throws IllegalArgumentException 知识库主键为空或扩展名不安全时抛出
     */
    @Override
    public FileStorage.StoredFile saveAndHash(InputStream in, Long kbId, String extension) throws IOException {
        if (kbId == null) {
            throw new IllegalArgumentException("知识库主键不能为空");
        }
        // 扩展名来自客户端文件名，落盘前再次限制为字母数字，避免通过扩展名注入路径分隔符或 .. 穿越目录。
        if (extension == null || !extension.matches("[a-zA-Z0-9]+")) {
            throw new IllegalArgumentException("文件扩展名不合法");
        }

        Path directory = baseDir.resolve(String.valueOf(kbId));
        Files.createDirectories(directory);
        // 文件名只使用服务端生成的 UUID 和已校验扩展名，完全不拼接客户端原始文件名，防止路径穿越和重名覆盖。
        String fileName = UUID.randomUUID() + "." + extension;
        Path target = directory.resolve(fileName);

        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is not available", ex);
        }

        long size = 0;
        try (DigestInputStream digestIn = new DigestInputStream(in, digest);
             OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            // DigestInputStream 在每次读取时同步更新摘要，同一缓冲区直接写盘，实现单趟读取且内存占用恒定。
            while ((read = digestIn.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                size += read;
            }
        } catch (IOException | RuntimeException ex) {
            // 写入中途失败时删除半成品，避免数据库没有记录却留下孤儿文件；清理异常作为被抑制异常保留。
            try {
                Files.deleteIfExists(target);
            } catch (IOException cleanupEx) {
                ex.addSuppressed(cleanupEx);
            }
            throw ex;
        }

        String sha256Hex = HexFormat.of().formatHex(digest.digest());
        return new FileStorage.StoredFile(kbId + "/" + fileName, sha256Hex, size);
    }

    /**
     * 按相对 Key 打开本地文件输入流，并先进行路径穿越校验。
     *
     * @param storedKey 相对于存储根目录的文件路径
     * @return 本地文件输入流，调用方负责关闭
     * @throws IOException 文件不存在或无法打开时抛出
     */
    @Override
    public InputStream openStream(String storedKey) throws IOException {
        // 所有读取入口都先走 resolveSafePath，确保数据库中的异常路径无法借读取操作逃逸出存储根目录。
        return Files.newInputStream(resolveSafePath(storedKey));
    }

    /**
     * 安全解析相对于存储根目录的文件路径，阻止 {@code ..} 或绝对路径越界逃逸。
     *
     * @param relativePath 相对于存储根目录的文件路径
     * @return 规范化后的绝对文件路径
     * @throws IllegalArgumentException 路径为空或越出存储根目录时抛出
     */
    public Path resolveSafePath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        Path target = baseDir.resolve(relativePath).normalize();
        // normalize 后仍校验根目录前缀，阻止 .. 或绝对路径逃逸到存储目录之外。
        if (!target.startsWith(baseDir) || target.equals(baseDir)) {
            throw new IllegalArgumentException("非法文件路径");
        }
        return target;
    }

    /**
     * 按 UTF-8 读取存储根目录内的纯文本文件内容。
     *
     * @param storedKey 相对于存储根目录的文件路径
     * @return 文件文本内容
     * @throws IOException 文件不存在或读取失败时抛出
     */
    @Override
    public String readUtf8(String storedKey) throws IOException {
        return Files.readString(resolveSafePath(storedKey), StandardCharsets.UTF_8);
    }

    /**
     * 按相对路径删除已存储文件，路径越界、文件不存在或删除失败时静默忽略。
     *
     * @param storedKey 相对于存储根目录的文件路径
     */
    @Override
    public void deleteQuietly(String storedKey) {
        try {
            Files.deleteIfExists(resolveSafePath(storedKey));
        } catch (IllegalArgumentException | IOException ignored) {
            // 清理重复副本或残留文件属于尽力而为，越界或删除失败不应覆盖主流程结果。
        }
    }

    /**
     * 递归删除指定知识库对应的本地存储目录，路径不存在或删除失败时静默忽略。
     *
     * @param kbId 知识库主键
     */
    @Override
    public void deleteKbDirectoryQuietly(Long kbId) {
        if (kbId == null) {
            return;
        }
        Path kbDir = baseDir.resolve(String.valueOf(kbId)).normalize();
        if (!kbDir.startsWith(baseDir) || kbDir.equals(baseDir) || !Files.exists(kbDir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(kbDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 尽力清理，不影响数据库事务提交后的主流程响应。
                }
            });
        } catch (IOException ignored) {
            // 遍历失败静默忽略，可由离线巡检任务兜底清理。
        }
    }

}
