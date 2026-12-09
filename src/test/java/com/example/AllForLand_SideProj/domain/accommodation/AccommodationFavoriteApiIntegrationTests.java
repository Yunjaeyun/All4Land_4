package com.example.AllForLand_SideProj.domain.accommodation;

import com.example.AllForLand_SideProj.domain.accommodation.controller.AccommodationController;
import com.example.AllForLand_SideProj.domain.accommodation.controller.AccommodationFavoriteController;
import com.example.AllForLand_SideProj.domain.accommodation.entity.Accommodation;
import com.example.AllForLand_SideProj.domain.accommodation.entity.AccommodationFavorite;
import com.example.AllForLand_SideProj.domain.accommodation.enums.RoomType;
import com.example.AllForLand_SideProj.domain.accommodation.repository.AccommodationFavoriteRepository;
import com.example.AllForLand_SideProj.domain.accommodation.repository.AccommodationRepository;
import com.example.AllForLand_SideProj.domain.accommodation.service.AccommodationFavoriteService;
import com.example.AllForLand_SideProj.domain.accommodation.service.AccommodationService;
import com.example.AllForLand_SideProj.domain.safetyzone.entity.SafetyZone;
import com.example.AllForLand_SideProj.domain.user.entity.User;
import com.example.AllForLand_SideProj.domain.user.repository.UserRepository;
import com.example.AllForLand_SideProj.global.config.SecurityConfig;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

import static com.example.AllForLand_SideProj.qa.QaWebSupport.session;
import static com.example.AllForLand_SideProj.qa.QaWebSupport.withCsrf;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [QA 1차] 통합 테스트 + 보안 테스트 — 숙소 찜 API.
 *
 * 실제 SecurityConfig + AccommodationFavoriteController + 실제 AccommodationFavoriteService + GlobalExceptionHandler를
 * MockMvc로 묶고, DB(저장소 3개)만 메모리 Map으로 바꿨다. 서버·Docker·DB 없이 돈다.
 *
 * 준비 데이터: 숙소 1번 "Camden · 전체 집 · 침실 1개"(120.00), 2번 "Hackney · 개인실 · 침실 1개"(60.00),
 * 3번 "Newham · 공용실 · 스튜디오"(25.00). 사용자 alice, bob은 있고 ghost는 DB에 없다.
 * docs/testing/qa-report-1209.md
 */
@WebMvcTest(controllers = {AccommodationFavoriteController.class, AccommodationController.class})
@Import({SecurityConfig.class, AccommodationFavoriteService.class, AccommodationService.class})
class AccommodationFavoriteApiIntegrationTests {

    private static final String FAVORITES = "/api/accommodations/favorites";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AccommodationFavoriteRepository favoriteRepository;
    @MockitoBean
    private AccommodationRepository accommodationRepository;
    @MockitoBean
    private UserRepository userRepository;

    private final Map<Long, Accommodation> accommodations = new ConcurrentSkipListMap<>();
    private final Map<Long, AccommodationFavorite> favorites = new ConcurrentSkipListMap<>();
    private final AtomicLong favoriteIds = new AtomicLong();

    private static String path(Object id) {
        return "/api/accommodations/" + id + "/favorite";
    }

