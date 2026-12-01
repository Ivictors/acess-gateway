package com.victor.access.infrastructure.security;

import com.victor.access.application.DeviceTokenService;
import com.victor.access.domain.repository.DeviceCredentialRepository;
import com.victor.access.domain.repository.DeviceRepository;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.stereotype.Component;

@Component
public class GatewayTokenIntrospector implements OpaqueTokenIntrospector {
    private final DeviceCredentialRepository credentials;
    private final DeviceRepository devices;
    private final DeviceTokenService tokens;
    private final byte[] adminTokenHash;
    private final boolean oidcEnabled;
    private final String oidcAudience;
    private final JwtDecoder oidcDecoder;

    @Autowired
    public GatewayTokenIntrospector(DeviceCredentialRepository credentials, DeviceRepository devices,
                                   DeviceTokenService tokens,
                                   @Value("${access.security.admin-token:}") String adminToken,
                                   @Value("${access.security.oidc-enabled:false}") boolean oidcEnabled,
                                   @Value("${access.security.oidc-issuer:}") String oidcIssuer,
                                   @Value("${access.security.oidc-jwk-set-uri:}") String oidcJwkSetUri,
                                   @Value("${access.security.oidc-audience:access-gateway}") String oidcAudience) {
        this(credentials, devices, tokens, adminToken, oidcEnabled, oidcIssuer, oidcJwkSetUri,
                oidcAudience, null);
    }

    GatewayTokenIntrospector(DeviceCredentialRepository credentials, DeviceRepository devices,
                             DeviceTokenService tokens, String adminToken, boolean oidcEnabled,
                             String oidcIssuer, String oidcJwkSetUri, String oidcAudience,
                             JwtDecoder decoderForTesting) {
        if (!oidcEnabled && (adminToken.length() < 32 || adminToken.isBlank())) {
            throw new IllegalArgumentException("access.security.admin-token must have at least 32 characters");
        }
        if (oidcEnabled && (oidcIssuer.isBlank() || oidcJwkSetUri.isBlank() || oidcAudience.isBlank())) {
            throw new IllegalArgumentException("OIDC issuer, JWK set URI and audience are required");
        }
        this.credentials = credentials;
        this.devices = devices;
        this.tokens = tokens;
        this.adminTokenHash = tokens.hash(adminToken);
        this.oidcEnabled = oidcEnabled;
        this.oidcAudience = oidcAudience;
        if (oidcEnabled && decoderForTesting == null) {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(oidcJwkSetUri).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(oidcIssuer));
            this.oidcDecoder = decoder;
        } else {
            this.oidcDecoder = decoderForTesting;
        }
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        byte[] tokenHash = tokens.hash(token);
        if (!oidcEnabled && MessageDigest.isEqual(adminTokenHash, tokenHash)) {
            return new DefaultOAuth2AuthenticatedPrincipal("admin", Map.of("sub", "admin"),
                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        }
        Optional<UUID> deviceId = credentials.findDeviceIdByTokenHash(tokenHash);
        if (deviceId.isPresent()) {
            UUID id = deviceId.get();
            if (devices.findById(id).filter(device -> device.isActive()).isEmpty()) {
                throw new BadOpaqueTokenException("Invalid token");
            }
            return new DefaultOAuth2AuthenticatedPrincipal(id.toString(),
                    Map.of("sub", id.toString()),
                    List.of(new SimpleGrantedAuthority("ROLE_DEVICE")));
        }
        if (oidcEnabled) {
            return introspectOidc(token);
        }
        throw new BadOpaqueTokenException("Invalid token");
    }

    private OAuth2AuthenticatedPrincipal introspectOidc(String token) {
        try {
            Jwt jwt = oidcDecoder.decode(token);
            Object realmAccess = jwt.getClaim("realm_access");
            if (jwt.getSubject() == null || jwt.getSubject().isBlank()
                    || jwt.getAudience() == null || !jwt.getAudience().contains(oidcAudience)
                    || !(realmAccess instanceof Map<?, ?> roles)
                    || !(roles.get("roles") instanceof List<?> roleNames)
                    || !roleNames.contains("access-admin")) {
                throw new BadOpaqueTokenException("Invalid token");
            }
            return new DefaultOAuth2AuthenticatedPrincipal(jwt.getSubject(), jwt.getClaims(),
                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        } catch (JwtException exception) {
            throw new BadOpaqueTokenException("Invalid token");
        }
    }
}
