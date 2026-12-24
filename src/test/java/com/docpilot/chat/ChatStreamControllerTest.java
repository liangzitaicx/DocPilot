package com.docpilot.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ChatStreamController#isRefusalAnswer(String)} 的单元测试，避免末尾免责声明被误判为拒答。
 */
class ChatStreamControllerTest {

    @Test
    void pureRefusalMessageReturnsTrue() {
        assertTrue(ChatStreamController.isRefusalAnswer(PromptBuilder.REFUSAL_MESSAGE));
        assertTrue(ChatStreamController.isRefusalAnswer("  " + PromptBuilder.REFUSAL_MESSAGE + "\n"));
    }

    @Test
    void answerStartingWithRefusalMessageReturnsTrue() {
        String answer = PromptBuilder.REFUSAL_MESSAGE + "\n建议补充与该参数相关的配置文档后再试。";
        assertTrue(ChatStreamController.isRefusalAnswer(answer));
    }

    @Test
    void completeAnswerWithTrailingRefusalDisclaimerReturnsFalse() {
        String answer = "支付网关默认超时时间为 30 秒 [1]。\n\n注：关于其他未提及的字段，" + PromptBuilder.REFUSAL_MESSAGE;
        assertFalse(ChatStreamController.isRefusalAnswer(answer));
    }

    @Test
    void nullAndBlankAnswersReturnFalse() {
        assertFalse(ChatStreamController.isRefusalAnswer(null));
        assertFalse(ChatStreamController.isRefusalAnswer(""));
        assertFalse(ChatStreamController.isRefusalAnswer("   \n\t  "));
    }
}
