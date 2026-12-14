package com.example.AllForLand_SideProj.domain.agent.dto;

import java.util.List;

/** 지표 하나의 의미. field/levelField는 LSOA 응답의 필드 이름이다. */
public record IndicatorInfo(
        String key,
        String field,
        String levelField,
        String description,
        String unit,
        String source,
        List<Double> breaks,
        String levelMeaning
) {
}
