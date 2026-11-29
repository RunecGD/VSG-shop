package shop.vsg;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class Notifications {
    private static final Logger log=LoggerFactory.getLogger(Notifications.class);
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    Notifications(JdbcTemplate db,ObjectMapper json) { this.db=db; this.json=json; }

    @Scheduled(fixedDelay=10000,initialDelay=10000)
    public void deliver() {
        // Pick up new orders placed while no seller was assigned.
        db.update("""
            INSERT INTO notice(purchase_id,recipient)
            SELECT p.id,m.id FROM purchase p CROSS JOIN member m
            WHERE p.status='NEW' AND m.role='SELLER'
              AND NOT EXISTS(SELECT 1 FROM notice n LEFT JOIN member r ON r.id=n.recipient
                             WHERE n.purchase_id=p.id AND (n.delivered_at IS NOT NULL OR r.role='SELLER'))
            ON CONFLICT DO NOTHING
            """);
        for(int n=0;n<10;n++) {
            // Lease a row before network I/O. Expired leases are recoverable after process shutdown.
            var jobs=db.queryForList("""
                UPDATE notice SET attempts=attempts+1,available_at=now()+interval '90 seconds'
                WHERE id=(SELECT n.id FROM notice n JOIN member m ON m.id=n.recipient
                    WHERE n.delivered_at IS NULL AND n.available_at<=now() AND m.role='SELLER'
                    ORDER BY n.available_at,n.id LIMIT 1 FOR UPDATE OF n SKIP LOCKED)
                RETURNING id,recipient,purchase_id,attempts
                """);
            if(jobs.isEmpty()) return;
            var job=jobs.getFirst();
            long id=(Long)job.get("id");
            try {
                var targets=db.queryForList("SELECT channel,destination FROM member WHERE id=? AND role='SELLER'",job.get("recipient"));
                if(targets.isEmpty()) continue;
                var target=targets.getFirst();
                long orderId=(Long)job.get("purchase_id");
                var order=db.queryForMap("SELECT total,status FROM purchase WHERE id=?",orderId);
                String msg="VSG · Поступил заказ №"+orderId+" на "+order.get("total")+" BYN. Откройте заказы в кабинете продавца.";
                String destination=(String)target.get("destination");
                HttpRequest.Builder request;
                Object body;
                if("TELEGRAM".equals(target.get("channel"))) {
                    request=HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot"+setting("TELEGRAM_BOT_TOKEN")+"/sendMessage"));
                    body=Map.of("chat_id",destination,"text",msg);
                } else {
                    request=HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
                        .header("Authorization","Bearer "+setting("RESEND_API_KEY")).header("Idempotency-Key","vsg-notice-"+id);
                    body=Map.of("from",setting("MAIL_FROM"),"to",List.of(destination),"subject","VSG · Заказ №"+orderId,"text",msg);
                }
                HttpResponse<Void> res=http.send(request.timeout(Duration.ofSeconds(12)).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.discarding());
                if(res.statusCode()/100!=2) throw new IllegalStateException("Provider returned "+res.statusCode());
                db.update("UPDATE notice SET delivered_at=now() WHERE id=?",id);
            } catch(Exception e) {
                int attempts=(Integer)job.get("attempts");
                int delay=Math.min(3600,10*(1<<Math.min(attempts,9)));
                db.update("UPDATE notice SET available_at=now()+(? * interval '1 second') WHERE id=?",delay,id);
                // Provider exceptions may contain a bot token or email; keep logs free of both.
                log.warn("Notice {} pending after attempt {}",id,attempts);
                if(e instanceof InterruptedException) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    private static String setting(String name) {
        String value=System.getenv(name);
        if(value==null || value.isBlank()) throw new IllegalStateException("Missing notification provider configuration");
        return value;
    }
}
