package com.docpilot.retrieval;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link HybridRetrievalService#buildKeywordTsQuery(String)} 单元测试，
 * 验证中英文无空格混排查询下的关键词提取与安全 OR 拼接。
 */
class HybridRetrievalServiceTest {

    @Test
    void extractsAsciiKeywordWithoutSpacesAroundChinese() {
        assertEquals("redis", HybridRetrievalService.buildKeywordTsQuery("当前项目的redis有哪些作用"));
    }

    @Test
    void extractsMultipleTechnicalTokensAndDeduplicatesIgnoringCase() {
        assertEquals(
                "err | 40023 | cache_ver | redis",
                HybridRetrievalService.buildKeywordTsQuery("错误码ERR-40023和cache_ver以及Redis、redis怎么排查"));
    }

    @Test
    void returnsEmptyStringForPureChineseQuery() {
        assertEquals("", HybridRetrievalService.buildKeywordTsQuery("公司班车几点发车？"));
        assertEquals("", HybridRetrievalService.buildKeywordTsQuery("   "));
        assertEquals("", HybridRetrievalService.buildKeywordTsQuery(null));
    }
}
