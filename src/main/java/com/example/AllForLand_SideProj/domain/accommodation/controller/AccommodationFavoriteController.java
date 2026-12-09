package com.example.AllForLand_SideProj.domain.accommodation.controller;

import com.example.AllForLand_SideProj.domain.accommodation.dto.AccommodationResponse;
import com.example.AllForLand_SideProj.domain.accommodation.service.AccommodationFavoriteService;
import com.example.AllForLand_SideProj.global.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/accommodations")
@Profile("!map-only")
@RequiredArgsConstructor
public class AccommodationFavoriteController {

    private final AccommodationFavoriteService favoriteService;

    @GetMapping("/favorites")
    public List<AccommodationResponse> favorites(Authentication authentication) {
        return favoriteService.findFavorites(requireLogin(authentication));
    }

    @PostMapping("/{id}/favorite")
    @ResponseStatus(HttpStatus.CREATED)
    public void add(@PathVariable("id") Long id, Authentication authentication) {
        try {
            favoriteService.add(requireLogin(authentication), id);
        } catch (DataIntegrityViolationException alreadyFavorited) {
            // 동시에 두 번 찜: 늦은 요청이 유니크 제약(uk_accommodation_favorite)에 걸린다 (결함 F-1).
            // 사용자와 숙소가 있는 것은 저장 전에 확인했으므로 "이미 찜함"으로 보고, 중복 찜과 같이 201로 답한다.
            // 서비스의 트랜잭션이 롤백된 뒤인 여기서 잡는다. 서비스 안에서 삼키면 커밋할 때 다시 실패한다
        }
    }

    @DeleteMapping("/{id}/favorite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable("id") Long id, Authentication authentication) {
        favoriteService.remove(requireLogin(authentication), id);
    }

    private static String requireLogin(Authentication authentication) {
        String loginId = LoginUser.loginId(authentication);
        if (loginId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return loginId;
    }
}