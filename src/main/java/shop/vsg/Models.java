package shop.vsg;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

final class Models {
    record Login(String email,String password) {}
    record Item(Long productId,Integer quantity) {}
    record Checkout(List<Item> items,String comment,LocalDateTime pickupAt,UUID requestId) {}
    record Status(String status) {}
    record Staff(String role,String destination,Boolean blocked) {}
    record Product(String name,String category,String description,BigDecimal price,Integer stock,String color,String photo,
                   String brand,String flavor,BigDecimal strength,Integer availability,String imageUrl) {}
    record Member(long id,String name,String email,String role,String telegramUsername) {
        boolean staff() { return role.equals("ADMIN"); }
    }
    record Slice<T>(List<T> items,long total,int page,int size) {}
    record CatalogSlice<T>(List<T> items,boolean hasNext,int page,int size) {}
    record Window(int page,int size) {
        Window {
            Rules.check(page>=0 && size>=1 && size<=100,"Проверьте номер и размер страницы.");
        }
        long offset() { return (long)page*size; }
    }
}
