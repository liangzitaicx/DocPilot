package com.docpilot.chat;

import com.docpilot.retrieval.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * RAG 提示词构建器，将系统约束、编号参考资料和用户问题组合为大模型输入，降低无依据回答与幻觉引用风险。
 */
@Component
public class PromptBuilder {

    /** 资料不足时返回给用户的固定拒答文案。 */
    public static final String REFUSAL_MESSAGE = "未在当前有权访问的知识库中找到相关依据，请补充文档或换个问法。";

    /** 强约束大模型仅依据参考资料回答、明确拒答并按真实编号标注来源的系统提示词。 */
    public static final String SYSTEM_PROMPT = """
            你是 DocPilot 的知识库问答助手。只能依据用户消息中提供的参考资料回答，禁止使用外部知识或主观推测补充答案。
            若参考资料不足以回答问题，必须明确说明未找到相关信息，不得猜测；标准拒答文案为：%s
            每条结论都必须使用 [1][2] 的格式标注来源编号，引用编号只能来自本次提供的参考资料。
            禁止编造引用编号、文档内容、错误码、版本号、金额、阈值或其他数字；无法由参考资料支持的信息不要输出。
            """.formatted(REFUSAL_MESSAGE);

    /**
     * 构建带编号参考资料和用户问题的完整提问内容。
     *
     * @param question 用户问题
     * @param chunks 本次召回的参考资料切片，列表顺序对应引用编号 [1] 到 [N]
     * @return 包含参考资料、用户问题和引用范围提醒的用户提示词
     */
    public String buildUserPrompt(String question, List<RetrievedChunk> chunks) {
        List<RetrievedChunk> safeChunks = chunks == null ? List.of() : chunks;
        StringBuilder prompt = new StringBuilder("参考资料：\n");
        if (safeChunks.isEmpty()) {
            prompt.append("（无可用参考资料）\n\n");
        } else {
            for (int i = 0; i < safeChunks.size(); i++) {
                RetrievedChunk chunk = safeChunks.get(i);
                if (i > 0) {
                    prompt.append('\n').append('\n');
                }
                // 按召回顺序从 1 编号，与大模型引用标记及后续白名单校验使用同一套编号语义。
                prompt.append('[').append(i + 1).append("] 来源：").append(chunk.docTitle());
                String sectionPath = chunk.sectionPath();
                // 章节路径为空时只保留文档标题，避免拼出无意义的空层级或悬空的 ">"。
                if (sectionPath != null && !sectionPath.isBlank()) {
                    prompt.append(" > ").append(sectionPath);
                }
                prompt.append('\n').append(chunk.content());
            }
            prompt.append("\n\n");
        }

        prompt.append("用户问题：").append(question == null ? "" : question).append("\n\n");
        if (safeChunks.isEmpty()) {
            prompt.append("当前没有可用的参考资料，请明确说明未找到相关信息，不要引用任何编号。");
        } else {
            // 在长上下文末尾再次给出本次白名单编号范围，降低模型使用越界或虚构编号的概率。
            prompt.append("请仅依据以上参考资料回答，并只能使用 [1]..[").append(safeChunks.size())
                    .append("] 作为引用编号；资料不足时请明确说明未找到相关信息。");
        }
        return prompt.toString();
    }
}
