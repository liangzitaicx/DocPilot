package com.docpilot.kb;

import java.io.IOException;
import java.io.InputStream;

/**
 * 可插拔文件存储抽象，统一本地磁盘与 MinIO 等对象存储的保存、读取和清理行为。
 *
 * <p>数据库中的 {@code document.file_path} 统一保存相对 Key，由具体实现负责解析为磁盘路径或对象存储 Key。
 */
public interface FileStorage {

    /**
     * 文件存储结果。
     *
     * @param relativePath 相对于存储根目录或 MinIO Bucket 的对象 Key
     * @param sha256 文件内容的 64 位小写十六进制 SHA-256 摘要
     * @param sizeBytes 文件实际字节数
     */
    record StoredFile(String relativePath, String sha256, long sizeBytes) {
    }

    /**
     * 流式保存文件并计算 SHA-256 与字节数。
     *
     * @param in 待保存文件的输入流，由本方法负责关闭
     * @param kbId 所属知识库主键
     * @param extension 文件扩展名，只允许字母或数字
     * @return 包含相对 Key、SHA-256 摘要和字节数的存储结果
     * @throws IOException 读取输入流或写入存储失败时抛出
     */
    StoredFile saveAndHash(InputStream in, Long kbId, String extension) throws IOException;

    /**
     * 按相对 Key 打开文件读取流，调用方负责关闭。
     *
     * @param storedKey 文件相对 Key
     * @return 文件输入流
     * @throws IOException 打开或读取存储对象失败时抛出
     */
    InputStream openStream(String storedKey) throws IOException;

    /**
     * 按相对 Key 以 UTF-8 读取完整文本，并自动关闭底层流。
     *
     * @param storedKey 文件相对 Key
     * @return 文件文本内容
     * @throws IOException 读取存储对象失败时抛出
     */
    String readUtf8(String storedKey) throws IOException;

    /**
     * 按相对 Key 尽力删除单个文件，失败时静默忽略。
     *
     * @param storedKey 文件相对 Key
     */
    void deleteQuietly(String storedKey);

    /**
     * 尽力清理指定知识库目录或对象前缀下的全部文件，失败时静默忽略。
     *
     * @param kbId 知识库主键
     */
    void deleteKbDirectoryQuietly(Long kbId);
}
