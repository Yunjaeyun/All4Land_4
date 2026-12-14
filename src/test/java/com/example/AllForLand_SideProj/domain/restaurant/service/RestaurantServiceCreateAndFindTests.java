package com.example.AllForLand_SideProj.domain.restaurant.service;

import com.example.AllForLand_SideProj.domain.restaurant.dto.RestaurantCreateRequest;
import com.example.AllForLand_SideProj.domain.restaurant.dto.RestaurantResponse;
import com.example.AllForLand_SideProj.domain.restaurant.entity.Restaurant;
import com.example.AllForLand_SideProj.domain.restaurant.repository.RestaurantRepository;
import com.example.AllForLand_SideProj.domain.safetyzone.entity.SafetyZone;
import com.example.AllForLand_SideProj.domain.safetyzone.repository.SafetyZoneRepository;
import com.example.AllForLand_SideProj.domain.user.entity.User;
import com.example.AllForLand_SideProj.domain.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.mock;
/**
 * [테스트 보고서] 단위 테스트(화이트박스) — RestaurantService의 등록·조회.
 * 기존 RestaurantServiceTests는 삭제 권한만 다루므로, 등록(정리·반올림·LSOA 확인·사용자 확인)과
 * 조회(scope=all/mine, mine 표시)를 저장소를 가짜(Mockito)로 바꿔 검증한다. DB·서버 없이 돈다.
 * docs/testing/test-report.md
 */
class RestaurantServiceCreateAndFindTests {

