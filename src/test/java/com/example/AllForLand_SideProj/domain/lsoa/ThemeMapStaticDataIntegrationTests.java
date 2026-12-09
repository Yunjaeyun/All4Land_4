package com.example.AllForLand_SideProj.domain.lsoa;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [QA 1차] 통합 테스트 — 주제도 GeoJSON(/data/london-lsoa-themes.json) 응답.
 * 지도 화면은 이 정적 파일 하나로 치안·인구·녹지·숙소 가격 주제도를 그린다(별도 주제도 API는 없다).
 * 기존 MapPageIntegrationTests처럼 map-only 프로필(DB 없음)로 테스트 컨텍스트 안에서만 띄운다. 실제 서버·Docker·DB는 쓰지 않는다.
 * 데이터 값 자체의 품질(개수·범위·중복)은 데이터 품질 검사(qa-report-1209-data.md)에서 본다. 여기서는 응답 형식만 본다.
 * docs/testing/qa-report-1209.md
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("map-only")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ThemeMapStaticDataIntegrationTests {

    private static final String THEMES = "/data/london-lsoa-themes.json";

    @Autowired
    private Environment environment;
    @Autowired
    private ObjectMapper mapper;

    private JsonNode themes;
    private HttpResponse<byte[]> plain;

    private HttpResponse<byte[]> send(String method, String path, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port") + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        for (int i = 0; i < headers.length; i += 2) builder.header(headers[i], headers[i + 1]);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        }
    }

    @BeforeAll
    void fetchOnce() throws Exception {
        plain = send("GET", THEMES);
        themes = mapper.readTree(plain.body());
    }

    // ---- 응답 형식 ------------------------------------------------------------------

    @Test
    void themeFileIsPublicJsonWithoutLogin() {
        assertEquals(200, plain.statusCode());
        assertTrue(plain.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
                plain.headers().firstValue("Content-Type").orElse("(없음)"));
        assertTrue(plain.headers().firstValue("Set-Cookie").isEmpty(), "정적 파일은 세션을 만들지 않는다");
    }

    @Test
    void responseIsAGeoJsonFeatureCollection() {
        assertEquals("FeatureCollection", themes.path("type").asString());
        assertEquals("urn:ogc:def:crs:OGC:1.3:CRS84", themes.path("crs").path("properties").path("name").asString(), "좌표계는 경도·위도(WGS84)");
        assertTrue(themes.path("features").isArray());
        assertEquals(themes.path("metadata").path("featureCount").asInt(), themes.path("features").size());
        assertEquals(4994, themes.path("features").size());
    }

    @Test
    void everyFeatureHasPolygonGeometryAndTheFieldsTheMapReads() {
        Set<String> geometryTypes = new TreeSet<>();
        // map.html이 읽는 속성 (valueProperty, levelProperty, 이름·코드·자치구)
        String[] required = {"code", "name", "borough", "areaKm2", "population", "crimeCount",
                "safetyIncidentRate", "safetyLevel", "populationDensity", "populationLevel",
                "greenspacePercent", "greenspaceLevel", "accommodationMedianPrice", "accommodationSampleCount", "accommodationLevel"};
        for (JsonNode feature : themes.path("features")) {
            assertEquals("Feature", feature.path("type").asString());
            geometryTypes.add(feature.path("geometry").path("type").asString());
            assertTrue(feature.path("geometry").path("coordinates").isArray());
            for (String field : required) {
                assertTrue(feature.path("properties").has(field), feature.path("properties").path("code").asString() + " 에 " + field + " 없음");
            }
        }
        assertEquals(Set.of("MultiPolygon", "Polygon"), geometryTypes);
    }

    @Test
    void everyLevelIsBetween1And5OrNullOnlyForAccommodation() {
        int accommodationNulls = 0;
        for (JsonNode feature : themes.path("features")) {
            JsonNode p = feature.path("properties");
            for (String level : new String[]{"safetyLevel", "populationLevel", "greenspaceLevel"}) {
                assertTrue(p.path(level).isInt() && p.path(level).asInt() >= 1 && p.path(level).asInt() <= 5,
                        p.path("code").asString() + " " + level + "=" + p.path(level));
            }
            JsonNode accommodation = p.path("accommodationLevel");
            if (accommodation.isNull()) accommodationNulls++;
            else assertTrue(accommodation.asInt() >= 1 && accommodation.asInt() <= 5);
            // 가격 표본이 5건 미만이면 가격·등급이 함께 비어 있어야 한다 (metadata.minimumSampleCount)
            assertEquals(accommodation.isNull(), p.path("accommodationMedianPrice").isNull(), p.path("code").asString());
            assertEquals(accommodation.isNull(), p.path("accommodationSampleCount").asInt() < 5, p.path("code").asString());
        }
        assertEquals(4272, accommodationNulls, "숙소 가격 주제도가 비는 LSOA 수");
    }

    @Test
    void metadataCarriesLegendBreaksForAllFourThemes() {
        JsonNode indicators = themes.path("metadata").path("indicators");
        assertEquals(4, indicators.path("safety").path("breaks").size());
        assertEquals(4, indicators.path("population").path("breaks").size());
        assertEquals(4, indicators.path("accommodation").path("breaks").size());
        assertEquals(3, indicators.path("greenspace").path("breaks").size(), "녹지는 0%를 1등급으로 따로 두어 경계가 3개");
        for (String theme : new String[]{"safety", "population", "accommodation", "greenspace"}) {
            double previous = Double.NEGATIVE_INFINITY;
            for (JsonNode limit : indicators.path(theme).path("breaks")) {
                assertTrue(limit.asDouble() > previous, theme + " 경계는 오름차순");
                previous = limit.asDouble();
            }
        }
    }

    // ---- 전송 ----------------------------------------------------------------------

    @Test
    void gzipIsUsedWhenTheBrowserAsksForIt() throws Exception {
        var compressed = send("GET", THEMES, "Accept-Encoding", "gzip");
        assertEquals(200, compressed.statusCode());
        assertEquals("gzip", compressed.headers().firstValue("Content-Encoding").orElse("(없음)"),
                "5MB 파일이라 압축 전송이 꺼지면 모바일에서 느려진다");
        byte[] unzipped;
        try (var in = new GZIPInputStream(new ByteArrayInputStream(compressed.body()))) {
            unzipped = in.readAllBytes();
        }
        assertArrayEquals(plain.body(), unzipped);
        System.out.printf("QA-SIZE themes plainBytes=%d gzipBytes=%d%n", plain.body().length, compressed.body().length);
        assertTrue(compressed.body().length < plain.body().length / 2, "압축하면 절반 이하");
    }

    @Test
    void conditionalRequestReturns304() throws Exception {
        String lastModified = plain.headers().firstValue("Last-Modified").orElse(null);
        assertNotNull(lastModified, "Last-Modified 헤더가 있어야 브라우저가 다시 받지 않는다");
        var again = send("GET", THEMES, "If-Modified-Since", lastModified);
        assertEquals(304, again.statusCode());
        assertEquals(0, again.body().length);
    }

    @Test
    void headWorksAndWritesAreRejected() throws Exception {
        assertEquals(200, send("HEAD", THEMES).statusCode());
        for (String method : new String[]{"POST", "PUT", "DELETE"}) {
            int status = send(method, THEMES).statusCode();
            assertTrue(status == 403 || status == 405, method + " → " + status);
        }
    }

    // ---- 없는 파일·노출 범위 ----------------------------------------------------------

    @Test
    void missingFilesAre404() throws Exception {
        assertEquals(404, send("GET", "/data/london-lsoa-themes.geojson").statusCode());
        assertEquals(404, send("GET", "/data/E01999999.json").statusCode());
        assertEquals(404, send("GET", "/data/").statusCode());
    }

    @Test
    void rawListingFileAndConfigAreNotServed() throws Exception {
        // 숙소 원본(resources/data)은 static 밖에 있어 내려받을 수 없어야 한다
        assertEquals(404, send("GET", "/data/london-airbnb-listings.json").statusCode());
        for (String path : new String[]{"/data/../application.yml", "/data/..%2f..%2fapplication.yml", "/data/%2e%2e/%2e%2e/application.yml",
                "/application.yml", "/data/..%5c..%5capplication.yml", "/db/lsoa-indicators.sql", "/.env"}) {
            var response = send("GET", path);
            assertNotEquals(200, response.statusCode(), path);
            assertFalse(new String(response.body()).contains("datasource"), path);
        }
    }

    @Test
    void exampleRankingFileIsServed() throws Exception {
        var response = send("GET", "/data/personal-ranking-example.json");
        assertEquals(200, response.statusCode());
        assertEquals(8, mapper.readTree(response.body()).path("features").size());
    }

    @Test
    void databaseBackedApisAreAbsentInMapOnlyProfile() throws Exception {
        assertEquals(404, send("GET", "/api/accommodations/search").statusCode());
        assertEquals(404, send("GET", "/api/accommodations/boroughs").statusCode());
        assertEquals(401, send("GET", "/api/accommodations/favorites").statusCode(), "찜은 프로필과 상관없이 로그인부터 요구한다");
    }
}