    private Accommodation accommodation(long id, String name, RoomType type, String price, int bedrooms) {
        Accommodation a = Accommodation.builder()
                .name(name).roomType(type).priceTotal(new BigDecimal(price))
                .latitude(new BigDecimal("51.5")).longitude(new BigDecimal("-0.1"))
                .maxGuests(2).bedrooms(bedrooms).isSuperhost(false)
                .safetyZone(SafetyZone.builder().lsoaCode("E0100000" + id).lsoaName("Camden 00" + id + "A").safetyLevel(2).build())
                .build();
        ReflectionTestUtils.setField(a, "id", id);
        accommodations.put(id, a);
        return a;
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void fakeDb() {
        accommodation(1, "Camden · 전체 집 · 침실 1개", RoomType.ENTIRE_HOME, "120.00", 1);
        accommodation(2, "Hackney · 개인실 · 침실 1개", RoomType.PRIVATE_ROOM, "60.00", 1);
        accommodation(3, "Newham · 공용실 · 스튜디오", RoomType.SHARED_ROOM, "25.00", 0);

        when(userRepository.findByLoginId(anyString())).thenAnswer(inv -> {
            String loginId = inv.getArgument(0);
            return "ghost".equals(loginId) ? Optional.empty()
                    : Optional.of(User.builder().loginId(loginId).nickname("닉-" + loginId).build());
        });
        when(accommodationRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(accommodations.get((Long) inv.getArgument(0))));
        when(accommodationRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(List.copyOf(accommodations.values()), inv.getArgument(1), accommodations.size()));

        when(favoriteRepository.save(any())).thenAnswer(inv -> {
            AccommodationFavorite f = inv.getArgument(0);
            ReflectionTestUtils.setField(f, "id", favoriteIds.incrementAndGet());
            favorites.put(f.getId(), f);
            return f;
        });
        when(favoriteRepository.findByUserLoginIdAndAccommodationId(anyString(), anyLong())).thenAnswer(inv ->
                favorites.values().stream()
                        .filter(f -> f.getUser().getLoginId().equals(inv.getArgument(0))
                                && f.getAccommodation().getId().equals(inv.getArgument(1)))
                        .findFirst());
        when(favoriteRepository.findAllByUserLoginIdOrderByIdDesc(anyString())).thenAnswer(inv ->
                favorites.values().stream()
                        .filter(f -> f.getUser().getLoginId().equals(inv.getArgument(0)))
                        .sorted((a, b) -> Long.compare(b.getId(), a.getId())).toList());
        when(favoriteRepository.findFavoritedIds(anyString(), anyCollection())).thenAnswer(inv ->
                favorites.values().stream()
                        .filter(f -> f.getUser().getLoginId().equals(inv.getArgument(0)))
                        .map(f -> f.getAccommodation().getId())
                        .filter(id -> ((Collection<Long>) inv.getArgument(1)).contains(id)).toList());
        doAnswer(inv -> favorites.remove(((AccommodationFavorite) inv.getArgument(0)).getId()))
                .when(favoriteRepository).delete(any());
    }

    private long favoriteCount(String loginId) {
        return favorites.values().stream().filter(f -> f.getUser().getLoginId().equals(loginId)).count();
    }

    // ---- 로그인·CSRF ------------------------------------------------------------

    @Test
    void anonymousGets401OnEveryFavoriteEndpointEvenWithCsrfToken() throws Exception {
        MockHttpSession anonymous = session(null);
        mvc.perform(get(FAVORITES).session(anonymous)).andExpect(status().isUnauthorized());
        mvc.perform(withCsrf(post(path(1))).session(anonymous)).andExpect(status().isUnauthorized());
        mvc.perform(withCsrf(delete(path(1))).session(anonymous)).andExpect(status().isUnauthorized());
        assertTrue(favorites.isEmpty());
    }

    @Test
    void loggedInWritesWithoutOrWithWrongCsrfTokenAre403() throws Exception {
        MockHttpSession alice = session("alice");
        mvc.perform(withCsrf(post(path(1))).session(alice)).andExpect(status().isCreated());

        mvc.perform(post(path(2)).session(alice)).andExpect(status().isForbidden());
        mvc.perform(delete(path(1)).session(alice)).andExpect(status().isForbidden());
        mvc.perform(post(path(2)).session(alice).header("X-CSRF-TOKEN", "wrong")).andExpect(status().isForbidden());
        mvc.perform(delete(path(1)).session(alice).header("X-CSRF-TOKEN", "wrong")).andExpect(status().isForbidden());

        assertEquals(1, favoriteCount("alice"), "CSRF 토큰이 없으면 아무것도 바뀌지 않는다");
    }

    // ---- 기능 흐름 ---------------------------------------------------------------

    @Test
    void addListRemoveFlow() throws Exception {
        MockHttpSession alice = session("alice");
        mvc.perform(get(FAVORITES).session(alice)).andExpect(status().isOk()).andExpect(jsonPath("$", Matchers.hasSize(0)));

        mvc.perform(withCsrf(post(path(1))).session(alice)).andExpect(status().isCreated()).andExpect(content().string(""));
        mvc.perform(withCsrf(post(path(3))).session(alice)).andExpect(status().isCreated());

        // 최근에 찜한 것부터, 모두 favorited=true
        mvc.perform(get(FAVORITES).session(alice))
                .andExpect(jsonPath("$[*].id", Matchers.contains(3, 1)))
                .andExpect(jsonPath("$[*].favorited", Matchers.contains(true, true)))
                .andExpect(jsonPath("$[0].name").value("Newham · 공용실 · 스튜디오"))
                .andExpect(jsonPath("$[0].priceTotal").value(25.00))
                .andExpect(jsonPath("$[0].lsoaCode").value("E01000003"))
                .andExpect(jsonPath("$[0].safetyLevel").value(2));

        mvc.perform(withCsrf(delete(path(3))).session(alice)).andExpect(status().isNoContent());
        mvc.perform(get(FAVORITES).session(alice)).andExpect(jsonPath("$[*].id", Matchers.contains(1)));

        mvc.perform(withCsrf(delete(path(1))).session(alice)).andExpect(status().isNoContent());
        mvc.perform(get(FAVORITES).session(alice)).andExpect(jsonPath("$", Matchers.hasSize(0)));
    }

    @Test
    void addingTheSameAccommodationTwiceKeepsOneFavorite() throws Exception {
        MockHttpSession alice = session("alice");
        for (int i = 0; i < 3; i++) {
            mvc.perform(withCsrf(post(path(1))).session(alice)).andExpect(status().isCreated());
        }
        assertEquals(1, favoriteCount("alice"), "같은 숙소를 3번 찜해도 1건");
        mvc.perform(get(FAVORITES).session(alice)).andExpect(jsonPath("$", Matchers.hasSize(1)));
    }

    @Test
    void removingSomethingNotFavoritedIsStill204() throws Exception {
        MockHttpSession alice = session("alice");
        mvc.perform(withCsrf(delete(path(2))).session(alice)).andExpect(status().isNoContent());
        mvc.perform(withCsrf(delete(path(999_999))).session(alice)).andExpect(status().isNoContent());
        mvc.perform(withCsrf(post(path(2))).session(alice)).andExpect(status().isCreated());
        mvc.perform(withCsrf(delete(path(2))).session(alice)).andExpect(status().isNoContent());
        mvc.perform(withCsrf(delete(path(2))).session(alice)).andExpect(status().isNoContent());
        assertEquals(0, favoriteCount("alice"));
    }

    // ---- 없는 숙소·이상한 ID ---------------------------------------------------------

    @Test
    void unknownAccommodationIdsAre404WithMessage() throws Exception {
        MockHttpSession alice = session("alice");
        for (String id : new String[]{"999999", "0", "-1", "9223372036854775807"}) {
            mvc.perform(withCsrf(post(path(id))).session(alice))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.message").value("숙소를 찾을 수 없습니다."));
        }
        assertTrue(favorites.isEmpty());
    }

    @Test
    void nonNumericOrOverflowingIdsAre400() throws Exception {
        MockHttpSession alice = session("alice");
        for (String id : new String[]{"abc", "1.5", "9223372036854775808", "1e3", "1 OR 1=1", "1;DROP"}) {
            mvc.perform(withCsrf(post(path(id))).session(alice)).andExpect(status().isBadRequest());
            mvc.perform(withCsrf(delete(path(id))).session(alice)).andExpect(status().isBadRequest());
        }
        assertTrue(favorites.isEmpty());
    }

    /** 현재 동작 기록(관찰): Spring의 숫자 변환이 16진수·전각 숫자·+부호를 받아 준다. 모두 숙소 1번으로 처리된다. 해는 없다. */
    @Test
    void lenientNumericIdFormsResolveToTheSameAccommodation_currentBehavior() throws Exception {
        MockHttpSession alice = session("alice");
        java.util.Map<String, Integer> statuses = new java.util.LinkedHashMap<>();
        for (String id : new String[]{"0x1", "１", "+1", "#1", "01"}) {
            statuses.put(id, mvc.perform(withCsrf(post("/api/accommodations/{id}/favorite", id)).session(alice))
                    .andReturn().getResponse().getStatus());
        }
        assertEquals(java.util.Map.of("0x1", 201, "１", 201, "+1", 201, "#1", 201, "01", 201), statuses);
        assertEquals(1, favoriteCount("alice"), "표기만 다를 뿐 모두 1번 숙소");
    }

    @Test
    void sessionUserMissingFromDatabaseGets404NotServerError() throws Exception {
        mvc.perform(withCsrf(post(path(1))).session(session("ghost")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("로그인 정보를 찾을 수 없습니다."));
        mvc.perform(get(FAVORITES).session(session("ghost"))).andExpect(status().isOk()).andExpect(jsonPath("$", Matchers.hasSize(0)));
    }

    // ---- 남의 찜 ------------------------------------------------------------------

    @Test
    void usersOnlySeeAndRemoveTheirOwnFavorites() throws Exception {
        MockHttpSession alice = session("alice");
        MockHttpSession bob = session("bob");
        mvc.perform(withCsrf(post(path(1))).session(alice)).andExpect(status().isCreated());
        mvc.perform(withCsrf(post(path(2))).session(alice)).andExpect(status().isCreated());
        mvc.perform(withCsrf(post(path(2))).session(bob)).andExpect(status().isCreated());

        mvc.perform(get(FAVORITES).session(bob)).andExpect(jsonPath("$[*].id", Matchers.contains(2)));

        // bob이 alice만 찜한 1번을 해제해도 alice의 찜은 그대로다
        mvc.perform(withCsrf(delete(path(1))).session(bob)).andExpect(status().isNoContent());
        // bob이 둘 다 찜한 2번을 해제하면 bob 것만 지워진다
        mvc.perform(withCsrf(delete(path(2))).session(bob)).andExpect(status().isNoContent());

        assertEquals(2, favoriteCount("alice"), "남의 찜은 지워지지 않는다");
        assertEquals(0, favoriteCount("bob"));
        mvc.perform(get(FAVORITES).session(alice)).andExpect(jsonPath("$[*].id", Matchers.contains(2, 1)));
    }

    @Test
    void loginIdParameterCannotImpersonateAnotherUser() throws Exception {
        mvc.perform(withCsrf(post(path(1))).session(session("alice"))).andExpect(status().isCreated());

        mvc.perform(get(FAVORITES).param("loginId", "alice").session(session("bob")))
                .andExpect(jsonPath("$", Matchers.hasSize(0)));
        mvc.perform(withCsrf(delete(path(1))).param("loginId", "alice").session(session("bob"))).andExpect(status().isNoContent());
        mvc.perform(get(FAVORITES).param("loginId", "alice").session(session(null))).andExpect(status().isUnauthorized());

        assertEquals(1, favoriteCount("alice"), "세션의 사용자만 본다");
    }

    // ---- 검색 결과의 찜 표시 ---------------------------------------------------------

    @Test
    void searchMarksFavoritedOnlyForTheLoggedInUser() throws Exception {
        mvc.perform(withCsrf(post(path(2))).session(session("alice"))).andExpect(status().isCreated());

        mvc.perform(get("/api/accommodations/search").session(session("alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", Matchers.contains(1, 2, 3)))
                .andExpect(jsonPath("$.items[*].favorited", Matchers.contains(false, true, false)));
        mvc.perform(get("/api/accommodations/search").session(session("bob")))
                .andExpect(jsonPath("$.items[*].favorited", Matchers.contains(false, false, false)));
        mvc.perform(get("/api/accommodations/search").session(session(null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].favorited", Matchers.contains(false, false, false)));
    }

    // ---- 결함 재현 ----------------------------------------------------------------

    /**
     * 결함 F-1(수정됨 12-09): 찜 버튼을 빠르게 두 번 누르면 두 요청이 모두 "아직 찜 안 함"으로 보고 저장을 시도한다.
     * 늦은 쪽은 유니크 제약(uk_accommodation_favorite)에 걸려 DataIntegrityViolationException → 고치기 전에는 처리기가 없어 500이었다.
     * 고친 뒤에는 컨트롤러가 "이미 찜함"으로 보고 중복 찜과 같이 201로 답한다.
     */
    @Test
    void f1_concurrentDuplicateFavoriteIsTreatedAsAlreadyFavorited() throws Exception {
        doThrow(new DataIntegrityViolationException("uk_accommodation_favorite")).when(favoriteRepository).save(any());

        mvc.perform(withCsrf(post(path(1))).session(session("alice"))).andExpect(status().isCreated());
        // 없는 숙소는 저장까지 가지 않으므로 계속 404다(유니크 오류 처리가 다른 오류를 가리지 않는다)
        mvc.perform(withCsrf(post(path(999999))).session(session("alice"))).andExpect(status().isNotFound());
    }
}
