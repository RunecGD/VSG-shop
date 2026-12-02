package shop.vsg;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.sql.Timestamp;
import java.time.Duration;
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
        .withZone(OrderService.SHOP_ZONE);
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private long telegramOffset;
    private boolean botIdentityChecked;
    private boolean pollingStarted;

    Notifications(JdbcTemplate db,ObjectMapper json) { this.db=db; this.json=json; }

    @PostConstruct
    void logConfiguration() {
        if(botTokenConfigured()) log.info("Telegram bot token is configured for order notifications");
        else log.warn("Telegram order notifications: TELEGRAM_BOT_TOKEN is missing or has an invalid format");
    }

    @Scheduled(fixedDelay=5000,initialDelay=1000)
    void replyToStart() {
        if(!botTokenConfigured()) return;
        try {
            if(!botIdentityChecked) logBotIdentity();
            var request=telegramRequest("getUpdates").timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                    "offset",telegramOffset,"limit",20,"allowed_updates",List.of("message"))))).build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofByteArray());
            if(response.statusCode()==409) {
                log.warn("Telegram getUpdates conflict (HTTP 409): check for an active webhook or another polling process");
                return;
            }
            if(response.statusCode()!=200) {
                log.warn("Telegram getUpdates rejected with HTTP {}",response.statusCode());
                return;
            }
            JsonNode body=json.readTree(response.body());
            JsonNode updates=body==null ? null : body.get("result");
            if(updates==null || !updates.isArray()) {
                log.warn("Telegram getUpdates returned an invalid result");
                return;
            }
            if(!pollingStarted) {
                log.info("Telegram getUpdates succeeded; listening for /start in private chats");
                pollingStarted=true;
            }
            if(updates.isEmpty()) telegramOffset=0;
            for(JsonNode update:updates) {
                JsonNode updateId=update.path("update_id");
                if(!updateId.canConvertToLong()) continue;
                var message=update.path("message");
                var chat=message.path("chat");
                long chatId=chat.path("id").asLong();
                if(chatId>0 && "private".equals(chat.path("type").asText()) &&
                    message.path("text").asText().matches("/start(?:@[A-Za-z0-9_]+)?(?:\\s.*)?")) {
                    int status=sendMessage(Long.toString(chatId),"""
                        Бот магазина VSG на связи.
                        Ваш chat_id: %d

                        Если вы администратор, сохраните этот номер в поле «Telegram chat_id для уведомлений» в кабинете магазина.
                        """.formatted(chatId));
                    if(status/100==2) log.info("Telegram accepted a /start reply");
                    else {
                        log.warn("Telegram /start reply rejected with HTTP {}",status);
                        if(status==429 || status>=500) return;
                    }
                }
                telegramOffset=updateId.longValue()+1;
            }
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch(IOException ex) {
            log.warn("Telegram /start check failed ({})",ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay=10000,initialDelay=10000)
    public void deliver() {
        if(!botTokenConfigured()) return;
        // Pick up new orders placed while no administrator had notifications configured.
        int queued=db.update("""
            INSERT INTO notice(purchase_id,recipient)
            SELECT p.id,m.id FROM purchase p CROSS JOIN member m
            WHERE p.status='CONFIRMED' AND p.history_removed_at IS NULL AND m.role='ADMIN' AND NOT m.blocked AND m.channel='TELEGRAM' AND m.destination IS NOT NULL
              AND NOT EXISTS(SELECT 1 FROM notice n LEFT JOIN member r ON r.id=n.recipient
                             WHERE n.purchase_id=p.id AND (n.delivered_at IS NOT NULL OR (r.role='ADMIN' AND NOT r.blocked AND r.channel='TELEGRAM' AND r.destination IS NOT NULL)))
            ON CONFLICT DO NOTHING
            """);
        if(queued>0) log.info("Queued {} Telegram notification(s) for previously unassigned orders",queued);
        for(int n=0;n<10;n++) {
            // Lease a row before network I/O. Expired leases are recoverable after process shutdown.
            var jobs=db.queryForList("""
                UPDATE notice SET attempts=attempts+1,available_at=now()+interval '90 seconds'
                WHERE id=(SELECT n.id FROM notice n JOIN member m ON m.id=n.recipient JOIN purchase p ON p.id=n.purchase_id
                    WHERE p.history_removed_at IS NULL AND n.delivered_at IS NULL AND n.available_at<=now() AND m.role='ADMIN' AND NOT m.blocked AND m.channel='TELEGRAM' AND m.destination IS NOT NULL
                    ORDER BY n.available_at,n.id LIMIT 1 FOR UPDATE OF n SKIP LOCKED)
                RETURNING id,recipient,purchase_id,attempts
                """);
            if(jobs.isEmpty()) return;
            var job=jobs.getFirst();
            long id=(Long)job.get("id");
            try {
                var targets=db.queryForList("SELECT destination FROM member WHERE id=? AND role='ADMIN' AND NOT blocked AND channel='TELEGRAM' AND destination IS NOT NULL",job.get("recipient"));
                if(targets.isEmpty()) {
                    log.info("Telegram notice {}: administrator account {} is no longer a recipient",id,job.get("recipient"));
                    continue;
                }
                var target=targets.getFirst();
                long orderId=(Long)job.get("purchase_id");
                log.info("Sending Telegram notice {} for order {} to administrator account {}",id,orderId,job.get("recipient"));
                String msg=orderMessage(orderId);
                String destination=(String)target.get("destination");
                int status=sendMessage(destination,msg);
                if(status/100!=2) {
                    log.warn("Telegram rejected notice {} with HTTP {}",id,status);
                    throw new IllegalStateException("Telegram rejected notification");
                }
                db.update("UPDATE notice SET delivered_at=now() WHERE id=?",id);
                log.info("Telegram accepted notice {} for order {}",id,orderId);
            } catch(Exception e) {
                int attempts=(Integer)job.get("attempts");
                int delay=Math.min(3600,10*(1<<Math.min(attempts,9)));
                db.update("UPDATE notice SET available_at=now()+(? * interval '1 second') WHERE id=?",delay,id);
                // Provider exceptions may contain a bot token; keep logs free of both.
                log.warn("Notice {} pending after attempt {} ({})",id,attempts,e.getClass().getSimpleName());
                if(e instanceof InterruptedException) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    String orderMessage(long orderId) {
        var order=db.queryForMap("""
            SELECT p.name,p.comment,p.total,p.created_at,p.pickup_at,p.status,m.telegram_id,m.telegram_username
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
            case "CONFIRMED" -> "В обработке";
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
        var pickup = (Timestamp)order.get("pickup_at");
        String pickupText = pickup == null ? "Не указано" : ORDER_TIME.format(pickup.toInstant());
        String footer="\n💰 ИТОГО: "+money(order.get("total"))+
            "\n\n🕐 Время заказа: "+ORDER_TIME.format(((Timestamp)order.get("created_at")).toInstant())+
            "\n📍 Желаемое время самовывоза: "+pickupText+" (Минск)";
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

    private void logBotIdentity() {
        try {
            var response=http.send(telegramRequest("getMe").timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
            if(response.statusCode()!=200) {
                log.warn("Telegram getMe rejected with HTTP {}",response.statusCode());
                botIdentityChecked=response.statusCode()==401 || response.statusCode()==404;
                return;
            }
            JsonNode body=json.readTree(response.body());
            String username=body==null ? "" : body.path("result").path("username").asText();
            if(username.matches("[A-Za-z0-9_]+")) {
                log.info("Telegram bot configured as @{}",username);
                botIdentityChecked=true;
            }
        } catch(IOException ex) {
            log.warn("Telegram getMe failed ({})",ex.getClass().getSimpleName());
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private int sendMessage(String destination,String text) throws IOException,InterruptedException {
        var body=Map.of("chat_id",destination,"text",text);
        var request=telegramRequest("sendMessage").timeout(Duration.ofSeconds(12))
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        return http.send(request,HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static HttpRequest.Builder telegramRequest(String method) {
        String token=System.getenv("TELEGRAM_BOT_TOKEN").strip();
        return HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot"+token+"/"+method))
            .header("Content-Type","application/json");
    }

    private static boolean botTokenConfigured() {
        String token=System.getenv("TELEGRAM_BOT_TOKEN");
        return token!=null && token.strip().matches("[0-9]+:[A-Za-z0-9_-]+");
    }
}
