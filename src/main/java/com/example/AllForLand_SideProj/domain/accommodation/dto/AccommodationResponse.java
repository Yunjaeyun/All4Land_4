package com.example.AllForLand_SideProj.domain.accommodation.dto;

import com.example.AllForLand_SideProj.domain.accommodation.entity.Accommodation;
import com.example.AllForLand_SideProj.domain.accommodation.enums.RoomType;
import com.example.AllForLand_SideProj.domain.safetyzone.entity.SafetyZone;

import java.math.BigDecimal;

public record AccommodationResponse(
        Long id,
        String name,
        RoomType roomType,
        BigDecimal priceTotal,
        BigDecimal latitude,
        BigDecimal longitude,
        Integer maxGuests,
        Integer bedrooms,
        BigDecimal cleanlinessScore,
        BigDecimal satisfactionScore,
        Boolean isSuperhost,
        BigDecimal distanceCityCenterKm,
        BigDecimal distanceMetroKm,
        String dayType,
        String lsoaCode,
        String lsoaName,
        Integer safetyLevel,
        Integer rank,
        boolean favorited
) {

    public static AccommodationResponse from(Accommodation a) {
        return from(a, null);
    }

    public static AccommodationResponse from(Accommodation a, Integer rank) {
        SafetyZone zone = a.getSafetyZone();
        return new AccommodationResponse(
                a.getId(), a.getName(), a.getRoomType(), a.getPriceTotal(),
                a.getLatitude(), a.getLongitude(), a.getMaxGuests(), a.getBedrooms(),
                a.getCleanlinessScore(), a.getSatisfactionScore(), a.getIsSuperhost(),
                a.getDistanceCityCenterKm(), a.getDistanceMetroKm(), a.getDayType(),
                zone == null ? null : zone.getLsoaCode(),
                zone == null ? null : zone.getLsoaName(),
                zone == null ? null : zone.getSafetyLevel(),
                rank,
                false
        );
    }

    public AccommodationResponse withFavorited(boolean favorited) {
        return new AccommodationResponse(
                id, name, roomType, priceTotal, latitude, longitude, maxGuests, bedrooms,
                cleanlinessScore, satisfactionScore, isSuperhost, distanceCityCenterKm, distanceMetroKm,
                dayType, lsoaCode, lsoaName, safetyLevel, rank, favorited
        );
    }
}