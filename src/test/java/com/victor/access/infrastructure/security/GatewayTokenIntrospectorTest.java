package com.victor.access.infrastructure.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.victor.access.application.DeviceTokenService;
import com.victor.access.domain.model.Device;
import com.victor.access.domain.repository.DeviceCredentialRepository;
import com.victor.access.domain.repository.DeviceRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;

class GatewayTokenIntrospectorTest {
    private static final String STATIC_ADMIN = "static-admin-token-for-tests-123456789";
    private static final String ISSUER = "https://issuer.example/realms/access";
    private static final String JWKS = ISSUER + "/protocol/openid-connect/certs";
    private static final String AUDIENCE = "access-gateway";

    private DeviceCredentialRepository credentials;
    private DeviceRepository devices;
    private JwtDecoder decoder;
    private GatewayTokenIntrospector introspector;

    @BeforeEach
    void setUp() {
        credentials = mock(DeviceCredentialRepository.class);
        devices = mock(DeviceRepository.class);
        decoder = mock(JwtDecoder.class);
        introspector = new GatewayTokenIntrospector(credentials, devices, new DeviceTokenService(),
                STATIC_ADMIN, true, ISSUER, JWKS, AUDIENCE, decoder);
    }

    @Test
    void authenticatesAdminJwtWithExpectedAudienceAndRealmRole() {
        when(decoder.decode("signed.jwt.token")).thenReturn(jwt("alice", AUDIENCE, true));

        var principal = introspector.introspect("signed.jwt.token");

        assertEquals("alice", principal.getName());
        assertEquals(List.of("ROLE_ADMIN"), principal.getAuthorities().stream()
                .map(authority -> authority.getAuthority()).toList());
    }

    @Test
    void rejectsJwtWithoutAdminRoleExpectedAudienceOrSubject() {
        when(decoder.decode("no-role")).thenReturn(jwt("alice", AUDIENCE, false));
        when(decoder.decode("wrong-audience")).thenReturn(jwt("alice", "other-service", true));
        when(decoder.decode("no-subject")).thenReturn(jwt(null, AUDIENCE, true));
        when(decoder.decode("blank-subject")).thenReturn(jwt("  ", AUDIENCE, true));

        for (String token : List.of("no-role", "wrong-audience", "no-subject", "blank-subject")) {
            assertThrows(BadOpaqueTokenException.class, () -> introspector.introspect(token), token);
        }
    }

    @Test
    void rejectsJwtWhenDecoderFailsIssuerOrExpiryValidation() {
        when(decoder.decode("wrong-issuer")).thenThrow(new JwtException("Invalid issuer"));
        when(decoder.decode("expired")).thenThrow(new JwtException("Expired JWT"));

        assertThrows(BadOpaqueTokenException.class, () -> introspector.introspect("wrong-issuer"));
        assertThrows(BadOpaqueTokenException.class, () -> introspector.introspect("expired"));
    }

    @Test
    void neverAcceptsStaticAdminTokenInOidcMode() {
        when(decoder.decode(STATIC_ADMIN)).thenThrow(new JwtException("Not a JWT"));

        assertThrows(BadOpaqueTokenException.class, () -> introspector.introspect(STATIC_ADMIN));
    }

    @Test
    void deviceCredentialWithTwoDotsKeepsDeviceRole() {
        UUID id = UUID.randomUUID();
        String token = "legacy.device.key";
        when(credentials.findDeviceIdByTokenHash(any(byte[].class))).thenReturn(Optional.of(id));
        when(devices.findById(id)).thenReturn(Optional.of(
                new Device(id, "serial", "Entrance", true, Instant.now())));

        var principal = introspector.introspect(token);

        assertEquals(id.toString(), principal.getName());
        assertEquals(List.of("ROLE_DEVICE"), principal.getAuthorities().stream()
                .map(authority -> authority.getAuthority()).toList());
        verify(decoder, never()).decode(any());
    }

    @Test
    void rejectsInactiveDeviceWithoutFallingBackToJwt() {
        UUID id = UUID.randomUUID();
        when(credentials.findDeviceIdByTokenHash(any(byte[].class))).thenReturn(Optional.of(id));
        when(devices.findById(id)).thenReturn(Optional.of(
                new Device(id, "serial", "Entrance", false, Instant.now())));

        assertThrows(BadOpaqueTokenException.class, () -> introspector.introspect("legacy.device.key"));
        verify(decoder, never()).decode(any());
    }

    @Test
    void requiresOidcConfigurationWhenEnabled() {
        for (int blankField = 0; blankField < 3; blankField++) {
            String issuer = blankField == 0 ? "" : ISSUER;
            String jwks = blankField == 1 ? "" : JWKS;
            String audience = blankField == 2 ? "" : AUDIENCE;
            assertThrows(IllegalArgumentException.class,
                    () -> new GatewayTokenIntrospector(credentials, devices, new DeviceTokenService(),
                            STATIC_ADMIN, true, issuer, jwks, audience, decoder));
        }
    }

    private Jwt jwt(String subject, String audience, boolean adminRole) {
        var builder = Jwt.withTokenValue("signed.jwt.token")
                .header("alg", "RS256")
                .claim("aud", List.of(audience))
                .claim("realm_access", Map.of("roles", adminRole
                        ? List.of("access-admin") : List.of("other-role")));
        if (subject != null) {
            builder.claim("sub", subject);
        }
        return builder.build();
    }
}
