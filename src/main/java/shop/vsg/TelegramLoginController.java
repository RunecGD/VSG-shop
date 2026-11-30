package shop.vsg;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth/telegram")
class TelegramLoginController {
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
        request.getSession(true).setAttribute(ATTEMPT, attempt);
        return ResponseEntity.status(303).location(telegram.authorizationUrl(attempt)).build();
    }

    @GetMapping("/callback")
    ResponseEntity<Void> callback(HttpServletRequest request, @RequestParam(defaultValue = "") String state,
                                  @RequestParam(defaultValue = "") String code) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(ATTEMPT) instanceof TelegramLogin.Attempt attempt)
                || !attempt.state().equals(state)) {
            return loginError("account", "failed");
        }
        session.removeAttribute(ATTEMPT);
        if (code.isBlank() || !attempt.expiresAt().isAfter(Instant.now()) || !telegram.configured()) {
            return loginError(attempt.next(), "failed");
        }
        try {
            var profile = telegram.exchange(code, attempt);
            accounts.telegramLogin(profile.subject(), profile.name(), profile.username(), profile.telegramId(), request);
            return redirect("/?page=" + attempt.next());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return loginError(attempt.next(), "failed");
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | ResponseStatusException ex) {
            return loginError(attempt.next(), "failed");
        }
    }

    private static ResponseEntity<Void> loginError(String next, String reason) {
        return redirect("/?page=login&next=" + next + "&telegram=" + reason);
    }

    private static ResponseEntity<Void> redirect(String path) {
        return ResponseEntity.status(303).location(URI.create(path)).build();
    }
}
