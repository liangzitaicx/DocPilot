package com.docpilot.common;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 哈希计算工具类，提供基于流的 SHA-256 摘要能力。
 *
 * <p>通过固定大小缓冲区逐块读取输入，适合计算上传文件的摘要，避免一次性载入内存；
 * 输入流由调用方管理，本类不主动关闭。
 */
public final class HashUtils {

    // 8KB 缓冲区兼顾读取效率与内存占用，避免将大文件整体载入堆内存。
    private static final int BUFFER_SIZE = 8 * 1024;

    /**
     * 禁止实例化工具类。
     */
    private HashUtils() {
    }

    /**
     * 计算输入流的 SHA-256 摘要，并以小写十六进制字符串返回。
     *
     * <p>输入流按 8KB 分块读取，读到末尾后停止且不主动关闭；读取过程中的
     * {@link IOException} 会被包装为 {@link UncheckedIOException}。
     *
     * @param in 待计算摘要的输入流，由调用方负责关闭
     * @return 64 位小写十六进制 SHA-256 摘要
     * @throws UncheckedIOException 读取输入流发生 I/O 错误时抛出
     */
    public static String sha256Hex(InputStream in) {
        MessageDigest digest;
        try {
            // MessageDigest 非线程安全，每次调用创建独立实例，避免并发共享状态。
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 是 JDK 强制支持的算法，缺失说明运行环境异常。
            throw new IllegalStateException("SHA-256 algorithm is not available", ex);
        }

        byte[] buffer = new byte[BUFFER_SIZE];
        // 输入流生命周期由调用方管理，这里只消费数据，不主动关闭流。
        try {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        } catch (IOException ex) {
            // 保留原始 IOException 作为 cause，便于调用方排查底层读取失败。
            throw new UncheckedIOException(ex);
        }
        // HexFormat.of() 默认输出小写十六进制，32 字节摘要对应 64 个字符。
        return HexFormat.of().formatHex(digest.digest());
    }
}
