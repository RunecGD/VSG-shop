package shop.vsg;

import java.util.*;
import java.math.BigDecimal;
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
    private static final String AVAILABLE = "NOT archived AND stock>0";
    private void addSearch(StringBuilder from,List<Object> args,String query) {
        if(!query.isBlank()) {
            from.append(" AND concat_ws(' ',p.name,p.description,p.brand,p.flavor,p.category) ILIKE ?");
            args.add("%"+query.strip()+"%");
        }
    }
    CatalogSlice<Map<String,Object>> catalog(Window w,boolean staff,String query,String category,String brand,BigDecimal strength,String sort) {
        List<Object> args=new ArrayList<>();
        StringBuilder from=new StringBuilder(" FROM product p WHERE "+AVAILABLE);
        addSearch(from,args,query);
        if(!category.isBlank()) { from.append(" AND p.category=?"); args.add(category); }
        if(!brand.isBlank()) { from.append(" AND p.brand=?"); args.add(brand); }
        if(strength!=null) { from.append(" AND p.strength=?"); args.add(strength); }
        String order=switch(sort) {
            case "price_asc" -> "p.price,p.id";
            case "price_desc" -> "p.price DESC,p.id";
            case "name" -> "p.name,p.id";
            default -> "p.id DESC";
        };
        args.add(w.size()+1); args.add(w.offset());
        var products=db.queryForList("SELECT "+fields(staff)+from+" ORDER BY "+order+" LIMIT ? OFFSET ?",args.toArray());
        boolean hasNext=products.size()>w.size();
        if(hasNext) products=products.subList(0,w.size());
        return new CatalogSlice<>(products,hasNext,w.page(),w.size());
    }
    Slice<Map<String,Object>> adminCatalog(Window w,String query) {
        List<Object> args=new ArrayList<>();
        StringBuilder from=new StringBuilder(" FROM product p WHERE NOT archived");
        addSearch(from,args,query);
        long total=db.queryForObject("SELECT count(*)"+from,Long.class,args.toArray());
        args.add(w.size()); args.add(w.offset());
        var products=db.queryForList("SELECT "+fields(true)+from+" ORDER BY p.id DESC LIMIT ? OFFSET ?",args.toArray());
        return new Slice<>(products,total,w.page(),w.size());
    }
    Map<String,Object> one(long id,boolean staff) {
        return db.queryForList("SELECT "+fields(staff)+" FROM product p WHERE NOT archived AND id=?",id).stream().findFirst().orElse(null);
    }
    List<String> categories() { return db.queryForList("SELECT DISTINCT category FROM product WHERE "+AVAILABLE+" ORDER BY category",String.class); }
    List<BigDecimal> strengths(String category) {
        return db.queryForList("SELECT DISTINCT strength FROM product WHERE "+AVAILABLE+
            " AND category=? AND strength IS NOT NULL ORDER BY strength",BigDecimal.class,category);
    }
    List<String> brands(String category) {
        return db.queryForList("SELECT DISTINCT brand FROM product WHERE "+AVAILABLE+" AND nullif(trim(brand),'') IS NOT NULL AND (?='' OR category=?) ORDER BY brand",String.class,category,category);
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
