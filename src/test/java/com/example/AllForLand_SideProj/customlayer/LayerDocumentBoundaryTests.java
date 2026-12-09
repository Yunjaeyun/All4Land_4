package com.example.AllForLand_SideProj.customlayer;

import com.example.AllForLand_SideProj.customlayer.storage.LayerDocument;
import com.example.AllForLand_SideProj.customlayer.storage.LayerDocument.*;
import com.example.AllForLand_SideProj.customlayer.storage.LayerDocumentValidator;
import com.example.AllForLand_SideProj.customlayer.storage.LayerStorageController;
import com.example.AllForLand_SideProj.customlayer.storage.LayerStorageService;
import com.example.AllForLand_SideProj.customlayer.storage.MemoryLayerRepository;
import com.example.AllForLand_SideProj.customlayer.storage.SessionLayerWorkspaceResolver;
import jakarta.servlet.http.HttpSessionEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [QA 1차] 경계값 분석 — 나만의 장소 레이어의 남은 경계(빈 도형, 아주 큰 도형, 이름 길이, 저장 한도).
 * 검증기(LayerDocumentValidator)와 메모리 저장소를 직접 부른다. 서버·DB 없이 돈다.
 * 기존 LayerStorageIntegrationTests·LayerRankingTests가 다루지 않은 값만 모았다. docs/testing/qa-report-1209.md
 *
 * 기본 항목: id 1, name "Spot", month 9, time "18:00", visible true, photo 없음,
 * 도형 marker, 색 #247b65, 위치 (51.5, -0.1).
 */
class LayerDocumentBoundaryTests {

    private static final String COLOR = "#247b65";

    private static Shape marker(Double lat, Double lng) { return new Shape("marker", COLOR, null, new Point(lat, lng), null, null); }
    private static Shape circle(Double radius) { return new Shape("circle", COLOR, null, new Point(51.5, -0.1), null, radius); }
    private static Shape path(String type, int vertices) {
        // 런던 중심 둘레의 정다각형 꼭짓점 (자기 교차 없음)
        List<Point> points = IntStream.range(0, vertices).mapToObj(i -> {
            double angle = 2 * Math.PI * i / Math.max(vertices, 1);
            return new Point(51.5 + 0.1 * Math.sin(angle), -0.1 + 0.1 * Math.cos(angle));
        }).toList();
        return new Shape(type, COLOR, points, null, null, null);
    }
    private static Shape rectangle(double north, double south, double east, double west) {
        return new Shape("rectangle", COLOR, null, null, new Bounds(north, south, east, west), null);
    }
    private static Feature feature(long id, String name, Shape shape) { return new Feature(id, name, 9, "18:00", true, null, shape); }
    private static Feature feature(Shape shape) { return feature(1, "Spot", shape); }
    private static LayerDocument doc(Feature... features) { return new LayerDocument(List.of(features)); }

    private static void assertValid(LayerDocument document) { assertDoesNotThrow(() -> LayerDocumentValidator.validate(document)); }
    private static void assertRejected(LayerDocument document, String message) {
        var error = assertThrows(ResponseStatusException.class, () -> LayerDocumentValidator.validate(document));
        assertEquals(400, error.getStatusCode().value());
        assertEquals(message, error.getReason());
    }

    // ---- 빈 문서·빈 도형 -----------------------------------------------------------

    @Test
    void emptyDocumentIsValidButNullsAreRejected() {
        assertValid(new LayerDocument(List.of()));
        assertRejected(null, "장소·도형은 최대 1,000개까지 저장할 수 있습니다.");
        assertRejected(new LayerDocument(null), "장소·도형은 최대 1,000개까지 저장할 수 있습니다.");
        var withNull = new ArrayList<Feature>();
        withNull.add(null);
        assertRejected(new LayerDocument(withNull), "항목 ID가 잘못되었거나 중복됩니다.");
    }

    @Test
    void emptyOrIncompleteShapesAreRejected() {
        assertRejected(doc(feature(null)), "도형 종류·색상이 올바르지 않습니다.");
        assertRejected(doc(feature(new Shape(null, COLOR, null, null, null, null))), "도형 종류·색상이 올바르지 않습니다.");
        assertRejected(doc(feature(new Shape("marker", COLOR, null, null, null, null))), "좌표 범위가 올바르지 않습니다.");
        assertRejected(doc(feature(marker(null, -0.1))), "좌표 범위가 올바르지 않습니다.");
        assertRejected(doc(feature(new Shape("polygon", COLOR, null, null, null, null))), "도형 꼭짓점 수가 올바르지 않습니다.");
        assertRejected(doc(feature(new Shape("polygon", COLOR, List.of(), null, null, null))), "도형 꼭짓점 수가 올바르지 않습니다.");
        assertRejected(doc(feature(new Shape("polyline", COLOR, List.of(), null, null, null))), "도형 꼭짓점 수가 올바르지 않습니다.");
        assertRejected(doc(feature(new Shape("rectangle", COLOR, null, null, null, null))), "사각형 좌표가 필요합니다.");
        assertRejected(doc(feature(new Shape("circle", COLOR, null, new Point(51.5, -0.1), null, null))), "원 반지름이 올바르지 않습니다.");
        assertRejected(doc(feature(new Shape("hexagon", COLOR, null, new Point(51.5, -0.1), null, null))), "지원하지 않는 도형입니다.");
        assertRejected(doc(feature(new Shape("", COLOR, null, new Point(51.5, -0.1), null, null))), "지원하지 않는 도형입니다.");
    }

