package com.example.AllForLand_SideProj.domain.agent.service;

import com.example.AllForLand_SideProj.domain.agent.dto.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** GeoAgent 도구가 호출하는 읽기 전용 질의. 입력 검증과 집계 규칙을 여기에 둔다. */
@Service
@Profile("!map-only")
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AgentQueryService {

    static final int DEFAULT_LIMIT = 10;
    static final int MAX_LIMIT = 50;
    private static final Pattern LSOA_CODE = Pattern.compile("^E0\\d{7}$");

    private final AgentLsoaRepository repository;
    private final ThemeIndicatorMetadata metadata;

    private volatile List<String> boroughCache;

    public LsoaSearchResponse searchLsoas(AgentLsoaQuery q) {
        int limit = limit(q.limit(), DEFAULT_LIMIT, MAX_LIMIT);
        AgentLsoaSort sort = AgentLsoaSort.parse(q.sort());
        boolean ascending = ascending(q.order(), sort.defaultAscending());
        if (q.maxSafetyLevel() != null && (q.maxSafetyLevel() < 1 || q.maxSafetyLevel() > 5)) {
            throw new IllegalArgumentException("maxSafetyLevel은 1~5 사이여야 합니다.");
        }
        nonNegative("maxCrimeRate", q.maxCrimeRate());
        nonNegative("minMedianPrice", q.minMedianPrice());
        nonNegative("maxMedianPrice", q.maxMedianPrice());
        nonNegative("minGreenspacePercent", q.minGreenspacePercent());
        nonNegative("minPopulationDensity", q.minPopulationDensity());
        nonNegative("maxPopulationDensity", q.maxPopulationDensity());
        range("MedianPrice", q.minMedianPrice(), q.maxMedianPrice());
        range("PopulationDensity", q.minPopulationDensity(), q.maxPopulationDensity());

        var criteria = new LsoaSearchCriteria(
                resolveBoroughs(q.borough()),
                q.maxSafetyLevel(), q.maxCrimeRate(),
                q.minMedianPrice(), q.maxMedianPrice(),
                q.minGreenspacePercent(),
                q.minPopulationDensity(), q.maxPopulationDensity(),
                Boolean.TRUE.equals(q.hasPrice()),
                sort, ascending, limit);
        var result = repository.search(criteria);
        return new LsoaSearchResponse(result.total(), result.items().size(), sort.key(), order(ascending), result.items());
    }

    public LsoaDetail lsoaDetail(String lsoaCode) {
        String code = lsoaCode == null ? "" : lsoaCode.strip().toUpperCase(Locale.ROOT);
        if (!LSOA_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("LSOA 코드 형식이 아닙니다 (예: E01000001): " + lsoaCode);
        }
        return repository.findDetail(code)
                .orElseThrow(() -> new NoSuchElementException("LSOA를 찾을 수 없습니다: " + code));
    }

    public BoroughSummaryResponse boroughs(AgentBoroughQuery q) {
        String sortKey = q.sort() == null || q.sort().isBlank() ? "crimeRate" : q.sort();
        BoroughSort sort = BoroughSort.parse(sortKey);
        boolean ascending = ascending(q.order(), sort.defaultAscending);
        Set<String> only = new HashSet<>(resolveBoroughs(q.borough()));

        List<BoroughSummary> all = repository.boroughAggregates().stream()
                .filter(a -> only.isEmpty() || only.contains(a.borough()))
                .map(this::summarize)
                .toList();
        int limit = limit(q.limit(), Math.max(all.size(), 1), Math.max(all.size(), 1));
        Comparator<BoroughSummary> order = sort.comparator(ascending)
                .thenComparing(BoroughSummary::borough);
        List<BoroughSummary> items = all.stream().sorted(order).limit(limit).toList();
        return new BoroughSummaryResponse(all.size(), items.size(), sort.key, order(ascending), items);
    }

    public List<IndicatorInfo> indicators() {
        String level = "1~5 분위 등급. 1=낮음 … 5=높음";
        return List.of(
                new IndicatorInfo("medianPrice", "medianPrice", "priceLevel",
                        "LSOA 안 Airbnb 숙소 총가격(price_total) 중위값. 표본 5건 미만이면 null",
                        "데이터셋 총가격(통화·숙박일수 불명, 상대 비교용)", "Kaggle youssefkhaled117/airbnb",
                        metadata.breaks("accommodation"), level),
                new IndicatorInfo("crimeRate", "crimeRate", "safetyLevel",
                        "연간 인구 1,000명당 경찰 기록 사건 수 (2024-01~2024-12)",
                        "건/1,000명/년", "data.police.uk, ONS 2024 인구",
                        metadata.breaks("safety"), "1=매우 안전 … 5=위험"),
                new IndicatorInfo("populationDensity", "populationDensity", "populationLevel",
                        "인구밀도 (ONS 2024 인구 / LSOA 면적)", "명/km²", "ONS Mid-Year Estimates 2024",
                        metadata.breaks("population"), level),
                new IndicatorInfo("greenspacePercent", "greenspacePercent", "greenspaceLevel",
                        "LSOA 면적 중 공공 녹지 비율 (근사값)", "%", "OS Open Greenspace 2026-04",
                        metadata.breaks("greenspace"), "1=녹지 0% … 5=녹지 최다 (0%와 양수값 사분위)"));
    }

    BoroughSummary summarize(BoroughAggregate a) {
        Double rate = a.population() > 0 ? a.crimeCount() * 1000.0 / a.population() : null;
        BigDecimal area = a.areaKm2();
        boolean hasArea = area != null && area.signum() > 0;
        BigDecimal density = hasArea
                ? BigDecimal.valueOf(a.population()).divide(area, 2, RoundingMode.HALF_UP) : null;
        BigDecimal green = hasArea && a.greenspaceAreaWeighted() != null
                ? a.greenspaceAreaWeighted().divide(area, 2, RoundingMode.HALF_UP) : null;
        return new BoroughSummary(
                a.borough(), a.lsoaCount(), a.population(), a.crimeCount(),
                rate == null ? null : BigDecimal.valueOf(rate).setScale(2, RoundingMode.HALF_UP),
                metadata.safetyLevel(rate),
                density, green, a.listingCount(),
                a.medianPrice() == null ? null : a.medianPrice().setScale(2, RoundingMode.HALF_UP));
    }

    /** 대소문자·앞뒤 공백을 무시하고 실제 자치구 이름으로 바꾼다. 쉼표로 이어 쓴 값도 나눈다. */
    List<String> resolveBoroughs(List<String> input) {
        if (input == null || input.isEmpty()) return List.of();
        Map<String, String> known = boroughNames().stream()
                .collect(Collectors.toMap(name -> name.toLowerCase(Locale.ROOT), Function.identity(), (x, y) -> x));
        LinkedHashSet<String> resolved = new LinkedHashSet<>();
        for (String raw : input) {
            if (raw == null) continue;
            for (String part : raw.split(",")) {
                String name = part.strip();
                if (name.isEmpty()) continue;
                String match = known.get(name.toLowerCase(Locale.ROOT));
                if (match == null) {
                    throw new IllegalArgumentException("알 수 없는 자치구입니다: '" + name + "'. 가능한 값: "
                            + String.join(", ", boroughNames()));
                }
                resolved.add(match);
            }
        }
        return List.copyOf(resolved);
    }

    private List<String> boroughNames() {
        List<String> names = boroughCache;
        if (names == null || names.isEmpty()) {
            names = List.copyOf(repository.boroughNames());
            boroughCache = names;
        }
        return names;
    }

    private static int limit(Integer value, int defaultValue, int max) {
        if (value == null) return defaultValue;
        if (value < 1 || value > max) throw new IllegalArgumentException("limit은 1~" + max + " 사이여야 합니다.");
        return value;
    }

    private static boolean ascending(String order, boolean defaultAscending) {
        if (order == null || order.isBlank()) return defaultAscending;
        return switch (order.strip().toLowerCase(Locale.ROOT)) {
            case "asc" -> true;
            case "desc" -> false;
            default -> throw new IllegalArgumentException("order는 asc 또는 desc여야 합니다.");
        };
    }

    private static String order(boolean ascending) {
        return ascending ? "asc" : "desc";
    }

    private static void nonNegative(String name, BigDecimal value) {
        if (value != null && value.signum() < 0) throw new IllegalArgumentException(name + "은 0 이상이어야 합니다.");
    }

    private static void range(String name, BigDecimal min, BigDecimal max) {
        if (min != null && max != null && min.compareTo(max) > 0) {
            throw new IllegalArgumentException("min" + name + "이 max" + name + "보다 클 수 없습니다.");
        }
    }

    /** 자치구 정렬 기준. 값이 null인 자치구는 방향과 관계없이 마지막. */
    enum BoroughSort {
        CRIME_RATE("crimeRate", true, BoroughSummary::crimeRate),
        MEDIAN_PRICE("medianPrice", true, BoroughSummary::medianPrice),
        POPULATION_DENSITY("populationDensity", false, BoroughSummary::populationDensity),
        GREENSPACE_PERCENT("greenspacePercent", false, BoroughSummary::greenspacePercent),
        LISTING_COUNT("listingCount", false, s -> BigDecimal.valueOf(s.listingCount())),
        BOROUGH("borough", true, null);

        final String key;
        final boolean defaultAscending;
        final Function<BoroughSummary, BigDecimal> value;

        BoroughSort(String key, boolean defaultAscending, Function<BoroughSummary, BigDecimal> value) {
            this.key = key;
            this.defaultAscending = defaultAscending;
            this.value = value;
        }

        Comparator<BoroughSummary> comparator(boolean ascending) {
            if (value == null) {
                Comparator<BoroughSummary> byName = Comparator.comparing(BoroughSummary::borough);
                return ascending ? byName : byName.reversed();
            }
            Comparator<BigDecimal> direction = ascending ? Comparator.naturalOrder() : Comparator.reverseOrder();
            return Comparator.comparing(value, Comparator.nullsLast(direction));
        }

        static BoroughSort parse(String raw) {
            String normalized = raw.replace("_", "").replace("-", "").strip().toLowerCase(Locale.ROOT);
            for (BoroughSort sort : values()) {
                if (sort.key.toLowerCase(Locale.ROOT).equals(normalized)
                        || sort.name().replace("_", "").toLowerCase(Locale.ROOT).equals(normalized)) {
                    return sort;
                }
            }
            throw new IllegalArgumentException("알 수 없는 정렬 기준입니다: '" + raw + "'. 가능한 값: "
                    + Arrays.stream(values()).map(s -> s.key).collect(Collectors.joining(", ")));
        }
    }
}
