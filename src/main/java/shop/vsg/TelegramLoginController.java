package shop.vsg;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Set;
import java.util.LinkedHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth/telegram")
class TelegramLoginController {
    private static final Logger log = LoggerFactory.getLogger(TelegramLoginController.class);
    private static final String ATTEMPT = TelegramLoginController.class.getName() + ".attempt";
    private static final Set<String> RETURN_PAGES = Set.of("account", "cart", "checkout", "orders", "staff");
    private final TelegramLogin telegram;
    private final AccountService accounts;

    TelegramLoginController(TelegramLogin telegram, AccountService accounts) {
        this.telegram = telegram;
        this.accounts = accounts;
    }

    @GetMapping
    ResponseEntity<Void> start(HttpServletRequest request, @RequestParam(defaultValue = "account") String next) {
        String returnPage = RETURN_PAGES.contains(next) ? next : "account";
        if (!telegram.configured()) return loginError(returnPage, "unavailable");
        var attempt = telegram.attempt(returnPage);
        var session = request.getSession(true);
        synchronized (session) {
            var attempts = (PendingAttempts) session.getAttribute(ATTEMPT);
            if (attempts == null) {
                attempts = new PendingAttempts();
                session.setAttribute(ATTEMPT, attempts);
            }
            attempts.add(attempt);
        }
        return ResponseEntity.status(303).location(telegram.authorizationUrl(attempt)).build();
    }

    @GetMapping("/callback")
    ResponseEntity<Void> callback(HttpServletRequest request, @RequestParam(defaultValue = "") String state,
                                  @RequestParam(defaultValue = "") String code) {
        var session = request.getSession(false);
        var pending = session == null ? null : (PendingAttempts) session.getAttribute(ATTEMPT);
        var attempt = pending == null ? null : pending.take(state);
        if (attempt == null) {
            log.info("Telegram login callback has no matching attempt (session present: {})", session != null);
            return loginError("account", "expired");
        }
        if (!attempt.expiresAt().isAfter(Instant.now())) {
            log.info("Telegram login callback expired");
            return loginError(attempt.next(), "expired");
        }
        if (code.isBlank() || !telegram.configured()) {
            log.info("Telegram login callback arrived without a usable authorization code");
            return loginError(attempt.next(), "failed");
        }
        try {
            var profile = telegram.exchange(code, attempt);
            accounts.telegramLogin(profile.subject(), profile.name(), profile.username(), profile.telegramId(), request);
            return redirect("/?page=" + attempt.next());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Telegram login exchange interrupted");
            return loginError(attempt.next(), "failed");
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | ResponseStatusException ex) {
            log.warn("Telegram login failed ({})", ex.getClass().getSimpleName());
            return loginError(attempt.next(), "failed");
        }
    }

    private static class PendingAttempts {
        private final LinkedHashMap<String, TelegramLogin.Attempt> attempts = new LinkedHashMap<>();

        synchronized void add(TelegramLogin.Attempt attempt) {
            Instant now = Instant.now();
            attempts.values().removeIf(previous -> !previous.expiresAt().isAfter(now));
            if (attempts.size() >= 8) attempts.pollFirstEntry();
            attempts.put(attempt.state(), attempt);
        }

        synchronized TelegramLogin.Attempt take(String state) {
            return attempts.remove(state);
        }
    }

    private static ResponseEntity<Void> loginError(String next, String reason) {
        return redirect("/?page=login&next=" + next + "&telegram=" + reason);
    }

    private static ResponseEntity<Void> redirect(String path) {
        return ResponseEntity.status(303).location(URI.create(path)).build();
    }
}
