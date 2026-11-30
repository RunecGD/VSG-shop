package shop.vsg;

import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static shop.vsg.Models.*;
import static shop.vsg.Rules.*;

@Service
class AccountService {
    private final AccountRepository accounts;
    private final BCryptPasswordEncoder bcrypt;
    AccountService(AccountRepository accounts,BCryptPasswordEncoder bcrypt) { this.accounts=accounts; this.bcrypt=bcrypt; }

    Member current(HttpServletRequest req) {
        HttpSession session=req.getSession(false);
        if(session==null || !(session.getAttribute("uid") instanceof Long id)) return null;
        var m=accounts.identity(id);
        if(m==null || Boolean.TRUE.equals(m.get("blocked")) || !Objects.equals(m.get("session_version"),session.getAttribute("version"))) {
            session.invalidate(); return null;
        }
        return new Member(id,(String)m.get("name"),(String)m.get("email"),(String)m.get("role"));
    }
    Member require(HttpServletRequest req,String... roles) {
        Member m=current(req);
        if(m==null) throw fail(HttpStatus.UNAUTHORIZED,"Войдите в аккаунт.");
        if(roles.length>0 && !Arrays.asList(roles).contains(m.role())) throw fail(HttpStatus.FORBIDDEN,"Недостаточно прав.");
        return m;
    }
    Member signIn(HttpServletRequest req,long id) {
        var m=accounts.identity(id);
        if(Boolean.TRUE.equals(m.get("blocked"))) throw fail(HttpStatus.FORBIDDEN,"Аккаунт заблокирован.");
        logout(req);
        var session=req.getSession(true);
        session.setAttribute("uid",id);
        session.setAttribute("version",m.get("session_version"));
        return new Member(id,(String)m.get("name"),(String)m.get("email"),(String)m.get("role"));
    }
    void logout(HttpServletRequest req) { if(req.getSession(false)!=null) req.getSession(false).invalidate(); }
    Member register(Login body,HttpServletRequest req) {
        String name=field(body.name(),100,"Имя");
        String email=field(body.email(),254,"Email").toLowerCase(Locale.ROOT);
        check(validEmail(email),"Проверьте email.");
        check(validPassword(body.password()),"Пароль должен содержать от 8 символов и до 72 байт UTF-8.");
        try { return signIn(req,accounts.create(name,email,bcrypt.encode(body.password()))); }
        catch(DuplicateKeyException e) { throw fail(HttpStatus.CONFLICT,"Этот email уже зарегистрирован."); }
    }
    Member login(Login body,HttpServletRequest req) {
        var user=accounts.credentials(field(body.email(),254,"Email").toLowerCase(Locale.ROOT));
        if(!validPassword(body.password()) || user==null || !bcrypt.matches(body.password(),(String)user.get("hash")))
            throw fail(HttpStatus.UNAUTHORIZED,"Проверьте email и пароль.");
        return signIn(req,(Long)user.get("id"));
    }
    Slice<Map<String,Object>> users(Window w,String query) { return accounts.users(w,query); }

    @Transactional
    public Map<String,Object> updateUser(Member actor,long id,Staff change) {
        accounts.lockRoleChanges();
        var currentActor=accounts.identity(actor.id());
        if(currentActor==null || !"ADMIN".equals(currentActor.get("role")) || Boolean.TRUE.equals(currentActor.get("blocked")))
            throw fail(HttpStatus.FORBIDDEN,"Недостаточно прав.");
        var old=accounts.lockedUser(id);
        if(old==null) throw fail(HttpStatus.NOT_FOUND,"Пользователь не найден.");
        String role=Objects.requireNonNullElse(change.role(),(String)old.get("role"));
        check(Set.of("CUSTOMER","ADMIN","SELLER").contains(role),"Проверьте роль.");
        boolean blocked=Objects.requireNonNullElse(change.blocked(),(Boolean)old.get("blocked"));
        if(id==actor.id() && (blocked || !role.equals("ADMIN"))) throw fail(HttpStatus.CONFLICT,"Нельзя заблокировать себя или снять свою роль администратора.");
        String dest=null;
        if(role.equals("SELLER") && blocked && change.destination()==null && !"TELEGRAM".equals(old.get("channel"))) {
            dest=null;
        } else if(role.equals("SELLER")) {
            dest=change.destination()==null ? (String)old.get("destination") : change.destination().strip();
            check(dest!=null && dest.matches("-?[1-9][0-9]{0,18}"),"Укажите числовой chat_id Telegram.");
        }
        return accounts.update(id,role,dest,blocked);
    }
}
