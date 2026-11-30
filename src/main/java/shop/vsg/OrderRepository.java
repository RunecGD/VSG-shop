package shop.vsg;

import java.util.*;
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
    private static final String COLUMNS="id,created_at AS \"createdAt\",status,total,name,comment";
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
        String from=" FROM purchase WHERE true";
        if(buyer!=null) { from+=" AND buyer=?"; args.add(buyer); }
        if(!status.isBlank()) { from+=" AND status=?"; args.add(status); }
        long total=db.queryForObject("SELECT count(*)"+from,Long.class,args.toArray());
        args.add(w.size()); args.add(w.offset());
        var rows=withItems(db.queryForList("SELECT "+COLUMNS+from+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()));
        return new Slice<>(rows,total,w.page(),w.size());
    }
    Map<String,Object> one(long id,Long buyer) {
        var rows=buyer==null?db.queryForList("SELECT "+COLUMNS+" FROM purchase WHERE id=?",id):
            db.queryForList("SELECT "+COLUMNS+" FROM purchase WHERE id=? AND buyer=?",id,buyer);
        return withItems(rows).stream().findFirst().orElse(null);
    }
    Long insert(Member m,UUID key,String comment) {
        return db.queryForList("INSERT INTO purchase(buyer,request_id,name,comment) VALUES(?,?,?,?) ON CONFLICT DO NOTHING RETURNING id",Long.class,m.id(),key,m.name(),comment).stream().findFirst().orElse(null);
    }
    long previous(long buyer,UUID key) {
        return db.queryForObject("SELECT id FROM purchase WHERE buyer=? AND request_id=?",Long.class,buyer,key);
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
        return db.queryForList("SELECT status FROM purchase WHERE id=? FOR UPDATE",String.class,id).stream().findFirst().orElse(null);
    }
    void release(long id) {
        for(var i:db.queryForList("SELECT product_id,quantity FROM purchase_item WHERE purchase_id=? ORDER BY product_id",id))
            db.update("UPDATE product SET stock=stock+? WHERE id=?",i.get("quantity"),i.get("product_id"));
    }
    void status(long id,String status) { db.update("UPDATE purchase SET status=? WHERE id=?",status,id); }
}
