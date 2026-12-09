package com.example.AllForLand_SideProj.customlayer;

import com.example.AllForLand_SideProj.customlayer.ranking.LayerRankingService;
import com.example.AllForLand_SideProj.customlayer.ranking.RegionCatalog;
import com.example.AllForLand_SideProj.customlayer.storage.LayerDocument;
import com.example.AllForLand_SideProj.customlayer.storage.LayerDocument.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [QA 1차] 경계값·성능 — 순위 계산에 아주 큰 도형과 이상한 도형을 넣는다.
 * 실제 지도 데이터(london-lsoa-themes.json, LSOA 4,994개 · 자치구 33곳)를 읽은 RegionCatalog를 쓴다. 서버·DB 없이 돈다.
 * 순위 API(POST /api/custom-layers/ranking)는 로그인 없이 쓸 수 있어서 큰 입력의 처리 시간도 잰다.
 * 측정값은 표준 출력의 "QA-TIMING" 줄에 남긴다. docs/testing/qa-report-1209.md
 */
class LayerRankingLargeShapeTests {

    private static final String COLOR = "#247b65";
    private static LayerRankingService service;

    @BeforeAll
    static void loadRealCatalog() throws Exception {
        long start = System.nanoTime();
        service = new LayerRankingService(new RegionCatalog(JsonMapper.builder().build()));
        System.out.printf("QA-TIMING catalogLoadMs=%d%n", (System.nanoTime() - start) / 1_000_000);
    }

    private static Feature item(long id, Shape shape) { return new Feature(id, "Item " + id, 9, "18:00", true, null, shape); }
    private static LayerRankingService.Result rank(Feature... items) { return service.rank(new LayerDocument(List.of(items)), "interest"); }
    private static Shape rectangle(double north, double south, double east, double west) {
        return new Shape("rectangle", COLOR, null, null, new Bounds(north, south, east, west), null);
    }
    private static Shape ring(int vertices, double centreLat, double centreLng, double radiusDeg) {
        List<Point> points = IntStream.range(0, vertices).mapToObj(i -> {
            double angle = 2 * Math.PI * i / vertices;
            return new Point(centreLat + radiusDeg * Math.sin(angle), centreLng + radiusDeg * 1.6 * Math.cos(angle));
        }).toList();
        return new Shape("polygon", COLOR, points, null, null, null);
    }

    @Test
    void worldSizedShapesMatchAll33Boroughs() {
        var world = rank(item(1, rectangle(90, -90, 180, -180)));
        assertEquals(33, world.regions().size(), "지구 전체 사각형은 자치구 33곳 모두와 겹친다");
        assertEquals(1, world.matchedCount());
        world.regions().forEach(region -> assertEquals(List.of(1L), region.featureIds()));

        var hugeCircle = rank(item(1, new Shape("circle", COLOR, null, new Point(51.5, -0.1), null, 20_000_000.0)));
        assertEquals(33, hugeCircle.regions().size(), "반지름 20,000km(최댓값) 원");

        var farCircle = rank(item(1, new Shape("circle", COLOR, null, new Point(0.0, 0.0), null, 20_000_000.0)));
        assertEquals(33, farCircle.regions().size(), "적도(0,0)에서 반지름 20,000km면 약 5,700km 떨어진 런던 전체에 닿는다");
    }

    /**
     * 런던의 정반대 지점(-51.5, 179.9)에서 반지름 20,000km 원. 지구 반 바퀴는 약 20,015km라서
     * 런던 중심에서 약 15km 안쪽은 원 밖이고 바깥쪽 자치구만 닿는다. 원을 중심점으로 줄이지 않고 구면 거리로 계산한다는 확인이다.
     */
    @Test
    void antipodalMaxCircleReachesOnlyOuterBoroughs() {
        var result = rank(item(1, new Shape("circle", COLOR, null, new Point(-51.5, 179.9), null, 20_000_000.0)));
        var boroughs = result.regions().stream().map(LayerRankingService.Entry::borough).toList();
        System.out.printf("QA-TIMING antipodalCircleBoroughs=%d %s%n", boroughs.size(), boroughs);
        assertTrue(boroughs.size() > 0 && boroughs.size() < 33, "바깥쪽 자치구만: " + boroughs.size());
        assertTrue(boroughs.contains("Havering") && boroughs.contains("Hillingdon"), "가장 바깥 자치구는 닿는다");
        assertFalse(boroughs.contains("City of London") || boroughs.contains("Westminster"), "중심 자치구는 닿지 않는다");
    }

