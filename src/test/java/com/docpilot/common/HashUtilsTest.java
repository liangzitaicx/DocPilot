package com.docpilot.common;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link HashUtils} 的单元测试，使用标准 SHA-256 向量校验摘要输出。
 */
class HashUtilsTest {

    /**
     * 验证空输入流返回标准空串摘要，覆盖读取循环一次都不执行的边界。
     */
    @Test
    void sha256HexHashesEmptyStream() {
        // 空输入的 SHA-256 标准向量，用于覆盖零长度流的边界。
        String hash = HashUtils.sha256Hex(new ByteArrayInputStream(new byte[0]));

        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hash);
    }

    /**
     * 验证 UTF-8 编码的 {@code "hello"} 返回标准摘要，确保普通字节内容按预期编码并输出小写十六进制。
     */
    @Test
    void sha256HexHashesHello() {
        // UTF-8 编码的 "hello" 标准向量，用于校验普通内容的摘要和十六进制格式。
        String hash = HashUtils.sha256Hex(
                new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)));

        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", hash);
    }
}
