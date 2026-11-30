package shop.vsg;

import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class Rules {
    static ResponseStatusException fail(HttpStatus status,String message) { return new ResponseStatusException(status,message); }
    static void check(boolean ok,String reason) { if (!ok) throw fail(HttpStatus.BAD_REQUEST,reason); }
    static boolean validEmail(String s) { return s!=null && s.length()<=254 && s.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"); }
    static boolean validPassword(String s) { return s!=null && s.length()>=8 && s.getBytes(StandardCharsets.UTF_8).length<=72; }
    static String field(String s,int limit,String label) {
        check(s!=null && !s.isBlank() && s.strip().length()<=limit,"Проверьте поле «"+label+"».");
        return s.strip();
    }
}
