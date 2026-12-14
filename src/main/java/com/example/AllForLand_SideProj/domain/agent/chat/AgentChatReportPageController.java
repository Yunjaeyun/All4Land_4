package com.example.AllForLand_SideProj.domain.agent.chat;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.security.Principal;

/**
 * (10일 차) AI 분석 답변 인쇄용 보고서 페이지. 브라우저 인쇄 → "PDF로 저장"으로 PDF를 받는다.
 * 페이지는 빈 틀이고, 내용은 js/agent-chat/report.js가 로그인 사용자의 저장된 대화(GET /api/agent/conversations/{id})로 채운다.
 * 그래서 남의 대화 ID를 넣어도 대화 API의 소유 확인에 걸려 "찾을 수 없음"만 보인다. 로그인하지 않았으면 로그인 화면으로 보낸다.
 */
@Controller
public class AgentChatReportPageController {

    @GetMapping("/agent-chat/report")
    public String report(Principal principal) {
        return principal == null ? "redirect:/login" : "agent-chat/report";
    }
}
