package com.example.instagramreelai.controller;

import com.example.instagramreelai.service.PortalAuthService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/public/portal-auth")
@RequiredArgsConstructor
public class PublicPortalAuthController {

    private final PortalAuthService portalAuthService;

    @PostMapping("/request-otp")
    public ResponseEntity<?> requestOtp(@RequestBody Map<String, String> body) {
        try {
            String username = body != null ? body.get("username") : null;
            var res = portalAuthService.requestDmOtp(username);
            return ResponseEntity.ok(Map.of(
                    "status", "OTP_SENT",
                    "username", res.username(),
                    "displayName", res.displayName() != null ? res.displayName() : "",
                    "expiresInMinutes", res.expiresInMinutes(),
                    "message", "Verification code sent to @" + res.username() + " in Instagram DM!"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(422).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/verify-otp")
    public ResponseEntity<?> verifyOtp(@RequestBody Map<String, String> body) {
        try {
            String username = body != null ? body.get("username") : null;
            String code = body != null ? body.get("code") : null;
            var res = portalAuthService.verifyDmOtp(username, code);
            return ResponseEntity.ok(Map.of(
                    "token", res.token(),
                    "username", res.username(),
                    "displayName", res.displayName() != null ? res.displayName() : res.username(),
                    "profilePicUrl", res.profilePicUrl() != null ? res.profilePicUrl() : "",
                    "igsid", res.igsid(),
                    "role", "IG_USER"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
