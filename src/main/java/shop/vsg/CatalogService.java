package shop.vsg;

import java.math.BigDecimal;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static shop.vsg.Models.*;
import static shop.vsg.Rules.*;

@Service
class CatalogService {
    private final CatalogRepository catalog;
    CatalogService(CatalogRepository catalog) { this.catalog=catalog; }
    CatalogSlice<Map<String,Object>> list(Window w,boolean staff,String q,String category,String brand,BigDecimal strength,String sort) {
        return catalog.catalog(w,staff,q,category,brand,strength,sort);
    }
    Slice<Map<String,Object>> adminList(Window w,String query) {
        return catalog.adminCatalog(w,query);
    }
    Map<String,Object> one(long id,boolean staff) {
        var p=catalog.one(id,staff);
        if(p==null) throw fail(HttpStatus.NOT_FOUND,"Товар не найден.");
        return p;
    }
    List<String> categories() { return catalog.categories(); }
    List<BigDecimal> strengths(String category) { return catalog.strengths(category); }
    List<String> brands(String category) { return catalog.brands(category); }
    byte[] photo(long id) {
        var bytes=catalog.photo(id);
        if(bytes==null) throw fail(HttpStatus.NOT_FOUND,"Фото отсутствует.");
        return bytes;
    }
    void savePhoto(long id, String photo) {
        if (photo == null) return;
        if (photo.isEmpty()) {
            catalog.photo(id,null);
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
            catalog.photo(id,bytes);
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
        return "Под-системы".equalsIgnoreCase(p.category().strip()) ? BigDecimal.ZERO : p.strength();
    }
    void validateProduct(Product p) {
        field(p.name(),120,"Название"); field(p.category(),80,"Категория");
        check(p.description()!=null && p.description().length()<=2000,"Описание должно быть до 2000 символов.");
        check(p.price()!=null && p.price().signum()>0 && p.price().compareTo(new BigDecimal("99999999"))<=0 && p.price().stripTrailingZeros().scale()<=2,"Проверьте цену.");
        check(p.stock()!=null && p.stock()>=0 && p.stock()<=1000000,"Проверьте остаток.");
        check(p.brand()==null || p.brand().length()<=120,"Название бренда слишком длинное.");
        check(p.flavor()==null || p.flavor().length()<=160,"Название варианта слишком длинное.");
        check(p.strength()==null || p.strength().signum()>=0 && p.strength().compareTo(new BigDecimal("999999"))<=0 && p.strength().stripTrailingZeros().scale()<=2,"Проверьте крепость.");
        check(p.availability()==null || p.availability()>=0 && p.availability()<=1000000,"Проверьте исходное количество.");
        check(p.color()!=null && p.color().matches("#[A-Fa-f0-9]{6}"),"Проверьте цвет.");
    }
    @Transactional public Map<String,Object> save(Long id,Product p) {
        validateProduct(p);
        Product normalized=new Product(p.name().strip(),p.category().strip(),p.description().strip(),p.price(),p.stock(),p.color(),p.photo(),
            p.brand(),p.flavor(),strength(p),p.availability(),imageUrl(p.imageUrl()));
        if(id==null) id=catalog.insert(normalized);
        else if(!catalog.update(id,normalized)) throw fail(HttpStatus.NOT_FOUND,"Товар не найден.");
        savePhoto(id,p.photo());
        return one(id,true);
    }
    void archive(long id) { if(!catalog.archive(id)) throw fail(HttpStatus.NOT_FOUND,"Товар не найден."); }
}
