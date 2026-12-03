package com.example.AllForLand_SideProj.domain.accommodation.service;

import com.example.AllForLand_SideProj.domain.accommodation.dto.AccommodationResponse;
import com.example.AllForLand_SideProj.domain.accommodation.dto.AccommodationSearchRequest;
import com.example.AllForLand_SideProj.domain.accommodation.entity.Accommodation;
import com.example.AllForLand_SideProj.domain.accommodation.enums.RoomType;
import com.example.AllForLand_SideProj.domain.safetyzone.entity.SafetyZone;
import jakarta.persistence.criteria.*;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** GeoAgent용 숙소 검색 필터(lsoaCode, borough)와 응답 lsoaCode. */
class AccommodationLocationFilterTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private static AccommodationSearchRequest request(String lsoaCode, String borough) {
        return new AccommodationSearchRequest(null, null, null, null, null, null, null, null, null,
                null, null, null, null, lsoaCode, borough);
    }

    /** Criteria API 호출을 기록하는 가짜 JPA 메타모델. */
    @SuppressWarnings("unchecked")
    private static final class Criteria {
        final Root<Accommodation> root = mock(Root.class);
        final CriteriaQuery<?> query = mock(CriteriaQuery.class);
        final CriteriaBuilder cb = mock(CriteriaBuilder.class);
        final Join<Accommodation, SafetyZone> zone = mock(Join.class);
        final Path<Object> lsoaCode = mock(Path.class);
        final Path<String> lsoaName = mock(Path.class);
        final Expression<String> lowerName = mock(Expression.class);

        Criteria() {
            when(root.join("safetyZone", JoinType.LEFT)).thenReturn((Join) zone);
            when(zone.get("lsoaCode")).thenReturn(lsoaCode);
            when(zone.get("lsoaName")).thenReturn((Path) lsoaName);
            when(cb.lower(any())).thenReturn(lowerName);
        }

        void apply(AccommodationSearchRequest request) {
            AccommodationService.toSpecification(request).toPredicate(root, query, cb);
        }
    }

    @Test
    void lsoaCodeFilterMatchesZoneCodeExactlyAndNormalizesCase() {
        var c = new Criteria();

        c.apply(request(" e01004016 ", null));

        verify(c.cb).equal(c.lsoaCode, "E01004016");
        verify(c.cb, never()).like(any(), anyString(), anyChar());
    }

    @Test
    void boroughFilterMatchesLsoaNamePrefixCaseInsensitivelyAndEscapesWildcards() {
        var c = new Criteria();

        c.apply(request(null, " Kensington and Chelsea "));

        // LSOA 이름은 "Kensington and Chelsea 001A" 형식이라 "자치구 + 공백"으로 시작하는지 본다
        verify(c.cb).lower(c.lsoaName);
        verify(c.cb).like(c.lowerName, "kensington and chelsea %", '\\');
        verify(c.cb, never()).equal(eq(c.lsoaCode), any(Object.class));

        var wildcard = new Criteria();
        wildcard.apply(request(null, "100%_x"));
        verify(wildcard.cb).like(wildcard.lowerName, "100\\%\\_x %", '\\');
    }

    @Test
    void blankLocationFiltersAreIgnored() {
        var c = new Criteria();

        c.apply(request("  ", ""));

        verify(c.cb, never()).equal(eq(c.lsoaCode), any(Object.class));
        verify(c.cb, never()).like(any(), anyString(), anyChar());
    }

    @Test
    void lsoaCodeMustLookLikeAnLsoaCode() {
        assertTrue(validator.validate(request("E01004016", "Camden")).isEmpty());
        assertTrue(validator.validate(request("e01004016", null)).isEmpty());
        assertFalse(validator.validate(request("Camden 001A", null)).isEmpty());
        assertFalse(validator.validate(request("E0100401", null)).isEmpty());
        assertFalse(validator.validate(request(null, "x".repeat(51))).isEmpty());
    }

    @Test
    void responseCarriesLsoaCodeForMapHighlighting() {
        var zone = mock(SafetyZone.class);
        when(zone.getLsoaCode()).thenReturn("E01004016");
        when(zone.getLsoaName()).thenReturn("Southwark 029B");
        when(zone.getSafetyLevel()).thenReturn(2);
        var accommodation = Accommodation.builder()
                .safetyZone(zone)
                .name("Southwark · 개인실 · 침실 1개")
                .roomType(RoomType.PRIVATE_ROOM)
                .priceTotal(new BigDecimal("41.50"))
                .latitude(new BigDecimal("51.45"))
                .longitude(new BigDecimal("-0.07"))
                .maxGuests(2)
                .bedrooms(1)
                .isSuperhost(false)
                .build();

        var response = AccommodationResponse.from(accommodation);

        assertEquals("E01004016", response.lsoaCode());
        assertEquals("Southwark 029B", response.lsoaName());
        assertEquals("E01004016", response.withFavorited(true).lsoaCode());
    }
}