    private final RestaurantRepository restaurantRepository = mock(RestaurantRepository.class);
    private final SafetyZoneRepository safetyZoneRepository = mock(SafetyZoneRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final RestaurantService service =
    		new RestaurantService(restaurantRepository, safetyZoneRepository, userRepository, mock(RestaurantPhotoStorage.class));

    private final User owner = User.builder().loginId("owner").nickname("주인").build();
    private final SafetyZone zone = SafetyZone.builder().lsoaCode("E01000001").lsoaName("City of London 001A").safetyLevel(2).build();

    private static RestaurantCreateRequest request(String name, String address, String lat, String lng, String cuisine, String rating) {
        return new RestaurantCreateRequest(name, address, new BigDecimal(lat), new BigDecimal(lng), cuisine,
                rating == null ? null : new BigDecimal(rating));
    }

    private Restaurant saved() {
        var captor = ArgumentCaptor.forClass(Restaurant.class);
        verify(restaurantRepository).save(captor.capture());
        return captor.getValue();
    }

    private void loggedInOwnerInsideLondon() {
        when(userRepository.findByLoginId("owner")).thenReturn(Optional.of(owner));
        when(safetyZoneRepository.findCovering(anyDouble(), anyDouble())).thenReturn(Optional.of(zone));
        when(restaurantRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void createStripsTextRoundsNumbersAndLinksOwnerAndZone() {
        loggedInOwnerInsideLondon();

        RestaurantResponse response = service.create(
                request("  Dishoom  ", "  7 Boundary St  ", "51.5241234567", "-0.0771234567", "  Indian ", "4.555"), "owner");

        Restaurant restaurant = saved();
        assertEquals("Dishoom", restaurant.getName());
        assertEquals("7 Boundary St", restaurant.getAddress());
        assertEquals("Indian", restaurant.getCuisineType());
        // 위도·경도는 소수 8자리(HALF_UP), 평점은 2자리(HALF_UP) — DB 컬럼 scale과 같다
        assertEquals(new BigDecimal("51.52412346"), restaurant.getLatitude());
        assertEquals(new BigDecimal("-0.07712346"), restaurant.getLongitude());
        assertEquals(new BigDecimal("4.56"), restaurant.getRating());
        assertSame(owner, restaurant.getUser());
        assertSame(zone, restaurant.getSafetyZone());
        // LSOA 검색은 (경도, 위도) 순서로, 반올림한 값으로 한다
        verify(safetyZoneRepository).findCovering(-0.07712346, 51.52412346);

        assertTrue(response.mine(), "등록한 사람에게는 mine=true");
        assertEquals("주인", response.authorNickname());
        assertEquals("City of London 001A", response.lsoaName());
        assertEquals(2, response.safetyLevel());
    }

    @Test
    void blankCuisineAndMissingRatingAreStoredAsNull() {
        loggedInOwnerInsideLondon();

        service.create(request("Dishoom", "Shoreditch", "51.5", "-0.07", "   ", null), "owner");

        Restaurant restaurant = saved();
        assertNull(restaurant.getCuisineType());
        assertNull(restaurant.getRating());
    }

    @Test
    void ratingBoundaryValuesAreKept() {
        loggedInOwnerInsideLondon();
        service.create(request("A", "addr", "51.5", "-0.1", null, "0"), "owner");
        assertEquals(new BigDecimal("0.00"), saved().getRating());

        reset(restaurantRepository);
        when(restaurantRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        service.create(request("B", "addr", "51.5", "-0.1", null, "5.0"), "owner");
        assertEquals(new BigDecimal("5.00"), saved().getRating());
    }

    @Test
    void locationOutsideLondonLsoaIsRejectedWithoutSaving() {
        when(userRepository.findByLoginId("owner")).thenReturn(Optional.of(owner));
        when(safetyZoneRepository.findCovering(anyDouble(), anyDouble())).thenReturn(Optional.empty());

        var error = assertThrows(IllegalArgumentException.class,
                () -> service.create(request("Le Bistro", "Paris", "48.8566", "2.3522", null, null), "owner"));

        assertTrue(error.getMessage().contains("LSOA"));
        verify(restaurantRepository, never()).save(any());
    }

    @Test
    void unknownLoginIdIsRejectedBeforeLookingUpTheZone() {
        when(userRepository.findByLoginId("ghost")).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class,
                () -> service.create(request("A", "addr", "51.5", "-0.1", null, null), "ghost"));

        verifyNoInteractions(safetyZoneRepository);
        verify(restaurantRepository, never()).save(any());
    }

    @Test
    void findAllUsesTheRightQueryForEachScopeAndMarksOnlyOwnRestaurants() {
        User other = User.builder().loginId("other").nickname("남").build();
        Restaurant mine = Restaurant.builder().id(2L).name("Mine").safetyZone(zone).user(owner).build();
        Restaurant theirs = Restaurant.builder().id(1L).name("Theirs").safetyZone(zone).user(other).build();
        Restaurant orphan = Restaurant.builder().id(0L).name("Orphan").safetyZone(zone).build();
        when(restaurantRepository.findAllByOrderByIdDesc()).thenReturn(List.of(mine, theirs, orphan));
        when(restaurantRepository.findAllByUserLoginIdOrderByIdDesc("owner")).thenReturn(List.of(mine));

        List<RestaurantResponse> all = service.findAll("owner", false);
        assertEquals(List.of(true, false, false), all.stream().map(RestaurantResponse::mine).toList());
        assertNull(all.get(2).authorNickname(), "등록자 없는(로그인 기능 전) 맛집은 닉네임이 null");

        List<RestaurantResponse> onlyMine = service.findAll("owner", true);
        assertEquals(List.of("Mine"), onlyMine.stream().map(RestaurantResponse::name).toList());

        // 비로그인 전체 목록: 아무것도 mine이 아니다
        assertTrue(service.findAll(null, false).stream().noneMatch(RestaurantResponse::mine));
        verify(restaurantRepository, never()).findAllByUserLoginIdOrderByIdDesc(isNull());
    }

    /**
     * [결함 R-1 수정 후] 보이지 않는 글자만 있는 이름은 요청 검증(@Pattern, RestaurantCreateRequestValidationTests)에서 400으로 막힌다.
     * 서비스는 검증을 통과한 값을 그대로 정리(strip)만 한다 — 한글·이모지 이름과 보이지 않는 글자가 섞인 이름은 그대로 저장된다.
     */
    @Test
    void r1_visibleNamesWithEmojiAreStoredAsIs() {
        loggedInOwnerInsideLondon();

        service.create(request("  🍜 라멘 Bar  ", "\u200B런던 1\u00A0", "51.5", "-0.1", null, null), "owner");

        Restaurant restaurant = saved();
        assertEquals("🍜 라멘 Bar", restaurant.getName());
        assertEquals("\u200B런던 1\u00A0", restaurant.getAddress(), "strip()은 Character.isWhitespace 기준이라 U+200B·U+00A0은 남는다");
    }

    /**
     * [결함 R-2 수정 후] 위도·경도는 요청 검증에서 소수 30자리까지만 들어온다(@Digits). 그 상한 값도 서비스 반올림은 즉시 끝난다.
     * 1E-999999999 같은 값은 검증에서 400이고, 혹시 빠져나와도 GlobalExceptionHandler가 ArithmeticException을 400으로 바꾼다.
     */
    @Test
    void r2_longestAllowedFractionIsRoundedQuickly() {
        loggedInOwnerInsideLondon();

        long start = System.nanoTime();
        service.create(request("A", "addr", "51.123456785000000000000000000001", "-0.000000000000000000000000000001", null, "4.55"),
                "owner");
        long millis = (System.nanoTime() - start) / 1_000_000;

        Restaurant restaurant = saved();
        assertEquals(new BigDecimal("51.12345679"), restaurant.getLatitude());
        assertEquals(new BigDecimal("0E-8"), restaurant.getLongitude());
        assertEquals(new BigDecimal("4.55"), restaurant.getRating());
        assertTrue(millis < 1_000, "소수 30자리 반올림은 즉시 끝난다: " + millis + " ms");
    }
}
