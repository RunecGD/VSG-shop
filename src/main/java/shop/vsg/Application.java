package shop.vsg;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Locale;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.filter.OncePerRequestFilter;

@SpringBootApplication
@EnableScheduling
public class Application {
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(Application.class);
        String renderUrl = System.getenv("RENDER_DATABASE_URL");
        if (renderUrl != null && !renderUrl.isBlank()) {
            URI uri = URI.create(renderUrl);
            if (!("postgres".equals(uri.getScheme()) || "postgresql".equals(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawPath() == null || uri.getRawPath().length() < 2) {
                throw new IllegalStateException("Invalid RENDER_DATABASE_URL");
            }
            int port = uri.getPort() < 0 ? 5432 : uri.getPort();
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            String jdbcUrl = "jdbc:postgresql://" + uri.getHost() + ":" + port + uri.getRawPath() + query;
            app.setDefaultProperties(Map.of("DB_URL", jdbcUrl));
        }
        app.run(args);
    }

    @Bean BCryptPasswordEncoder passwords() { return new BCryptPasswordEncoder(); }

    @Bean ApplicationRunner bootstrap(JdbcTemplate db, BCryptPasswordEncoder bcrypt) {
        return args -> {
            if (Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM member WHERE role='ADMIN')", Boolean.class))) return;
            String mail = System.getenv().getOrDefault("ADMIN_EMAIL","").strip().toLowerCase(Locale.ROOT);
            String password = System.getenv().getOrDefault("ADMIN_PASSWORD","");
            if (!Rules.validEmail(mail) || !Rules.validPassword(password))
                throw new IllegalStateException("Set ADMIN_EMAIL and ADMIN_PASSWORD (8 or more characters, maximum 72 UTF-8 bytes)");
            db.update("INSERT INTO member(name,email,hash,role) VALUES('Администратор',?,?,'ADMIN')", mail,bcrypt.encode(password));
        };
    }

    @Bean OncePerRequestFilter apiHeaders() {
        return new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res, FilterChain chain)
                    throws IOException, ServletException {
                res.setHeader("X-Content-Type-Options","nosniff");
                res.setHeader("X-Frame-Options","DENY");
                if (req.getRequestURI().startsWith("/api/")) {
                    res.setHeader("Cache-Control","no-store");
                    if (!req.getMethod().equals("GET") && !req.getMethod().equals("HEAD")
                            && !"1".equals(req.getHeader("X-VSG-Request"))) {
                        res.sendError(403); return;
                    }
                }
                chain.doFilter(req,res);
            }
        };
    }
}
