package io.github.ssforu.pin4u.features.member.api;

import io.github.ssforu.pin4u.common.annotation.LoginUser;
import io.github.ssforu.pin4u.common.response.ApiResponse;
import io.github.ssforu.pin4u.features.member.application.MemberService;
import io.github.ssforu.pin4u.features.member.dto.MemberDtos;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@Tag(name = "Member")
@RestController
public class MemberController {
    private final MemberService service;

    public MemberController(MemberService service) {
        this.service = service;
    }

    @Operation(summary = "내 프로필 조회 (기존 주소)")
    @GetMapping({"/api/user", "/api/user/1"})
    public ApiResponse<Map<String, Object>> getUser(@LoginUser(required = true) Long me) {
        var user = service.findById(me)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "user_not_found"));
        return ApiResponse.success(Map.of("user", new MemberDtos.UserResponse(
                user.getId(), user.getNickname(), user.getPreferenceText(), user.getCreatedAt(), user.getUpdatedAt())));
    }
}
