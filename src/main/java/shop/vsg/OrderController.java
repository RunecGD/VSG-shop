package shop.vsg;

import jakarta.servlet.http.*;

import java.util.Map;

import org.springframework.web.bind.annotation.*;

import static shop.vsg.Models.*;

@RestController
@RequestMapping("/api")
class OrderController {
    private final OrderService orders;
    private final AccountService accounts;

    OrderController(OrderService orders, AccountService accounts) {
        this.orders = orders;
        this.accounts = accounts;
    }

    @PostMapping("/orders")
    Map<String, Object> checkout(@RequestBody Checkout c, HttpServletRequest req) {
        return orders.checkout(accounts.require(req), c);
    }

    @GetMapping("/orders")
    Slice<Map<String, Object>> history(HttpServletRequest req, @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "24") int size) {
        return orders.list(accounts.require(req).id(), "", new Window(page, size));
    }

    @GetMapping("/orders/{id}")
    Map<String, Object> one(@PathVariable long id, HttpServletRequest req) {
        return orders.one(id, accounts.require(req).id());
    }

    @GetMapping("/staff/orders")
    Slice<Map<String, Object>> staff(HttpServletRequest req, @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "24") int size, @RequestParam(defaultValue = "") String status) {
        accounts.require(req, "ADMIN", "SELLER");
        return orders.list(null, status, new Window(page, size));
    }

    @GetMapping("/staff/orders/{id}")
    Map<String, Object> staffDetail(@PathVariable long id, HttpServletRequest req) {
        accounts.require(req, "ADMIN", "SELLER");
        return orders.one(id, null);
    }

    @PatchMapping("/staff/orders/{id}")
    Map<String, Object> change(@PathVariable long id, @RequestBody Status s, HttpServletRequest req) {
        accounts.require(req, "ADMIN", "SELLER");
        return orders.change(id, s.status());
    }
}
