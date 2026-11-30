package shop.vsg;

import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class Api {
    private final JdbcTemplate db;
    Api(JdbcTemplate db) { this.db=db; }
    @GetMapping("/health") Map<String,String> health() { db.queryForObject("SELECT 1",Integer.class); return Map.of("status","ok"); }
}

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> error(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("message",Objects.toString(e.getReason(),"Ошибка")));
    }
}