    @Test
    void shapesFarFromLondonMatchNothing() {
        var result = rank(
                item(1, new Shape("marker", COLOR, null, new Point(48.8566, 2.3522), null, null)),          // 파리
                item(2, new Shape("marker", COLOR, null, new Point(0.0, 0.0), null, null)),                 // 적도·본초자오선
                item(3, new Shape("marker", COLOR, null, new Point(90.0, 180.0), null, null)),              // 북극
                item(4, rectangle(-10, -20, 150, 140)),                                                   // 호주 북쪽
                item(5, new Shape("circle", COLOR, null, new Point(48.8566, 2.3522), null, 1000.0)));      // 파리 1km 원
        assertTrue(result.regions().isEmpty());
        assertEquals(5, result.analyzedCount());
        assertEquals(5, result.outsideCount());
    }

    @Test
    void tinyShapesInsideLondonMatchExactlyOneBorough() {
        // 버킹엄 궁전 근처 (51.5014, -0.1419): Westminster
        var result = rank(
                item(1, new Shape("circle", COLOR, null, new Point(51.5014, -0.1419), null, 0.001)),
                item(2, rectangle(51.5014001, 51.5014, -0.1419, -0.1419001)));
        assertEquals(1, result.regions().size());
        assertEquals("Westminster", result.regions().getFirst().borough());
        assertEquals(2, result.regions().getFirst().count());
    }

    @Test
    void degenerateShapesAreRejectedNotCrashed() {
        // 한 점에 모인 다각형(면적 0), 한 점에 모인 선(길이 0), 일직선 다각형
        var samePoint = List.of(new Point(51.5, -0.1), new Point(51.5, -0.1), new Point(51.5, -0.1));
        var collinear = List.of(new Point(51.5, -0.1), new Point(51.6, -0.1), new Point(51.7, -0.1));
        var zeroLine = List.of(new Point(51.5, -0.1), new Point(51.5, -0.1));
        for (Shape shape : new Shape[]{
                new Shape("polygon", COLOR, samePoint, null, null, null),
                new Shape("polygon", COLOR, collinear, null, null, null),
                new Shape("polyline", COLOR, zeroLine, null, null, null)}) {
            var error = assertThrows(ResponseStatusException.class, () -> rank(item(1, shape)));
            assertEquals(400, error.getStatusCode().value());
            assertEquals("교차하거나 면적·길이가 없는 도형을 확인하세요.", error.getReason());
        }
    }

    @Test
    void hiddenItemsAreNotAnalyzedEvenWhenInvalidGeometryWouldFail() {
        var hiddenWorld = new Feature(1, "Hidden", 9, "18:00", false, null, rectangle(90, -90, 180, -180));
        var result = rank(hiddenWorld);
        assertEquals(0, result.analyzedCount());
        assertTrue(result.regions().isEmpty());
    }

    @Test
    void emptyDocumentReturnsEmptyRanking() {
        var result = rank();
        assertEquals(0, result.analyzedCount());
        assertEquals(0, result.matchedCount());
        assertEquals(0, result.outsideCount());
        assertTrue(result.regions().isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.rank(null, "interest"));
        assertThrows(IllegalArgumentException.class, () -> service.rank(new LayerDocument(List.of()), "INTEREST"), "정렬 기준은 대소문자 구분");
        assertThrows(IllegalArgumentException.class, () -> service.rank(new LayerDocument(List.of()), ""));
    }

    // ---- 처리 시간 -----------------------------------------------------------------

