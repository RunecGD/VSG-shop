package shop.vsg;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static shop.vsg.Models.*;

@Repository
class CatalogRepository {
    private final JdbcTemplate db;
    CatalogRepository(JdbcTemplate db) { this.db=db; }
    private static final String FIELDS="""
        p.id,p.name,p.category,p.description,p.price,p.color,p.brand,p.flavor,p.strength,
        p.image_url AS "imageUrl",(p.stock>0) AS "inStock",
        EXISTS(SELECT 1 FROM product_photo ph WHERE ph.product_id=p.id) AS "hasPhoto"
        """;
    private String fields(boolean staff) { return FIELDS+(staff?",p.stock,p.availability":""); }
    Slice<Map<String,Object>> catalog(Window w,boolean staff,String query,String category,String brand,String sort,boolean available) {
        List<Object> args=new ArrayList<>();
        StringBuilder from=new StringBuilder(" FROM product p WHERE NOT archived");
        if(!query.isBlank()) {
            from.append(" AND concat_ws(' ',p.name,p.description,p.brand,p.flavor,p.category) ILIKE ?");
            args.add("%"+query.strip()+"%");
        }
        if(!category.isBlank()) { from.append(" AND p.category=?"); args.add(category); }
        if(!brand.isBlank()) { from.append(" AND p.brand=?"); args.add(brand); }
        if(available) from.append(" AND p.stock>0");
        String order=switch(sort) {
            case "price_asc" -> "p.price,p.id";
            case "price_desc" -> "p.price DESC,p.id";
            case "name" -> "p.name,p.id";
            default -> "p.id DESC";
        };
        long total=db.queryForObject("SELECT count(*)"+from,Long.class,args.toArray());
        args.add(w.size()); args.add(w.offset());
        var products=db.queryForList("SELECT "+fields(staff)+from+" ORDER BY "+order+" LIMIT ? OFFSET ?",args.toArray());
        return new Slice<>(products,total,w.page(),w.size());
    }
    Map<String,Object> one(long id,boolean staff) {
        return db.queryForList("SELECT "+fields(staff)+" FROM product p WHERE NOT archived AND id=?",id).stream().findFirst().orElse(null);
    }
    List<String> categories() { return db.queryForList("SELECT DISTINCT category FROM product WHERE NOT archived ORDER BY category",String.class); }
    List<String> brands(String category) {
        return db.queryForList("SELECT DISTINCT brand FROM product WHERE NOT archived AND nullif(trim(brand),'') IS NOT NULL AND (?='' OR category=?) ORDER BY brand",String.class,category,category);
    }
    byte[] photo(long id) { return db.queryForList("SELECT jpeg FROM product_photo WHERE product_id=?",byte[].class,id).stream().findFirst().orElse(null); }
    void photo(long id,byte[] jpeg) {
        if(jpeg==null) db.update("DELETE FROM product_photo WHERE product_id=?",id);
        else db.update("INSERT INTO product_photo(product_id,jpeg) VALUES(?,?) ON CONFLICT(product_id) DO UPDATE SET jpeg=excluded.jpeg",id,jpeg);
    }
    long insert(Product p) {
        return db.queryForObject("""
            INSERT INTO product(name,category,description,price,stock,color,brand,flavor,strength,availability,image_url)
            VALUES(?,?,?,?,?,?,?,?,?,?,nullif(?,'')) RETURNING id
            """,Long.class,p.name(),p.category(),p.description(),p.price(),p.stock(),p.color(),p.brand(),p.flavor(),p.strength(),p.availability(),p.imageUrl());
    }
    boolean update(long id,Product p) {
        return db.update("""
            UPDATE product SET name=?,category=?,description=?,price=?,stock=?,color=?,brand=coalesce(?,brand),
            flavor=coalesce(?,flavor),strength=coalesce(?,strength),availability=coalesce(?,availability),
            image_url=nullif(coalesce(?,image_url),'') WHERE id=? AND NOT archived
            """,p.name(),p.category(),p.description(),p.price(),p.stock(),p.color(),p.brand(),p.flavor(),p.strength(),p.availability(),p.imageUrl(),id)==1;
    }
    boolean archive(long id) { return db.update("UPDATE product SET archived=true WHERE id=? AND NOT archived",id)==1; }
}
