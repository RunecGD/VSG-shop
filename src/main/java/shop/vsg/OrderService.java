package shop.vsg;

import java.util.*;
import java.time.Instant;
import java.time.ZoneId;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static shop.vsg.Models.*;
import static shop.vsg.Rules.*;

@Service
class OrderService {
    static final ZoneId SHOP_ZONE = ZoneId.of("Europe/Minsk");
    private final OrderRepository orders;

    OrderService(OrderRepository orders) {
        this.orders = orders;
    }

    Slice<Map<String, Object>> list(Long buyer, String status, Window w) {
        return orders.list(buyer, status, w);
    }

    Map<String, Object> one(long id, Long buyer) {
        var order = orders.one(id, buyer);
        if (order == null) throw fail(HttpStatus.NOT_FOUND, "Заказ не найден.");
        return order;
    }

    Map<String,Object> monthlyStatistics() { return orders.monthlyStatistics(); }

    List<Map<String,Object>> cleanupCandidates() { return orders.cleanupCandidates(); }

    int removeFromHistory(List<Long> ids) {
        check(ids!=null && !ids.isEmpty() && ids.stream().allMatch(id -> id!=null && id>0),
            "Выберите заказы для удаления.");
        return orders.removeFromHistory(ids.toArray(Long[]::new));
    }

    @Transactional
    public Map<String, Object> checkout(Member member, Checkout c) {
        check(c.requestId() != null, "Отсутствует идентификатор заказа.");
        String comment = Objects.toString(c.comment(), "").strip();
        check(comment.length() <= 1000, "Сократите комментарий до 1000 символов.");
        check(c.items() != null && !c.items().isEmpty() && c.items().size() <= 100, "Проверьте корзину.");
        TreeMap<Long, Integer> items = new TreeMap<>();
        for (Item i : c.items()) {
            check(i != null && i.productId() != null && i.quantity() != null && i.quantity() > 0 && i.quantity() <= 99, "Количество должно быть от 1 до 99.");
            check(items.put(i.productId(), i.quantity()) == null, "Повтор позиции в корзине.");
        }
        var pickupAt = c.pickupAt() == null ? null : c.pickupAt().atZone(SHOP_ZONE).toOffsetDateTime();
        Long id = orders.insert(member, c.requestId(), comment, pickupAt);
        if (id == null) return orders.existingOrder(member.id(), c.requestId());
        check(pickupAt != null && pickupAt.toInstant().isAfter(Instant.now()),
            "Укажите будущие дату и время самовывоза по Минску.");
        for (var line : items.entrySet())
            if (!orders.reserve(id, line.getKey(), line.getValue()))
                throw fail(HttpStatus.CONFLICT, "Остаток изменился. Обновите корзину.");
        orders.finalizeOrder(id);
        return one(id, member.id());
    }

    @Transactional
    public Map<String, Object> change(long id, String next) {
        String old = orders.lockStatus(id);
        if (old == null) throw fail(HttpStatus.NOT_FOUND, "Заказ не найден.");
        if (old.equals(next)) return one(id, null);
        boolean allowed = next != null && switch (old) {
            case "NEW", "CONFIRMED" -> Set.of("PAID", "DEBT", "CANCELLED").contains(next);
            case "DEBT" -> "PAID".equals(next);
            default -> false;
        };
        if (!allowed) throw fail(HttpStatus.CONFLICT, "Такое изменение статуса недоступно.");
        if ("CANCELLED".equals(next)) orders.release(id);
        orders.status(id, next);
        return one(id, null);
    }
}
