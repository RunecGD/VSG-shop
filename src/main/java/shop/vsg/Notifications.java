package shop.vsg;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class Notifications {
    private static final Logger log=LoggerFactory.getLogger(Notifications.class);
    private static final int TELEGRAM_TEXT_LIMIT = 4096;
    private static final DateTimeFormatter ORDER_TIME = DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm:ss")
        .withZone(ZoneId.of("Europe/Minsk"));
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    Notifications(JdbcTemplate db,ObjectMapper json) { this.db=db; this.json=json; }

    @Scheduled(fixedDelay=10000,initialDelay=10000)
    public void deliver() {
        // Pick up new orders placed while no administrator had notifications configured.
        db.update("""
            INSERT INTO notice(purchase_id,recipient)
            SELECT p.id,m.id FROM purchase p CROSS JOIN member m
            WHERE p.status='NEW' AND m.role='ADMIN' AND NOT m.blocked AND m.channel='TELEGRAM' AND m.destination IS NOT NULL
              AND NOT EXISTS(SELECT 1 FROM notice n LEFT JOIN member r ON r.id=n.recipient
                             WHERE n.purchase_id=p.id AND (n.delivered_at IS NOT NULL OR (r.role='ADMIN' AND NOT r.blocked AND r.channel='TELEGRAM' AND r.destination IS NOT NULL)))
            ON CONFLICT DO NOTHING
            """);
        for(int n=0;n<10;n++) {
            // Lease a row before network I/O. Expired leases are recoverable after process shutdown.
            var jobs=db.queryForList("""
                UPDATE notice SET attempts=attempts+1,available_at=now()+interval '90 seconds'
                WHERE id=(SELECT n.id FROM notice n JOIN member m ON m.id=n.recipient
                    WHERE n.delivered_at IS NULL AND n.available_at<=now() AND m.role='ADMIN' AND NOT m.blocked AND m.channel='TELEGRAM' AND m.destination IS NOT NULL
                    ORDER BY n.available_at,n.id LIMIT 1 FOR UPDATE OF n SKIP LOCKED)
                RETURNING id,recipient,purchase_id,attempts
                """);
            if(jobs.isEmpty()) return;
            var job=jobs.getFirst();
            long id=(Long)job.get("id");
            try {
                var targets=db.queryForList("SELECT destination FROM member WHERE id=? AND role='ADMIN' AND NOT blocked AND channel='TELEGRAM' AND destination IS NOT NULL",job.get("recipient"));
                if(targets.isEmpty()) continue;
                var target=targets.getFirst();
                long orderId=(Long)job.get("purchase_id");
                String msg=orderMessage(orderId);
                String destination=(String)target.get("destination");
                var request=HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot"+setting("TELEGRAM_BOT_TOKEN")+"/sendMessage"));
                var body=Map.of("chat_id",destination,"text",msg);
                HttpResponse<Void> res=http.send(request.timeout(Duration.ofSeconds(12)).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.discarding());
                if(res.statusCode()/100!=2) {
                    log.warn("Telegram rejected notice {} with HTTP {}",id,res.statusCode());
                    throw new IllegalStateException("Telegram rejected notification");
                }
                db.update("UPDATE notice SET delivered_at=now() WHERE id=?",id);
            } catch(Exception e) {
                int attempts=(Integer)job.get("attempts");
                int delay=Math.min(3600,10*(1<<Math.min(attempts,9)));
                db.update("UPDATE notice SET available_at=now()+(? * interval '1 second') WHERE id=?",delay,id);
                // Provider exceptions may contain a bot token; keep logs free of both.
                log.warn("Notice {} pending after attempt {}",id,attempts);
                if(e instanceof InterruptedException) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    String orderMessage(long orderId) {
        var order=db.queryForMap("""
            SELECT p.name,p.comment,p.total,p.created_at,p.status,m.telegram_id,m.telegram_username
            FROM purchase p JOIN member m ON m.id=p.buyer WHERE p.id=?
            """,orderId);
        var items=db.queryForList("""
            SELECT name,quantity,price*quantity AS subtotal
            FROM purchase_item WHERE purchase_id=? ORDER BY product_id
            """,orderId);
        String username=Objects.toString(order.get("telegram_username"),"");
        String buyer=username.isEmpty() ? "без @username" : "@"+username;
        if(order.get("telegram_id")!=null) buyer+=" (ID: "+order.get("telegram_id")+")";
        String status=switch((String)order.get("status")) {
            case "NEW" -> "В ожидании";
            case "CONFIRMED" -> "Подтверждён";
            case "PAID" -> "Выдан и оплачен";
            case "DEBT" -> "Выдан в долг";
            case "CANCELLED" -> "Отменён";
            case "DONE" -> "Выдан (архив)";
            default -> (String)order.get("status");
        };
        String header="""
            🔔 НОВЫЙ ЗАКАЗ #ORD-%d

            👤 Пользователь: %s
            Имя: %s
            💬 Комментарий: %s
            💰 Тип оплаты: Наличные
            📊 Статус: %s

            🛒 Товары:
            """.formatted(orderId,buyer,order.get("name"),order.get("comment"),status);
        String footer="\n💰 ИТОГО: "+money(order.get("total"))+
            "\n\n🕐 Время заказа: "+ORDER_TIME.format(((Timestamp)order.get("created_at")).toInstant());
        String omitted="… Остальные позиции в кабинете администратора.\n";
        var message=new StringBuilder(header);
        for(var item:items) {
            String line="- "+item.get("name")+" x"+item.get("quantity")+" = "+money(item.get("subtotal"))+"\n";
            if(message.length()+line.length()+footer.length()+omitted.length()>TELEGRAM_TEXT_LIMIT) {
                message.append(omitted);
                break;
            }
            message.append(line);
        }
        return message.append(footer).toString();
    }

    private static String money(Object value) {
        return ((BigDecimal)value).toPlainString()+" BYN";
    }

    private static String setting(String name) {
        String value=System.getenv(name);
        if(value==null || value.isBlank()) throw new IllegalStateException("Missing notification provider configuration");
        return value;
    }
}