    // ---- 꼭짓점 수 ----------------------------------------------------------------

    @Test
    void vertexCountBoundaries() {
        assertRejected(doc(feature(path("polyline", 1))), "도형 꼭짓점 수가 올바르지 않습니다.");
        assertValid(doc(feature(path("polyline", 2))));
        assertRejected(doc(feature(path("polygon", 2))), "도형 꼭짓점 수가 올바르지 않습니다.");
        assertValid(doc(feature(path("polygon", 3))));
        assertValid(doc(feature(path("polygon", 10_000))));
        assertRejected(doc(feature(path("polygon", 10_001))), "도형 꼭짓점 수가 올바르지 않습니다.");
        assertValid(doc(feature(path("polyline", 10_000))));
        assertRejected(doc(feature(path("polyline", 10_001))), "도형 꼭짓점 수가 올바르지 않습니다.");
    }

    // ---- 좌표·반지름·사각형 ----------------------------------------------------------

    @Test
    void coordinateBoundaries() {
        assertValid(doc(feature(marker(90.0, 180.0))));
        assertValid(doc(feature(marker(-90.0, -180.0))));
        assertValid(doc(feature(marker(0.0, 0.0))));
        assertValid(doc(feature(marker(-0.0, -0.0))));
        for (double[] bad : new double[][]{{90.0000001, 0}, {-90.0000001, 0}, {0, 180.0000001}, {0, -180.0000001},
                {Double.NaN, 0}, {0, Double.NaN}, {Double.POSITIVE_INFINITY, 0}, {0, Double.NEGATIVE_INFINITY}}) {
            assertRejected(doc(feature(marker(bad[0], bad[1]))), "좌표 범위가 올바르지 않습니다.");
        }
    }

