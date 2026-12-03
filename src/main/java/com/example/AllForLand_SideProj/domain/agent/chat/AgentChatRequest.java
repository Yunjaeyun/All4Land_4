package com.example.AllForLand_SideProj.domain.agent.chat;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 브라우저가 보내는 채팅 요청. 필드 이름은 AI 서버 /chat/stream 본문과 같다 (docs/geoagent/agent-stream-api.md).
 * Spring에서 먼저 검증해 잘못된 요청은 AI 서버(와 OpenAI)까지 가지 않게 한다.
 */
public record AgentChatRequest(
        @NotBlank(message = "질문을 입력해 주세요.")
        @Size(max = 2000, message = "질문은 2000자 이내로 입력해 주세요.")
        String message,

        @JsonProperty("session_id")
        @Size(max = 100, message = "대화 ID가 너무 깁니다.")
        @Pattern(regexp = "^[A-Za-z0-9_-]*$", message = "대화 ID 형식이 올바르지 않습니다.")
        String sessionId,

        @Size(max = 50, message = "에이전트 이름이 너무 깁니다.")
        @Pattern(regexp = "^[a-z][a-z0-9-]*$", message = "에이전트 이름 형식이 올바르지 않습니다.")
        String agent) {
}
