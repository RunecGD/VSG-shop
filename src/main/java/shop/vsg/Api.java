package shop.vsg;

import jakarta.servlet.http.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class Api {
    final JdbcTemplate db;
    final BCryptPasswordEncoder bcrypt;
    public Api(JdbcTemplate db, BCryptPasswordEncoder bcrypt) { this.db=db; this.bcrypt=bcrypt; }
    record Login(String name,String email,String password) {}
    record Item(Long productId,Integer quantity) {}
    record Checkout(List<Item> items,String phone,String comment,UUID requestId) {}
    record Status(String status) {}
    record Staff(String role,String channel,String destination) {}
    record Product(String name,String category,String description,BigDecimal price,Integer stock,String color,String photo,String brand,String flavor,BigDecimal strength,Integer availability,String imageUrl) {}
    record Member(long id,String name,String email,String role) {}

    static ResponseStatusException fail(HttpStatus status,String message) { return new ResponseStatusException(status,message); }
    static void check(boolean ok,String reason) { if (!ok) throw fail(HttpStatus.BAD_REQUEST,reason); }
    static boolean validEmail(String s) { return s!=null && s.length()<=254 && s.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"); }
    static boolean validPassword(String s) { return s!=null && s.length()>=8 && s.getBytes(StandardCharsets.UTF_8).length<=72; }
    static String field(String s,int limit,String label) {
        check(s!=null && !s.isBlank() && s.strip().length()<=limit,"Проверьте поле «"+label+"».");
        return s.strip();
    }
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> error(ResponseStatusException e) { return ResponseEntity.status(e.getStatusCode()).body(Map.of("message",Objects.toString(e.getReason(),"Ошибка"))); }

    @GetMapping("/health") Map<String,String> health() { db.queryForObject("SELECT 1",Integer.class); return Map.of("status","ok"); }
    Member current(HttpServletRequest req) {
        HttpSession session=req.getSession(false);
        if (session==null || !(session.getAttribute("uid") instanceof Long id)) return null;
        return db.query("SELECT id,name,email,role FROM member WHERE id=?", (r,n)->new Member(r.getLong(1),r.getString(2),r.getString(3),r.getString(4)),id).stream().findFirst().orElse(null);
    }
    Member require(HttpServletRequest req,String... roles) {
        Member u=current(req);
        if (u==null) throw fail(HttpStatus.UNAUTHORIZED,"Войдите в аккаунт.");
        if (roles.length>0 && !Arrays.asList(roles).contains(u.role)) throw fail(HttpStatus.FORBIDDEN,"Недостаточно прав.");
        return u;
    }
    Member signIn(HttpServletRequest req,long id) {
        if (req.getSession(false)!=null) req.getSession(false).invalidate();
        req.getSession(true).setAttribute("uid",id);
        return current(req);
    }
    @GetMapping("/me") ResponseEntity<Member> me(HttpServletRequest req) {
        Member user=current(req);
        return user==null?ResponseEntity.noContent().build():ResponseEntity.ok(user);
    }
    @PostMapping("/register") Member register(@RequestBody Login body,HttpServletRequest req) {
        String name=field(body.name,100,"Имя");
        String email=field(body.email,254,"Email").toLowerCase(Locale.ROOT);
        check(validEmail(email),"Проверьте email.");
        check(validPassword(body.password),"Пароль должен содержать от 8 символов и до 72 байт UTF-8.");
        try {
            long id=db.queryForObject("INSERT INTO member(name,email,hash,role) VALUES(?,?,?,'CUSTOMER') RETURNING id",Long.class,name,email,bcrypt.encode(body.password));
            return signIn(req,id);
        } catch(DuplicateKeyException e) { throw fail(HttpStatus.CONFLICT,"Этот email уже зарегистрирован."); }
    }
    @PostMapping("/login") Member login(@RequestBody Login body,HttpServletRequest req) {
        String email=field(body.email,254,"Email").toLowerCase(Locale.ROOT);
        var users=db.queryForList("SELECT id,hash FROM member WHERE email=?",email);
        if (!validPassword(body.password) || users.isEmpty() || !bcrypt.matches(body.password,(String)users.getFirst().get("hash")))
            throw fail(HttpStatus.UNAUTHORIZED,"Проверьте email и пароль.");
        return signIn(req,(Long)users.getFirst().get("id"));
    }
    @PostMapping("/logout") void logout(HttpServletRequest req) { if(req.getSession(false)!=null) req.getSession(false).invalidate(); }

    @GetMapping("/products") List<Map<String,Object>> products() { return db.queryForList("SELECT p.id,p.name,p.category,p.description,p.price,p.stock,p.color,p.brand,p.flavor,p.strength,p.availability,p.image_url AS \"imageUrl\", ph.product_id IS NOT NULL AS \"hasPhoto\" FROM product p LEFT JOIN product_photo ph ON ph.product_id=p.id WHERE NOT p.archived ORDER BY p.id"); }
    @GetMapping(value="/products/{id}/photo", produces="image/jpeg")
    ResponseEntity<byte[]> photo(@PathVariable long id) {
        var photos=db.queryForList("SELECT jpeg FROM product_photo WHERE product_id=?",byte[].class,id);
        if(photos.isEmpty()) throw fail(HttpStatus.NOT_FOUND,"Фото отсутствует.");
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(photos.getFirst());
    }

    void savePhoto(long id, String photo) {
        if (photo == null) return;
        if (photo.isEmpty()) {
            db.update("DELETE FROM product_photo WHERE product_id=?",id);
            return;
        }
        check(photo.length()<=2800000,"Фотография слишком большая.");
        try {
            byte[] bytes=Base64.getDecoder().decode(photo);
            try (var input=new javax.imageio.stream.MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(bytes))) {
                var reader=javax.imageio.ImageIO.getImageReadersByFormatName("JPEG").next();
                try {
                    reader.setInput(input);
                    check(reader.getWidth(0)<=1200 && reader.getHeight(0)<=1200,"Слишком большое разрешение фото.");
                    reader.read(0);
                } finally { reader.dispose(); }
            }
            db.update("INSERT INTO product_photo(product_id,jpeg) VALUES(?,?) ON CONFLICT(product_id) DO UPDATE SET jpeg=excluded.jpeg",id,bytes);
        } catch(java.io.IOException | IllegalArgumentException ex) {
            throw fail(HttpStatus.BAD_REQUEST,"Не удалось прочитать фотографию JPEG.");
        }
    }
    static String imageUrl(String value) {
        if (value == null || value.isBlank()) return value;
        try {
            var url=java.net.URI.create(value.strip());
            check("https".equalsIgnoreCase(url.getScheme()) && url.getHost()!=null && url.getUserInfo()==null,
                "Укажите HTTPS-ссылку на изображение.");
            return value.strip();
        } catch (IllegalArgumentException e) {
            throw fail(HttpStatus.BAD_REQUEST,"Укажите действительную ссылку на изображение.");
        }
    }
    static BigDecimal strength(Product p) {
        return "Под-системы".equalsIgnoreCase(p.category.strip()) ? BigDecimal.ZERO : p.strength;
    }
    void validateProduct(Product p) {
        field(p.name,120,"Название"); field(p.category,80,"Категория");
        check(p.description!=null && p.description.length()<=2000,"Описание должно быть до 2000 символов.");
        check(p.price!=null && p.price.signum()>0 && p.price.compareTo(new BigDecimal("99999999"))<=0 && p.price.stripTrailingZeros().scale()<=2,"Проверьте цену.");
        check(p.stock!=null && p.stock>=0 && p.stock<=1000000,"Проверьте остаток.");
        check(p.brand==null || p.brand.length()<=120,"Название бренда слишком длинное.");
        check(p.flavor==null || p.flavor.length()<=160,"Название варианта слишком длинное.");
        check(p.strength==null || p.strength.signum()>=0 && p.strength.compareTo(new BigDecimal("999999"))<=0 && p.strength.stripTrailingZeros().scale()<=2,"Проверьте крепость.");
        check(p.availability==null || p.availability>=0 && p.availability<=1000000,"Проверьте исходное количество.");
        check(p.color!=null && p.color.matches("#[A-Fa-f0-9]{6}"),"Проверьте цвет.");
    }
    @Transactional @PostMapping("/admin/products") Map<String,Object> createProduct(@RequestBody Product p,HttpServletRequest req) {
        require(req,"ADMIN"); validateProduct(p);
        var row=db.queryForMap("INSERT INTO product(name,category,description,price,stock,color,brand,flavor,strength,availability,image_url) VALUES(?,?,?,?,?,?,?,?,?,?,nullif(?,'')) RETURNING *",p.name.strip(),p.category.strip(),p.description.strip(),p.price,p.stock,p.color,p.brand,p.flavor,strength(p),p.availability,imageUrl(p.imageUrl));
        savePhoto((Long)row.get("id"),p.photo);
        return row;
    }
    @Transactional @PutMapping("/admin/products/{id}") Map<String,Object> updateProduct(@PathVariable long id,@RequestBody Product p,HttpServletRequest req) {
        require(req,"ADMIN"); validateProduct(p);
        var rows=db.queryForList("UPDATE product SET name=?,category=?,description=?,price=?,stock=?,color=?,brand=coalesce(?,brand),flavor=coalesce(?,flavor),strength=coalesce(?,strength),availability=coalesce(?,availability),image_url=nullif(coalesce(?,image_url),'') WHERE id=? AND NOT archived RETURNING *",p.name.strip(),p.category.strip(),p.description.strip(),p.price,p.stock,p.color,p.brand,p.flavor,strength(p),p.availability,imageUrl(p.imageUrl),id);
        if(rows.isEmpty()) throw fail(HttpStatus.NOT_FOUND,"Товар не найден.");
        savePhoto(id,p.photo);
        return rows.getFirst();
    }
    @GetMapping("/admin/users") List<Map<String,Object>> users(HttpServletRequest req) {
        require(req,"ADMIN"); return db.queryForList("SELECT id,name,email,role,channel,destination FROM member ORDER BY id");
    }
    @PatchMapping("/admin/users/{id}") Map<String,Object> setSeller(@PathVariable long id,@RequestBody Staff s,HttpServletRequest req) {
        require(req,"ADMIN");
        boolean seller="SELLER".equals(s.role);
        check(seller || "CUSTOMER".equals(s.role),"Проверьте роль.");
        String channel=null, destination=null;
        if(seller) {
            channel=s.channel; destination=field(s.destination,254,"Контакт продавца");
            if("EMAIL".equals(channel)) check(validEmail(destination),"Проверьте email продавца.");
            else if("TELEGRAM".equals(channel)) check(destination.matches("-?[1-9][0-9]{0,18}"),"Введите числовой chat_id.");
            else throw fail(HttpStatus.BAD_REQUEST,"Выберите канал уведомлений.");
        }
        var rows=db.queryForList("UPDATE member SET role=?,channel=?,destination=? WHERE id=? AND role<>'ADMIN' RETURNING id,name,email,role,channel,destination",s.role,channel,destination,id);
        if(rows.isEmpty()) throw fail(HttpStatus.CONFLICT,"Невозможно изменить эту учётную запись.");
        return rows.getFirst();
    }

    static final String ORDER_COLUMNS="id,created_at AS \"createdAt\",status,total,name,phone,comment";
    List<Map<String,Object>> withItems(List<Map<String,Object>> orders) {
        if (orders.isEmpty()) return orders;
        Map<Long,List<Map<String,Object>>> grouped=new HashMap<>();
        String placeholders=String.join(",",Collections.nCopies(orders.size(),"?"));
        for(var row:db.queryForList("SELECT purchase_id,name,quantity,price FROM purchase_item WHERE purchase_id IN ("+placeholders+") ORDER BY purchase_id,product_id",orders.stream().map(o->o.get("id")).toArray())) {
            Long key=(Long)row.remove("purchase_id");
            grouped.computeIfAbsent(key,k->new ArrayList<>()).add(row);
        }
        orders.forEach(o->o.put("items",grouped.getOrDefault(o.get("id"),List.of())));
        return orders;
    }
    Map<String,Object> order(long id) {
        return withItems(db.queryForList("SELECT "+ORDER_COLUMNS+" FROM purchase WHERE id=?",id)).getFirst();
    }
    @GetMapping("/orders") List<Map<String,Object>> history(HttpServletRequest req) {
        return withItems(db.queryForList("SELECT "+ORDER_COLUMNS+" FROM purchase WHERE buyer=? ORDER BY id DESC",require(req).id));
    }
    @GetMapping("/staff/orders") List<Map<String,Object>> staffOrders(HttpServletRequest req) {
        require(req,"ADMIN","SELLER"); return withItems(db.queryForList("SELECT "+ORDER_COLUMNS+" FROM purchase ORDER BY id DESC"));
    }
    @Transactional @PostMapping("/orders") Map<String,Object> checkout(@RequestBody Checkout c,HttpServletRequest req) {
        Member member=require(req);
        check(c.requestId!=null,"Отсутствует идентификатор заказа.");
        String phone=field(c.phone,32,"Телефон");
        check(phone.matches("[+0-9() .-]+") && phone.replaceAll("[^0-9]","").matches("[0-9]{7,15}"),"Проверьте номер телефона.");
        String comment=Objects.toString(c.comment,"").strip();
        check(comment.length()<=1000,"Сократите комментарий до 1000 символов.");
        check(c.items!=null && !c.items.isEmpty() && c.items.size()<=100,"Проверьте корзину.");
        TreeMap<Long,Integer> items=new TreeMap<>();
        for(Item i:c.items) {
            check(i!=null && i.productId!=null && i.quantity!=null && i.quantity>0 && i.quantity<=99,"Количество должно быть от 1 до 99.");
            check(items.put(i.productId,i.quantity)==null,"Повтор позиции в корзине.");
        }
        var ids=db.queryForList("INSERT INTO purchase(buyer,request_id,name,phone,comment) VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING RETURNING id",Long.class,member.id,c.requestId,member.name,phone,comment);
        if(ids.isEmpty()) return order(db.queryForObject("SELECT id FROM purchase WHERE buyer=? AND request_id=?",Long.class,member.id,c.requestId));
        long id=ids.getFirst();
        for(var line:items.entrySet()) {
            var goods=db.queryForList("UPDATE product SET stock=stock-? WHERE id=? AND NOT archived AND stock>=? RETURNING name,price",line.getValue(),line.getKey(),line.getValue());
            if(goods.isEmpty()) throw fail(HttpStatus.CONFLICT,"Остаток изменился. Обновите корзину.");
            var p=goods.getFirst();
            db.update("INSERT INTO purchase_item(purchase_id,product_id,name,price,quantity) VALUES(?,?,?,?,?)",id,line.getKey(),p.get("name"),p.get("price"),line.getValue());
        }
        db.update("UPDATE purchase SET total=(SELECT SUM(price*quantity) FROM purchase_item WHERE purchase_id=?) WHERE id=?",id,id);
        db.update("INSERT INTO notice(purchase_id,recipient) SELECT ?,id FROM member WHERE role='SELLER'",id);
        return order(id);
    }

    @Transactional @PatchMapping("/staff/orders/{id}") Map<String,Object> changeStatus(@PathVariable long id,@RequestBody Status s,HttpServletRequest req) {
        require(req,"SELLER","ADMIN");
        var rows=db.queryForList("SELECT status FROM purchase WHERE id=? FOR UPDATE",String.class,id);
        if(rows.isEmpty()) throw fail(HttpStatus.NOT_FOUND,"Заказ не найден.");
        String old=rows.getFirst();
        if(old.equals(s.status)) return order(id);
        boolean active=old.equals("NEW") || old.equals("READY");
        if (!(old.equals("NEW") && "READY".equals(s.status) || old.equals("READY") && "DONE".equals(s.status) || active && "CANCELLED".equals(s.status)))
            throw fail(HttpStatus.CONFLICT,"Такое изменение статуса недоступно.");
        if("CANCELLED".equals(s.status)) {
            for(var i:db.queryForList("SELECT product_id,quantity FROM purchase_item WHERE purchase_id=? ORDER BY product_id",id))
                db.update("UPDATE product SET stock=stock+? WHERE id=? AND NOT archived",i.get("quantity"),i.get("product_id"));
        }
        db.update("UPDATE purchase SET status=? WHERE id=?",s.status,id);
        return order(id);
    }
}