    @Test
    void circleRadiusBoundaries() {
        assertValid(doc(feature(circle(Double.MIN_VALUE))));
        assertValid(doc(feature(circle(0.001))));
        assertValid(doc(feature(circle(20_000_000.0))));
        for (double bad : new double[]{0, -0.0, -1, 20_000_000.01, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertRejected(doc(feature(circle(bad))), "원 반지름이 올바르지 않습니다.");
        }
    }

    @Test
    void rectangleBoundaries() {
        assertValid(doc(feature(rectangle(90, -90, 180, -180))));                    // 지구 전체
        assertValid(doc(feature(rectangle(51.5000001, 51.5, -0.1, -0.1000001))));    // 아주 작은 사각형
        assertRejected(doc(feature(rectangle(51.5, 51.5, 0, -1))), "사각형 범위가 올바르지 않습니다.");  // 높이 0
        assertRejected(doc(feature(rectangle(52, 51, -1, -1))), "사각형 범위가 올바르지 않습니다.");     // 너비 0
        assertRejected(doc(feature(rectangle(51, 52, 0, -1))), "사각형 범위가 올바르지 않습니다.");      // 남북 뒤집힘
        assertRejected(doc(feature(rectangle(52, 51, -179, 179))), "사각형 범위가 올바르지 않습니다.");  // 날짜변경선 넘김
        assertRejected(doc(feature(rectangle(91, 51, 0, -1))), "좌표 범위가 올바르지 않습니다.");
    }

    // ---- 이름·월·시간·색·ID ----------------------------------------------------------

    @Test
    void nameLengthBoundaries() {
        assertValid(doc(feature(1, "가", marker(51.5, -0.1))));
        assertValid(doc(feature(1, "가".repeat(100), marker(51.5, -0.1))));
        assertRejected(doc(feature(1, "가".repeat(101), marker(51.5, -0.1))), "이름은 1~100자여야 합니다.");
        for (String blank : new String[]{null, "", "   ", "\t\n", "　"}) {
            assertRejected(doc(feature(1, blank, marker(51.5, -0.1))), "이름은 1~100자여야 합니다.");
        }
    }

    @Test
    void nameIsTrimmedAndLengthIsCheckedBeforeTrimming() {
        var saved = LayerDocumentValidator.validate(doc(feature(1, "  Spot  ", marker(51.5, -0.1))));
        assertEquals("Spot", saved.features().getFirst().name());
        // 앞뒤 공백 포함 101자는 정리하면 99자지만 거부된다(정리 전 길이 기준)
        assertRejected(doc(feature(1, " " + "가".repeat(99) + " ", marker(51.5, -0.1))), "이름은 1~100자여야 합니다.");
        // 이모지는 UTF-16 길이로 센다: 😀 × 50 = 100(통과), 😀 × 51 = 102(거부)
        assertValid(doc(feature(1, "😀".repeat(50), marker(51.5, -0.1))));
        assertRejected(doc(feature(1, "😀".repeat(51), marker(51.5, -0.1))), "이름은 1~100자여야 합니다.");
    }

    /** 결함 L-1(수정됨 12-09): 보이지 않는 글자만 있는 이름은 거부한다. 맛집 R-1과 같은 종류다. 고치기 전에는 저장됐다. */
    @ParameterizedTest(name = "L-1 보이지 않는 이름 [{index}]")
    @ValueSource(strings = {"​", "​​", " ", "﻿", "⁠", "ㅤ"})
    void l1_invisibleOnlyNameIsRejected(String name) {
        assertRejected(doc(feature(1, name, marker(51.5, -0.1))), "이름은 1~100자여야 합니다.");
    }

    @Test
    void l1_nameWithAtLeastOneVisibleCharacterIsAccepted() {
        for (String name : new String[]{"\u200BSpot", "집\u3164", "\u00A07\u00A0", "❤\uFE0F", "·"}) {
            assertValid(doc(feature(1, name, marker(51.5, -0.1))));
        }
    }

    @Test
    void monthAndTimeBoundaries() {
        for (int month : new int[]{1, 12}) assertValid(doc(new Feature(1, "Spot", month, "18:00", true, null, marker(51.5, -0.1))));
        for (int month : new int[]{0, 13, -1, Integer.MAX_VALUE}) {
            assertRejected(doc(new Feature(1, "Spot", month, "18:00", true, null, marker(51.5, -0.1))), "월·시간이 올바르지 않습니다.");
        }
        for (String time : new String[]{"00:00", "23:59", "09:05"}) {
            assertValid(doc(new Feature(1, "Spot", 9, time, true, null, marker(51.5, -0.1))));
        }
        for (String time : new String[]{null, "", "24:00", "23:60", "9:00", "09:5", "09:00:00", " 09:00", "09:00\n", "0９:00", "ab:cd"}) {
            assertRejected(doc(new Feature(1, "Spot", 9, time, true, null, marker(51.5, -0.1))), "월·시간이 올바르지 않습니다.");
        }
    }

    @Test
    void colorMustBeSixHexDigits() {
        for (String color : new String[]{"#000000", "#FFFFFF", "#aBcDeF"}) {
            assertValid(doc(feature(new Shape("marker", color, null, new Point(51.5, -0.1), null, null))));
        }
        for (String color : new String[]{null, "", "#fff", "247b65", "#247b6", "#247b650", "#gggggg", "red",
                "#247b65;background:url(x)", "#247b65\n"}) {
            assertRejected(doc(feature(new Shape("marker", color, null, new Point(51.5, -0.1), null, null))), "도형 종류·색상이 올바르지 않습니다.");
        }
    }

    @Test
    void idBoundaries() {
        assertValid(doc(feature(1, "Spot", marker(51.5, -0.1))));
        assertValid(doc(feature(Long.MAX_VALUE, "Spot", marker(51.5, -0.1))));
        for (long id : new long[]{0, -1, Long.MIN_VALUE}) {
            assertRejected(doc(feature(id, "Spot", marker(51.5, -0.1))), "항목 ID가 잘못되었거나 중복됩니다.");
        }
    }

    // ---- 저장 한도: 항목 수·사진 ------------------------------------------------------

    private static LayerDocument many(int count) {
        return new LayerDocument(LongStream.rangeClosed(1, count).mapToObj(id -> feature(id, "Spot " + id, marker(51.5, -0.1))).toList());
    }

    @Test
    void featureCountLimit_1000_1001() {
        assertValid(many(1000));
        assertRejected(many(1001), "장소·도형은 최대 1,000개까지 저장할 수 있습니다.");
    }

    private static String photo(String mime, int totalLength) {
        String prefix = "data:image/" + mime + ";base64,";
        return prefix + "A".repeat(totalLength - prefix.length());
    }

    private static Feature withPhoto(long id, String photo) {
        return new Feature(id, "Spot", 9, "18:00", true, photo, marker(51.5, -0.1));
    }

    @Test
    void photoFormatRules() {
        for (String mime : new String[]{"png", "jpeg", "webp"}) assertValid(doc(withPhoto(1, photo(mime, 100))));
        for (String bad : new String[]{
                "", "blob:local-only", "https://example.com/a.png", "data:image/gif;base64,AAAA",
                "data:image/svg+xml;base64,AAAA", "data:text/html;base64,AAAA", "data:image/png;base64,",
                "data:image/png;base64,AA AA", "data:image/png;base64,AAAA\n", "data:image/png,AAAA",
                "DATA:IMAGE/PNG;BASE64,AAAA", "data:image/png;base64,<script>"}) {
            assertRejected(doc(withPhoto(1, bad)), "사진 형식이나 크기가 올바르지 않습니다.");
        }
    }

    @Test
    void singlePhotoSizeLimit_7000000_7000001_andRegexDoesNotStall() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertValid(doc(withPhoto(1, photo("jpeg", 7_000_000))));
            assertRejected(doc(withPhoto(1, photo("jpeg", 7_000_001))), "사진 형식이나 크기가 올바르지 않습니다.");
        });
    }

    @Test
    void totalPhotoSizeLimit_20000000_20000001() {
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            String seven = photo("jpeg", 7_000_000);
            // 7,000,000 + 7,000,000 + 6,000,000 = 20,000,000 → 통과
            assertValid(doc(withPhoto(1, seven), withPhoto(2, seven), withPhoto(3, photo("png", 6_000_000))));
            // 7,000,000 + 7,000,000 + 6,000,001 = 20,000,001 → 거부
            assertRejected(doc(withPhoto(1, seven), withPhoto(2, seven), withPhoto(3, photo("png", 6_000_001))),
                    "사진 총 용량이 너무 큽니다. 사진을 줄여주세요.");
        });
    }

    // ---- 세션 저장소 ----------------------------------------------------------------

    @Test
    void failedSaveKeepsPreviousSnapshotAndWorkspacesAreIsolated() {
        var repository = new MemoryLayerRepository();
        var service = new LayerStorageService(repository);

        service.save("session-a", many(1000));
        assertThrows(ResponseStatusException.class, () -> service.save("session-a", many(1001)));
        assertEquals(1000, service.findAll("session-a", null, null, null).features().size(), "실패한 저장은 이전 내용을 지우지 않는다");
        assertTrue(service.findAll("session-b", null, null, null).features().isEmpty(), "다른 세션에는 보이지 않는다");

        service.save("session-a", new LayerDocument(List.of()));
        assertTrue(service.findAll("session-a", null, null, null).features().isEmpty(), "빈 문서로 저장하면 비워진다");
    }

    @Test
    void sessionEndRemovesItsWorkspaceOnly() {
        var repository = new MemoryLayerRepository();
        var service = new LayerStorageService(repository);
        var controller = new LayerStorageController(service, repository, new SessionLayerWorkspaceResolver());
        var ending = new MockHttpSession();
        var other = new MockHttpSession();
        service.save(ending.getId(), many(3));
        service.save(other.getId(), many(2));

        controller.sessionDestroyed(new HttpSessionEvent(ending));

        assertTrue(repository.findAll(ending.getId()).features().isEmpty(), "세션이 끝나면 그 세션의 저장본을 지운다");
        assertEquals(2, repository.findAll(other.getId()).features().size());
    }

    @Test
    void queryFilterBoundaries() {
        var service = new LayerStorageService(new MemoryLayerRepository());
        service.save("s", doc(
                new Feature(1, "자정", 1, "00:00", true, null, marker(51.5, -0.1)),
                new Feature(2, "끝", 12, "23:59", true, null, marker(51.5, -0.1))));

        assertEquals(1, service.findAll("s", 1, null, null).features().size());
        assertEquals(1, service.findAll("s", 12, null, null).features().size());
        assertEquals(2, service.findAll("s", null, "00:00", "23:59").features().size(), "하루 전체");
        assertEquals(1, service.findAll("s", null, "00:00", "00:00").features().size(), "시작=종료는 그 시각만");
        assertEquals(2, service.findAll("s", null, "23:59", "00:00").features().size(), "자정을 넘기는 구간");
        for (Integer month : new Integer[]{0, 13, -1}) {
            assertThrows(ResponseStatusException.class, () -> service.findAll("s", month, null, null));
        }
        assertThrows(ResponseStatusException.class, () -> service.findAll("s", null, "09:00", null), "시작만 주면 400");
        assertThrows(ResponseStatusException.class, () -> service.findAll("s", null, null, "18:00"), "종료만 주면 400");
        assertThrows(ResponseStatusException.class, () -> service.findAll("s", null, "24:00", "25:00"));
    }
}
