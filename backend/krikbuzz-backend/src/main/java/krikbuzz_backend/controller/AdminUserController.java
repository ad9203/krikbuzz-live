package krikbuzz_backend.controller;

import krikbuzz_backend.dto.RoleChangeResponse;
import krikbuzz_backend.dto.UserResponse;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.service.AdminUserService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/users")
@PreAuthorize("hasRole('ADMIN')")
public class AdminUserController {

    private final AdminUserService adminUserService;

    public AdminUserController(AdminUserService adminUserService) {
        this.adminUserService = adminUserService;
    }

    @GetMapping
    public List<UserResponse> listUsers() {
        return adminUserService.listUsers();
    }

    @PostMapping("/{userId}/promote")
    public RoleChangeResponse promoteToAdmin(
            @PathVariable Long userId,
            @AuthenticationPrincipal AuthenticatedUser actor) {
        return adminUserService.promoteToAdmin(userId, actor);
    }

    @PostMapping("/{userId}/demote")
    public RoleChangeResponse demoteToFan(
            @PathVariable Long userId,
            @AuthenticationPrincipal AuthenticatedUser actor) {
        return adminUserService.demoteToFan(userId, actor);
    }
}
