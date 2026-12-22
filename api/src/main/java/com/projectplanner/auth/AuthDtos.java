package com.projectplanner.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

public final class AuthDtos {

    private static final String CODE = "The six digits the authenticator app shows, or one of the recovery codes. Each works once.";

    private AuthDtos() {
    }

    public record SignupRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(min = 8, max = 72, message = "must be between 8 and 72 characters") String password,
            @Size(max = 120) String organisationName,
            @Schema(description = "The token from an invitation link. The email has to be the invited address. Joins that organisation with the role of the invitation.")
            @Size(max = 100) String invitationToken) {
    }

    public record ForgotRequest(@NotBlank @Email @Size(max = 320) String email) {
    }

    public record ResetRequest(
            @Schema(description = "The token from the link in the mail: the part after #token=.") @NotBlank @Size(max = 100) String token,
            @NotBlank @Size(min = 8, max = 72, message = "must be between 8 and 72 characters") String password) {
    }

    public record AuthOptions(
            @Schema(description = "Whether the server sends mail. Without it there are no reset links and invitations are not mailed.") boolean mail,
            @Schema(description = "Whether signing up needs the link from an invitation mail. Without it, anyone can sign up, and a mailed invitation is only accepted with its link.") boolean inviteLinkRequired) {
    }

    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {
    }

    public record TwoFactorRequest(
            @Schema(description = "The challenge from the two_factor_required answer of the login.") @NotBlank @Size(max = 1000) String challenge,
            @Schema(description = CODE) @NotBlank @Size(max = 40) String code) {
    }

    public record TwoFactorSetupRequest(@NotBlank String password) {
    }

    public record TwoFactorConfirmation(
            @NotBlank String password,
            @Schema(description = CODE) @NotBlank @Size(max = 40) String code) {
    }

    public record TwoFactorState(
            boolean on,
            @Schema(description = "When it was turned on. Only when it is on.") Instant since,
            @Schema(description = "How many recovery codes have not been used.") long recoveryCodesLeft) {
    }

    public record TwoFactorSetup(
            @Schema(description = "The secret in base32, for an app that cannot read the QR code.") String secret,
            @Schema(description = "The otpauth:// address to show as a QR code.") String uri) {
    }

    public record RecoveryCodes(
            @Schema(description = "Ten codes that work once each. They are not shown again.") List<String> recoveryCodes) {
    }

    public record TwoFactorOn(
            @Schema(description = "The token this session goes on with. Every other session has ended.") AuthResponse session,
            @Schema(description = "Ten codes that work once each. They are not shown again.") List<String> recoveryCodes) {
    }

    public record ProfileRequest(@NotBlank @Size(max = 120) String name) {
    }

    public record PasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 72, message = "must be between 8 and 72 characters") String newPassword) {
    }

    public record UserResponse(long id, String email, String name, String handle) {
        public static UserResponse of(User user) {
            return new UserResponse(user.id, user.email, user.name, user.handle());
        }
    }

    public record AuthResponse(String token, Instant expiresAt, UserResponse user) {
    }
}
