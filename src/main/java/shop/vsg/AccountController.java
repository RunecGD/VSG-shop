package shop.vsg;

import jakarta.servlet.http.*;

import java.util.Map;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import static shop.vsg.Models.*;

@RestController
@RequestMapping("/api")
class AccountController {
    private final AccountService accounts;

    AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/me")
    ResponseEntity<Member> me(HttpServletRequest req) {
        Member member = accounts.current(req);
        return member == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(member);
    }

    @PostMapping("/register")
    Member register(@RequestBody Login body, HttpServletRequest req) {
        return accounts.register(body, req);
    }

    @PostMapping("/login")
    Member login(@RequestBody Login body, HttpServletRequest req) {
        return accounts.login(body, req);
    }

    @PostMapping("/logout")
    void logout(HttpServletRequest req) {
        accounts.logout(req);
    }

    @GetMapping("/admin/users")
    Slice<Map<String, Object>> users(HttpServletRequest req, @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "24") int size, @RequestParam(defaultValue = "") String q) {
        accounts.require(req, "ADMIN");
        return accounts.users(new Window(page, size), q);
    }

    @PatchMapping("/admin/users/{id}")
    Map<String, Object> update(@PathVariable long id, @RequestBody Staff s, HttpServletRequest req) {
        return accounts.updateUser(accounts.require(req, "ADMIN"), id, s);
    }
}
