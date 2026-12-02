package shop.vsg;

import java.util.*;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static shop.vsg.Models.*;

@Repository
class OrderRepository {
    private static final Logger log=LoggerFactory.getLogger(OrderRepository.class);
    private final JdbcTemplate db;
    OrderRepository(JdbcTemplate db) { this.db=db; }
    private static final String COLUMNS="id,created_at AS \"createdAt\",status,total,name,comment,pickup_at AS \"pickupAt\"";
    private List<Map<String,Object>> withItems(List<Map<String,Object>> orders) {
        if(orders.isEmpty()) return orders;
        Map<Long,List<Map<String,Object>>> grouped=new HashMap<>();
        String placeholders=String.join(",",Collections.nCopies(orders.size(),"?"));
        for(var row:db.queryForList("SELECT purchase_id,product_id AS \"productId\",name,quantity,price FROM purchase_item WHERE purchase_id IN ("+placeholders+") ORDER BY purchase_id,product_id",orders.stream().map(o->o.get("id")).toArray())) {
            Long key=(Long)row.remove("purchase_id");
            grouped.computeIfAbsent(key,k->new ArrayList<>()).add(row);
        }
        orders.forEach(o->o.put("items",grouped.getOrDefault(o.get("id"),List.of())));
        return orders;
    }
    Slice<Map<String,Object>> list(Long buyer,String status,Window w) {
        var args=new ArrayList<Object>();
        String from=" FROM purchase WHERE history_removed_at IS NULL";
        if(buyer!=null) { from+=" AND buyer=?"; args.add(buyer); }
        if(!status.isBlank()) { from+=" AND status=?"; args.add(status); }
        long total=db.queryForObject("SELECT count(*)"+from,Long.class,args.toArray());
        args.add(w.size()); args.add(w.offset());
        var rows=withItems(db.queryForList("SELECT "+COLUMNS+from+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()));
        return new Slice<>(rows,total,w.page(),w.size());
    }
    Map<String,Object> one(long id,Long buyer) {
        var rows=buyer==null?db.queryForList("SELECT "+COLUMNS+" FROM purchase WHERE id=? AND history_removed_at IS NULL",id):
            db.queryForList("SELECT "+COLUMNS+" FROM purchase WHERE id=? AND buyer=? AND history_removed_at IS NULL",id,buyer);
        return withItems(rows).stream().findFirst().orElse(null);
    }
    Long insert(Member m,UUID key,String comment,OffsetDateTime pickupAt) {
        return db.queryForList("INSERT INTO purchase(buyer,request_id,name,comment,pickup_at) VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING RETURNING id",Long.class,m.id(),key,m.name(),comment,pickupAt).stream().findFirst().orElse(null);
    }
    Map<String,Object> existingOrder(long buyer,UUID key) {
        var rows=db.queryForList("SELECT "+COLUMNS+" FROM purchase WHERE buyer=? AND request_id=?",buyer,key);
        return withItems(rows).getFirst();
    }
    Map<String,Object> monthlyStatistics() {
        return db.queryForMap("""
            WITH month_start AS (
                SELECT date_trunc('month',now() AT TIME ZONE 'Europe/Minsk') AS start
            ), monthly AS (
                SELECT p.* FROM purchase p CROSS JOIN month_start m
                WHERE p.created_at >= (m.start AT TIME ZONE 'Europe/Minsk')
                  AND p.created_at < ((m.start+interval '1 month') AT TIME ZONE 'Europe/Minsk')
            ), confirmed AS (
                SELECT * FROM monthly WHERE status IN ('CONFIRMED','PAID','DEBT','DONE')
            )
            SELECT (SELECT count(DISTINCT buyer) FROM monthly) AS customers,
                (SELECT coalesce(sum(i.quantity),0) FROM purchase_item i JOIN confirmed c ON c.id=i.purchase_id
                    WHERE c.status IN ('PAID','DEBT','DONE')) AS units,
                count(*) AS "confirmedOrders",
                coalesce(round(avg(total),2),0) AS "averageCheck",
                coalesce(sum(total),0) AS "confirmedTotal",
                coalesce(sum(total) FILTER (WHERE status IN ('PAID','DONE')),0) AS revenue
            FROM confirmed
            """);
    }
    List<Map<String,Object>> cleanupCandidates() {
        return db.queryForList("""
            SELECT id,name,status,total,created_at AS "createdAt"
            FROM purchase WHERE history_removed_at IS NULL AND created_at<now()-interval '30 days'
            ORDER BY created_at,id
            """);
    }
    int removeFromHistory(Long[] ids) {
        return db.update("""
            UPDATE purchase SET history_removed_at=now()
            WHERE history_removed_at IS NULL AND created_at<now()-interval '30 days' AND id=ANY(?)
            """,ps -> ps.setArray(1,ps.getConnection().createArrayOf("bigint",ids)));
    }
    boolean reserve(long order,long product,int quantity) {
        var rows=db.queryForList("UPDATE product SET stock=stock-? WHERE id=? AND NOT archived AND stock>=? RETURNING name,price",quantity,product,quantity);
        if(rows.isEmpty()) return false;
        var p=rows.getFirst();
        db.update("INSERT INTO purchase_item(purchase_id,product_id,name,price,quantity) VALUES(?,?,?,?,?)",order,product,p.get("name"),p.get("price"),quantity);
        return true;
    }
    void finalizeOrder(long order) {
        db.update("UPDATE purchase SET total=(SELECT SUM(price*quantity) FROM purchase_item WHERE purchase_id=?) WHERE id=?",order,order);
        int recipients=db.update("INSERT INTO notice(purchase_id,recipient) SELECT ?,id FROM member WHERE role='ADMIN' AND NOT blocked AND channel='TELEGRAM' AND destination IS NOT NULL",order);
        log.info("Order {}: queued Telegram notifications for {} administrator(s)",order,recipients);
    }
    String lockStatus(long id) {
        return db.queryForList("SELECT status FROM purchase WHERE id=? AND history_removed_at IS NULL FOR UPDATE",String.class,id).stream().findFirst().orElse(null);
    }
    void release(long id) {
        for(var i:db.queryForList("SELECT product_id,quantity FROM purchase_item WHERE purchase_id=? ORDER BY product_id",id))
            db.update("UPDATE product SET stock=stock+? WHERE id=?",i.get("quantity"),i.get("product_id"));
    }
    void status(long id,String status) { db.update("UPDATE purchase SET status=? WHERE id=?",status,id); }
}
