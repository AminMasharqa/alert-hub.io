package com.alerthub.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;

import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Default {@link JwtVerifier} — parses an RSA public key from PEM and
 * verifies incoming access tokens locally.
 *
 * The PEM string is expected via env var JWT_PUBLIC_KEY_PEM (mounted from
 * the Kubernetes Secret alerthub-jwt-keys per ARCHITECTURE.md §6.2.3).
 */
public class RsaJwtVerifier implements JwtVerifier {

    private final PublicKey publicKey;

    public RsaJwtVerifier(String pem) {
        this.publicKey = parsePem(pem);
    }

    @Override
    public Claims verify(String token) {
        Jws<Claims> jws = Jwts.parser()
                .verifyWith(publicKey)
                .build()
                .parseSignedClaims(token);
        return jws.getPayload();
    }

    private static PublicKey parsePem(String pem) {
        try {
            String base64 = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                               .replace("-----END PUBLIC KEY-----", "")
                               .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(base64);
            X509EncodedKeySpec spec = new X509EncodedKeySpec(der);
            return KeyFactory.getInstance("RSA").generatePublic(spec);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to parse RSA public key PEM", ex);
        }
    }
}
