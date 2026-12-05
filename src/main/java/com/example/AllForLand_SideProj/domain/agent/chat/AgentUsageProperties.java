package com.example.AllForLand_SideProj.domain.agent.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;

/**
 * (10일 차) 토큰 사용량 표시 설정 (application.yml의 geoagent.usage.*).
 * 비용은 화면에 "대략"으로 보여 주는 추정치다. 실제 청구액은 OpenAI 대시보드가 기준이며, 단가가 바뀌면 이 값만 고친다.
 *
 * @param model                  단가를 적용할 모델 이름 (표시용. 기본 gpt-5-mini)
 * @param inputPricePer1m        입력 토큰 100만 개당 달러
 * @param cachedInputPricePer1m  캐시된 입력 토큰 100만 개당 달러 (OpenAI 프롬프트 캐시)
 * @param outputPricePer1m       출력 토큰 100만 개당 달러 (추론 토큰 포함)
 * @param dailyTokenBudget       사용자 한 명의 하루 토큰 예산(선택, GEOAGENT_DAILY_TOKEN_BUDGET). 0이면 예산 막대를 숨긴다.
 *                               질문을 막지는 않는다(막는 것은 하루·분당 질문 한도)
 */
@ConfigurationProperties("geoagent.usage")
public record AgentUsageProperties(
        @DefaultValue("gpt-5-mini") String model,
        @DefaultValue("0.25") BigDecimal inputPricePer1m,
        @DefaultValue("0.025") BigDecimal cachedInputPricePer1m,
        @DefaultValue("2.00") BigDecimal outputPricePer1m,
        @DefaultValue("0") long dailyTokenBudget) {

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    @ConstructorBinding
    public AgentUsageProperties {
        if (inputPricePer1m.signum() < 0 || cachedInputPricePer1m.signum() < 0 || outputPricePer1m.signum() < 0) {
            throw new IllegalArgumentException("geoagent.usage.*-price-per-1m은 0 이상이어야 합니다.");
        }
        if (dailyTokenBudget < 0) {
            throw new IllegalArgumentException("geoagent.usage.daily-token-budget은 0 이상이어야 합니다.");
        }
    }

    /** 기본 단가(gpt-5-mini)와 예산 없음. 테스트·map-only용. */
    public static AgentUsageProperties defaults() {
        return new AgentUsageProperties("gpt-5-mini", new BigDecimal("0.25"), new BigDecimal("0.025"), new BigDecimal("2.00"), 0);
    }

    /** 대략 비용(달러). 캐시된 입력은 입력 토큰에 포함돼 오므로 그만큼은 캐시 단가로 센다. */
    public BigDecimal costUsd(long inputTokens, long cachedInputTokens, long outputTokens) {
        long cached = Math.max(0, Math.min(cachedInputTokens, inputTokens));
        return inputPricePer1m.multiply(BigDecimal.valueOf(inputTokens - cached))
                .add(cachedInputPricePer1m.multiply(BigDecimal.valueOf(cached)))
                .add(outputPricePer1m.multiply(BigDecimal.valueOf(outputTokens)))
                .divide(MILLION, 6, java.math.RoundingMode.HALF_UP);
    }
}
