package shop.vsg;

import jakarta.servlet.http.*;

import java.util.*;
import java.math.BigDecimal;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import static shop.vsg.Models.*;

@RestController
@RequestMapping("/api")
class CatalogController {
    private final CatalogService catalog;
    private final AccountService accounts;

    CatalogController(CatalogService catalog, AccountService accounts) {
        this.catalog = catalog;
        this.accounts = accounts;
    }

    private boolean staff(HttpServletRequest req) {
        Member user = accounts.current(req);
        return user != null && user.staff();
    }

    @GetMapping("/products")
    CatalogSlice<Map<String, Object>> products(HttpServletRequest req, @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "24") int size, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String category,
                                        @RequestParam(defaultValue = "") String brand, @RequestParam(required = false) BigDecimal strength,
                                        @RequestParam(defaultValue = "new") String sort) {
        return catalog.list(new Window(page, size), staff(req), q, category, brand, strength, sort);
    }

    @GetMapping("/products/{id}")
    Map<String, Object> product(@PathVariable long id, HttpServletRequest req) {
        return catalog.one(id, staff(req));
    }

    @GetMapping("/categories")
    List<String> categories() {
        return catalog.categories();
    }

    @GetMapping("/strengths")
    List<BigDecimal> strengths(@RequestParam String category) {
        return catalog.strengths(category);
    }

    @GetMapping("/brands")
    List<String> brands(@RequestParam(defaultValue = "") String category) {
        return catalog.brands(category);
    }

    @GetMapping(value = "/products/{id}/photo", produces = MediaType.IMAGE_JPEG_VALUE)
    byte[] photo(@PathVariable long id) {
        return catalog.photo(id);
    }

    @GetMapping("/admin/products")
    Slice<Map<String, Object>> adminProducts(HttpServletRequest req, @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "12") int size,
                                             @RequestParam(defaultValue = "") String q) {
        accounts.require(req, "ADMIN");
        return catalog.adminList(new Window(page, size), q);
    }

    @PostMapping("/admin/products")
    Map<String, Object> create(@RequestBody Product p, HttpServletRequest req) {
        accounts.require(req, "ADMIN");
        return catalog.save(null, p);
    }

    @PutMapping("/admin/products/{id}")
    Map<String, Object> update(@PathVariable long id, @RequestBody Product p, HttpServletRequest req) {
        accounts.require(req, "ADMIN");
        return catalog.save(id, p);
    }

    @DeleteMapping("/admin/products/{id}")
    void archive(@PathVariable long id, HttpServletRequest req) {
        accounts.require(req, "ADMIN");
        catalog.archive(id);
    }
}
