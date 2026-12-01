package shop.vsg;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class TelegramLogin {
    private static final Logger log = LoggerFactory.getLogger(TelegramLogin.class);
    private static final Duration KEY_CACHE_TTL = Duration.ofMinutes(5);
    private static final String ISSUER = "https://oauth.telegram.org";
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private final SecureRandom random = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private JsonNode cachedKeys;
    private Instant keysExpireAt = Instant.EPOCH;

    TelegramLogin(ObjectMapper json,
                  @Value("${TELEGRAM_LOGIN_CLIENT_ID:}") String clientId,
                  @Value("${TELEGRAM_LOGIN_CLIENT_SECRET:}") String clientSecret,
                  @Value("${TELEGRAM_LOGIN_REDIRECT_URI:}") String redirectUri) {
        this.json = json;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
    }

    record Attempt(String state, String verifier, String nonce, String next, Instant expiresAt) {}
    record Profile(String subject, String name, String username, Long telegramId) {}

    boolean configured() {
        if (!clientId.matches("[0-9]+") || clientSecret.isBlank()) return false;
        try {
            URI uri = URI.create(redirectUri);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                && uri.getUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && "/api/auth/telegram/callback".equals(uri.getPath());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    Attempt attempt(String next) {
        return new Attempt(randomToken(), randomToken(), randomToken(), next, Instant.now().plusSeconds(600));
    }

    URI authorizationUrl(Attempt attempt) {
        return URI.create(ISSUER + "/auth?" + form(Map.of(
            "client_id", clientId, "redirect_uri", redirectUri, "response_type", "code",
            "scope", "openid profile", "state", attempt.state(), "nonce", attempt.nonce(),
            "code_challenge", challenge(attempt.verifier()), "code_challenge_method", "S256")));
    }

    Profile exchange(String code, Attempt attempt) throws IOException, GeneralSecurityException, InterruptedException {
        String credentials = Base64.getEncoder().encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(URI.create(ISSUER + "/token")).timeout(Duration.ofSeconds(10))
            .header("Authorization", "Basic " + credentials)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form(Map.of(
                "grant_type", "authorization_code", "code", code, "client_id", clientId,
                "redirect_uri", redirectUri, "code_verifier", attempt.verifier())))).build();
        String token = fetchJson(request, "token exchange").path("id_token").asText();
        JsonNode header = tokenHeader(token);
        return verify(token, signingKeys(header.path("kid").asText()), attempt.nonce());
    }

    private synchronized JsonNode signingKeys(String kid) throws IOException, InterruptedException {
        if (cachedKeys != null && keysExpireAt.isAfter(Instant.now()) && matchingKey(cachedKeys, kid) != null) {
            return cachedKeys;
        }
        var request = HttpRequest.newBuilder(URI.create(ISSUER + "/.well-known/jwks.json"))
            .timeout(Duration.ofSeconds(10)).build();
        JsonNode keys = fetchJson(request, "signing keys").path("keys");
        if (!keys.isArray() || keys.isEmpty()) throw new IOException("Telegram signing key list is empty");
        cachedKeys = keys;
        keysExpireAt = Instant.now().plus(KEY_CACHE_TTL);
        return keys;
    }

    private JsonNode tokenHeader(String token) throws IOException, GeneralSecurityException {
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) throw invalidToken();
        JsonNode header = json.readTree(DECODER.decode(parts[0]));
        if (header == null || !"RS256".equals(header.path("alg").asText()) || header.has("crit")
            || header.path("kid").asText().isEmpty()) throw invalidToken();
        return header;
    }

    private static JsonNode matchingKey(JsonNode keys, String kid) {
        for (JsonNode candidate : keys) {
            if (kid.equals(candidate.path("kid").asText()) && "RSA".equals(candidate.path("kty").asText())) {
                return candidate;
            }
        }
        return null;
    }

    Profile verify(String token, JsonNode keys, String nonce) throws IOException, GeneralSecurityException {
        JsonNode header = tokenHeader(token);
        String[] parts = token.split("\\.", -1);
        JsonNode key = matchingKey(keys, header.path("kid").asText());
        if (key == null) throw invalidToken();
        var modulus = new BigInteger(1, DECODER.decode(key.path("n").asText()));
        var exponent = new BigInteger(1, DECODER.decode(key.path("e").asText()));
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent)));
        signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        if (!signature.verify(DECODER.decode(parts[2]))) throw invalidToken();

        JsonNode claims = json.readTree(DECODER.decode(parts[1]));
        if (claims == null || !claims.isObject()) throw invalidToken();
        long now = Instant.now().getEpochSecond();
        long issued = claims.path("iat").asLong(0);
        String subject = claims.path("sub").asText();
        JsonNode audience = claims.path("aud");
        boolean matchesAudience = audience.isArray()
            ? audience.size() == 1 && clientId.equals(audience.get(0).asText())
            : clientId.equals(audience.asText());
        if (!ISSUER.equals(claims.path("iss").asText()) || !matchesAudience
            || !nonce.equals(claims.path("nonce").asText()) || issued <= 0 || issued > now + 60
            || claims.path("exp").asLong(0) <= now || claims.path("nbf").asLong(0) > now
            || !claims.path("sub").isTextual() || subject.isBlank() || subject.length() > 255) {
            throw invalidToken();
        }

        String username = claims.path("preferred_username").asText();
        if (!username.matches("[A-Za-z0-9_]{1,64}")) username = null;
        String name = claims.path("name").asText().replace("\u0000", "").strip();
        if (name.isEmpty()) name = username == null ? "Покупатель Telegram" : username;
        name = name.substring(0, name.offsetByCodePoints(0, Math.min(100, name.codePointCount(0, name.length()))));
        var id = claims.path("id");
        Long telegramId = id.isIntegralNumber() && id.canConvertToLong() && id.longValue() > 0 ? id.longValue() : null;
        return new Profile(subject, name, username, telegramId);
    }

    private JsonNode fetchJson(HttpRequest request, String stage) throws IOException, InterruptedException {
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                log.warn("Telegram login {} rejected with HTTP {}", stage, response.statusCode());
                throw new IOException("Telegram rejected the request");
            }
            JsonNode document = json.readTree(response.body());
            if (document == null || !document.isObject()) throw new IOException("Invalid Telegram response");
            return document;
        } catch (IOException ex) {
            log.warn("Telegram login {} failed ({})", stage, ex.getClass().getSimpleName());
            throw ex;
        }
    }

    private String randomToken() {
        byte[] data = new byte[32];
        random.nextBytes(data);
        return BASE64_URL.encodeToString(data);
    }

    private static String challenge(String verifier) {
        try {
            return BASE64_URL.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String form(Map<String, String> parameters) {
        return parameters.entrySet().stream()
            .map(entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
    }

    private static GeneralSecurityException invalidToken() {
        return new GeneralSecurityException("Invalid Telegram ID token");
    }
}
