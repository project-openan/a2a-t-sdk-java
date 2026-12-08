package net.openan.a2at.sdk.observability;

/**
 * Diagnostic snapshot of the global OpenTelemetry installation (spec §12.4 E4).
 *
 * @param configured true when the SDK auto-config owns the global provider
 * @param reason human-readable explanation of the current state
 * @param providerOwner one of {@code "sdk"} (auto-configured), {@code "user"} (user-installed
 *     provider detected) or {@code "none"} (nothing installed/configured)
 */
public record OtelStatus(boolean configured, String reason, String providerOwner) {}
