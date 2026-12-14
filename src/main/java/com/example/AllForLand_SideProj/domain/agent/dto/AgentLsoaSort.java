package com.example.AllForLand_SideProj.domain.agent.dto;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * LSOA 정렬 기준. key는 응답 필드 이름과 같고, column은 SQL에 그대로 들어가므로 여기 정의된 값만 쓴다.
 */
public enum AgentLsoaSort {
    CRIME_RATE("crimeRate", "z.crime_rate", true),
    MEDIAN_PRICE("medianPrice", "i.accommodation_median_price", true),
    POPULATION_DENSITY("populationDensity", "i.population_density", false),
    GREENSPACE_PERCENT("greenspacePercent", "i.greenspace_percent", false);

    private final String key;
    private final String column;
    private final boolean defaultAscending;

    AgentLsoaSort(String key, String column, boolean defaultAscending) {
        this.key = key;
        this.column = column;
        this.defaultAscending = defaultAscending;
    }

    public String key() { return key; }
    public String column() { return column; }
    public boolean defaultAscending() { return defaultAscending; }

    /** crimeRate, CRIME_RATE, crime_rate 모두 허용. 없으면 crimeRate. */
    public static AgentLsoaSort parse(String value) {
        if (value == null || value.isBlank()) return CRIME_RATE;
        String normalized = normalize(value);
        return Arrays.stream(values())
                .filter(sort -> normalize(sort.key).equals(normalized) || normalize(sort.name()).equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "알 수 없는 정렬 기준입니다: '" + value + "'. 가능한 값: " + allowed()));
    }

    public static String allowed() {
        return Arrays.stream(values()).map(AgentLsoaSort::key).collect(Collectors.joining(", "));
    }

    static String normalize(String value) {
        return value.replace("_", "").replace("-", "").strip().toLowerCase(Locale.ROOT);
    }
}
