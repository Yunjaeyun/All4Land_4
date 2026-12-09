package com.example.AllForLand_SideProj.customlayer.ranking;

import java.util.*;
import com.example.AllForLand_SideProj.customlayer.storage.LayerDocument;
import com.example.AllForLand_SideProj.customlayer.storage.LayerDocument.Bounds;
import com.example.AllForLand_SideProj.customlayer.storage.LayerDocumentValidator;
import com.example.AllForLand_SideProj.customlayer.storage.db.LayerGeometryMapper;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKTReader;
import org.springframework.stereotype.Service;

@Service
public class LayerRankingService {
    public record Entry(int rank, String borough, int count, Double incidentRate, Integer safetyLevel, Bounds bounds, List<Long> featureIds) {}
    public record Result(int analyzedCount, int matchedCount, int outsideCount, String order, List<Entry> regions) {}
    /*
     * 순위 요청 하나가 쓸 수 있는 계산량 상한 (결함 L-2). 순위 API는 로그인 없이 부를 수 있어서 저장 한도(항목 1,000개 × 꼭짓점 10,000개)를
     * 그대로 쓰면 요청 하나가 CPU를 몇 분씩 쓴다. 항목 수 한도(1,000개)는 저장과 같게 두고(화면이 저장된 항목을 그대로 보낸다),
     * 실제로 시간을 쓰는 두 가지를 따로 묶는다. 값의 근거는 docs/testing/defect-fix-log.md (2026-12-09 회차).
     */
    /** 보이는 선·다각형의 꼭짓점 합계. 손으로 그린 도형은 보통 수십~수백 개다. */
    public static final int MAX_TOTAL_VERTICES = 50_000;
    /** 도형과 LSOA 구역(4,994개)을 비교한 횟수. 600,000 = 런던 전체를 덮지만 어디에도 안 닿는 선 약 120개 분량. */
    public static final long MAX_COMPARISON_UNITS = 600_000;
    /** 원은 구역 경계의 모든 선분과 구면 거리를 재서 비교 한 번이 선·다각형보다 약 4배 느리다(실측 13µs 대 3.5µs). */
    static final int CIRCLE_COMPARISON_UNITS = 4;
    static final String TOO_LARGE_MESSAGE = "도형이 너무 많거나 복잡해서 순위를 계산할 수 없습니다. 도형 수나 꼭짓점 수를 줄여 주세요.";

    private final RegionCatalog catalog;
    public LayerRankingService(RegionCatalog catalog) { this.catalog = catalog; }

    /** IllegalArgumentException은 GlobalExceptionHandler가 400 {"message": …}로 답한다(정렬 기준 오류와 같은 형식). */
    private static IllegalArgumentException tooLarge() {
        return new IllegalArgumentException(TOO_LARGE_MESSAGE);
    }

    public Result rank(LayerDocument request, String order) {
        if (!Set.of("interest", "safety").contains(order)) throw new IllegalArgumentException("순위 정렬 기준이 올바르지 않습니다.");
        var document = LayerDocumentValidator.validate(request);
        long vertices = 0;
        for (var feature : document.features())
            if (feature.visible() && feature.shape().path() != null) vertices += feature.shape().path().size();
        if (vertices > MAX_TOTAL_VERTICES) throw tooLarge();
        long comparisons = 0;
        Map<String, List<Long>> featuresByRegion = new HashMap<>();
        int analyzed = 0, matched = 0;
        var mapper = new LayerGeometryMapper();
        var reader = new WKTReader();
        for (var feature : document.features()) {
            if (!feature.visible()) continue;
            analyzed++;
            var shape = feature.shape();
            Geometry geometry;
            try { geometry = reader.read(mapper.toWkt(shape)); }
            catch (ParseException error) { throw new IllegalArgumentException("도형 좌표를 확인하세요.", error); }
            boolean circle = shape.type().equals("circle");
            var envelope = circle ? CircleIntersection.envelope(shape) : geometry.getEnvelopeInternal();
            Set<String> hit = new HashSet<>();
            for (var area : catalog.candidates(envelope)) {
                if (hit.contains(area.borough())) continue;
                comparisons += circle ? CIRCLE_COMPARISON_UNITS : 1;
                if (comparisons > MAX_COMPARISON_UNITS) throw tooLarge();
                boolean intersects = circle ? CircleIntersection.intersects(shape, area, geometry) : area.prepared().intersects(geometry);
                if (intersects) hit.add(area.borough());
            }
            if (!hit.isEmpty()) matched++;
            hit.forEach(name -> featuresByRegion.computeIfAbsent(name, key -> new ArrayList<>()).add(feature.id()));
        }
        Comparator<String> byCount = Comparator.comparingInt((String name) -> featuresByRegion.get(name).size()).reversed();
        Comparator<String> bySafety = Comparator.comparing(name -> catalog.regions().get(name).incidentRate(), Comparator.nullsLast(Double::compare));
        Comparator<String> comparator = order.equals("safety") ? bySafety.thenComparing(byCount) : byCount.thenComparing(bySafety);
        var names = featuresByRegion.keySet().stream().sorted(comparator.thenComparing(Comparator.naturalOrder())).toList();
        var entries = new ArrayList<Entry>();
        for (var name : names) {
            var region = catalog.regions().get(name);
            var featureIds = List.copyOf(featuresByRegion.get(name));
            entries.add(new Entry(entries.size() + 1, name, featureIds.size(), region.incidentRate(), region.safetyLevel(),
                new Bounds(region.north(), region.south(), region.east(), region.west()), featureIds));
        }
        return new Result(analyzed, matched, analyzed - matched, order, List.copyOf(entries));
    }
}