    @Test
    void thousandWorldRectanglesFinishQuickly() {
        var features = new ArrayList<Feature>();
        for (long id = 1; id <= 1000; id++) features.add(item(id, rectangle(90, -90, 180, -180)));
        long start = System.nanoTime();
        var result = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> service.rank(new LayerDocument(features), "safety"));
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("QA-TIMING worldRectangles=1000 ms=%d%n", ms);
        assertEquals(33, result.regions().size());
        assertEquals(1000, result.regions().getFirst().count());
    }

    @Test
    void oneMaxVertexPolygonOverLondonFinishesQuickly() {
        // 런던 전체를 덮는 10,000각형 (꼭짓점 최댓값)
        Shape polygon = ring(10_000, 51.49, -0.09, 0.35);
        long start = System.nanoTime();
        var result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> rank(item(1, polygon)));
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("QA-TIMING polygonVertices=10000 features=1 ms=%d%n", ms);
        assertEquals(33, result.regions().size());
    }

    /**
     * 본문이 작은 요청으로도 오래 걸리는지: 꼭짓점 100개짜리 고리 선. 평소에는 100개만 돌려 시간을 남긴다.
     * 2026-12-09 1회 측정: 1,000개(본문 약 4MB)에 44,831ms. 항목 수에 비례한다.
     */
    @Test
    void smallNonMatchingPolylinesTimingIsRecorded() {
        List<Point> loop = IntStream.rangeClosed(0, 99).mapToObj(i -> {
            double angle = 2 * Math.PI * i / 99;
            return new Point(51.49 + 0.45 * Math.sin(angle), -0.09 + 0.9 * Math.cos(angle));
        }).toList();
        Shape polyline = new Shape("polyline", COLOR, loop, null, null, null);
        rank(item(1, polyline));
        var features = new ArrayList<Feature>();
        for (long id = 1; id <= 100; id++) features.add(item(id, polyline));
        long start = System.nanoTime();
        var result = assertTimeoutPreemptively(Duration.ofSeconds(60), () -> service.rank(new LayerDocument(features), "interest"));
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("QA-TIMING smallPolylines vertices=100 features=100 ms=%d estimatedFor1000FeaturesMs=%d%n", ms, ms * 10);
        assertEquals(100, result.outsideCount());
    }

    /**
     * 결함 L-2(중간): 순위 API는 로그인 없이 쓸 수 있는데 입력 한도(항목 1,000개 × 꼭짓점 10,000개)가 커서
     * 요청 하나로 CPU를 오래 쓸 수 있다. 측정(2026-12-09, 이 PC): 꼭짓점 100개 선 1,000개(본문 약 4MB) = 약 45초,
     * 꼭짓점 10,000개 선은 항목 1개에 약 0.8~1초라 1,000개면 약 13~16분이다. CSRF 토큰은 로그인 없이 /map에서 받을 수 있다.
     * 수정됨(12-09): 순위 요청에 꼭짓점 합계 50,000개·비교 횟수 600,000회 상한을 두어 400으로 거절한다(LayerRankingService).
     * 고치기 전에는 이 테스트가 5초 제한에 걸려 실패했다.
     */
    @Test
    void l2_maxSizedRankingRequestIsRejectedOrFast() {
        List<Point> loop = IntStream.rangeClosed(0, 9_999).mapToObj(i -> {
            double angle = 2 * Math.PI * i / 9_999;
            return new Point(51.49 + 0.45 * Math.sin(angle), -0.09 + 0.9 * Math.cos(angle));
        }).toList();
        Shape polyline = new Shape("polyline", COLOR, loop, null, null, null);
        var features = new ArrayList<Feature>();
        for (long id = 1; id <= 1000; id++) features.add(item(id, polyline));
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            try {
                service.rank(new LayerDocument(features), "interest");
            } catch (ResponseStatusException | IllegalArgumentException rejected) {
                // 400으로 거절해도 된다
            }
        });
    }

    // ---- L-2 상한 경계 ---------------------------------------------------------------

    private static final String TOO_LARGE = "도형이 너무 많거나 복잡해서 순위를 계산할 수 없습니다. 도형 수나 꼭짓점 수를 줄여 주세요.";

    /** 런던을 감싸지만 어느 구역과도 겹치지 않는 고리 선. 꼭짓점 수만 바꾼다. */
    private static Shape loopLine(int vertices) {
        List<Point> loop = IntStream.range(0, vertices).mapToObj(i -> {
            double angle = 2 * Math.PI * i / (vertices - 1);
            return new Point(51.49 + 0.45 * Math.sin(angle), -0.09 + 0.9 * Math.cos(angle));
        }).toList();
        return new Shape("polyline", COLOR, loop, null, null, null);
    }

    private static void assertTooLarge(List<Feature> features) {
        long start = System.nanoTime();
        // IllegalArgumentException → GlobalExceptionHandler가 400 {"message": …}로 답한다
        var error = assertThrows(IllegalArgumentException.class, () -> service.rank(new LayerDocument(features), "interest"));
        assertEquals(TOO_LARGE, error.getMessage());
        assertTrue((System.nanoTime() - start) / 1_000_000 < 10_000, "거절은 10초 안에 끝난다");
    }

    /** 꼭짓점 합계 상한 50,000개: 10,000개 × 5는 통과(바로 아래 처리 시간 테스트), 50,001개는 계산하기 전에 400. */
    @Test
    void l2_totalVertexLimitIs50000() {
        assertEquals(50_000, LayerRankingService.MAX_TOTAL_VERTICES);
        // 런던을 덮는 다각형은 금방 끝나므로 경계값 통과 확인에 쓴다: 10,000각형 × 5 = 50,000개
        Shape polygon = ring(10_000, 51.49, -0.09, 0.35);
        var atLimit = new ArrayList<Feature>();
        for (long id = 1; id <= 5; id++) atLimit.add(item(id, polygon));
        assertEquals(5, service.rank(new LayerDocument(atLimit), "interest").matchedCount());

        // 한 개 더: 꼭짓점 2개짜리 선(유효한 최소 선)을 하나만 보태도 넘는다 → 50,002개
        var overLimit = new ArrayList<>(atLimit);
        overLimit.add(item(6, new Shape("polyline", COLOR, List.of(new Point(51.5, -0.1), new Point(51.6, -0.1)), null, null, null)));
        long start = System.nanoTime();
        assertTooLarge(overLimit);
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000, "꼭짓점 합계는 계산 전에 확인한다");

        // 숨긴 항목은 분석하지 않으므로 세지 않는다
        var withHidden = new ArrayList<>(atLimit);
        withHidden.add(new Feature(6, "Hidden", 9, "18:00", false, null, polygon));
        assertEquals(5, service.rank(new LayerDocument(withHidden), "interest").analyzedCount());
    }

    /**
     * 비교 횟수 상한 600,000회: 어디에도 안 닿는 선은 LSOA 4,994개와 모두 비교하므로 120개(599,280회)까지 되고 121개째에서 400.
     * 꼭짓점을 줄여 상한을 피하는 요청(꼭짓점 5개 × 1,000개 = 5,000개)도 여기서 걸린다.
     */
    @Test
    void l2_comparisonLimitStopsManySmallNonMatchingShapes() {
        assertEquals(600_000, LayerRankingService.MAX_COMPARISON_UNITS);
        Shape small = loopLine(5);
        var atLimit = new ArrayList<Feature>();
        for (long id = 1; id <= 120; id++) atLimit.add(item(id, small));
        long start = System.nanoTime();
        var result = assertTimeoutPreemptively(Duration.ofSeconds(60), () -> service.rank(new LayerDocument(atLimit), "interest"));
        System.out.printf("QA-TIMING comparisonLimit features=120 vertices=5 ms=%d%n", (System.nanoTime() - start) / 1_000_000);
        assertEquals(120, result.outsideCount());

        var overLimit = new ArrayList<>(atLimit);
        overLimit.add(item(121, small));
        assertTooLarge(overLimit);

        var thousand = new ArrayList<Feature>();
        for (long id = 1; id <= 1000; id++) thousand.add(item(id, small));
        assertTooLarge(thousand);
    }

    /** 원은 비교 한 번이 약 4배 느려서 4회로 센다: 런던에 닿지 않는 큰 원은 30개(599,280회)까지, 31개째에서 400. */
    @Test
    void l2_comparisonLimitCountsCirclesFourTimes() {
        // 중심은 런던 북동쪽 약 283km 밖, 반지름 270km: 외접 사각형은 런던 전체를 덮지만(4,994곳 모두 후보) 원은 닿지 않는다
        Shape circle = new Shape("circle", COLOR, null, new Point(53.50, 3.30), null, 270_000.0);
        var atLimit = new ArrayList<Feature>();
        for (long id = 1; id <= 30; id++) atLimit.add(item(id, circle));
        long start = System.nanoTime();
        var result = assertTimeoutPreemptively(Duration.ofSeconds(60), () -> service.rank(new LayerDocument(atLimit), "interest"));
        System.out.printf("QA-TIMING comparisonLimit circles=30 ms=%d%n", (System.nanoTime() - start) / 1_000_000);
        assertEquals(30, result.outsideCount());

        var overLimit = new ArrayList<>(atLimit);
        overLimit.add(item(31, circle));
        assertTooLarge(overLimit);
    }

    /** 정상 사용은 상한에 닿지 않는다: 마커 1,000개(저장 한도)와 런던을 가로지르는 선 100개. */
    @Test
    void l2_normalUseStaysUnderTheLimits() {
        var markers = new ArrayList<Feature>();
        for (long id = 1; id <= 1000; id++) {
            markers.add(item(id, new Shape("marker", COLOR, null, new Point(51.40 + (id % 40) * 0.005, -0.30 + (id / 40) * 0.02), null, null)));
        }
        assertEquals(1000, service.rank(new LayerDocument(markers), "interest").analyzedCount());

        Shape crossing = new Shape("polyline", COLOR, List.of(new Point(51.3, -0.5), new Point(51.68, 0.3)), null, null, null);
        var lines = new ArrayList<Feature>();
        for (long id = 1; id <= 100; id++) lines.add(item(id, crossing));
        var result = service.rank(new LayerDocument(lines), "interest");
        assertEquals(100, result.matchedCount());
    }

    /**
     * 가장 비싼 입력: 런던을 감싸지만 어느 구역과도 겹치지 않는 얇은 고리 모양 선(꼭짓점 10,000개).
     * 겹치는 자치구가 없어 LSOA 4,994개를 모두 끝까지 비교한다. 1개의 처리 시간을 재서 1,000개일 때를 어림한다.
     */
    @Test
    void worstCasePolylineAroundLondonTimingIsRecorded() {
        List<Point> loop = IntStream.rangeClosed(0, 9_999).mapToObj(i -> {
            double angle = 2 * Math.PI * i / 9_999;
            return new Point(51.49 + 0.45 * Math.sin(angle), -0.09 + 0.9 * Math.cos(angle));
        }).toList();
        Shape polyline = new Shape("polyline", COLOR, loop, null, null, null);
        rank(item(1, polyline)); // 준비 운동(JIT)
        int repeats = 5;
        var features = new ArrayList<Feature>();
        for (long id = 1; id <= repeats; id++) features.add(item(id, polyline));
        long start = System.nanoTime();
        var result = assertTimeoutPreemptively(Duration.ofSeconds(60), () -> service.rank(new LayerDocument(features), "interest"));
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("QA-TIMING worstCasePolyline vertices=10000 features=%d ms=%d perFeatureMs=%d estimatedFor1000FeaturesSec=%d%n",
                repeats, ms, ms / repeats, ms / repeats);
        assertTrue(result.regions().isEmpty(), "고리는 런던 밖을 돌기 때문에 어느 자치구와도 겹치지 않는다");
        assertEquals(repeats, result.outsideCount());
    }
}
