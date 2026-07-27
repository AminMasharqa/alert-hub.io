package com.alerthub.common.security;

import io.jsonwebtoken.Claims;

/**
 * Locally verifies JWTs minted by the Security service. Implementations
 * hold the RSA public key (mounted from the alerthub-jwt-keys Secret) and
 * cache it; they do NOT call Security over the network on every request.
 *
 * Per ARCHITECTURE.md §3.3.2 (local verification against JWKS).
 */
public interface JwtVerifier {

    /**
     * @param token the raw JWT (no "Bearer " prefix)
     * @return parsed and validated claims
     * @throws io.jsonwebtoken.JwtException on signature failure, expiry, or malformed input
     */
    Claims verify(String token);
}
