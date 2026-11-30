package shop.vsg;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static shop.vsg.Models.*;

@Repository
class AccountRepository {
    private final JdbcTemplate db;
    AccountRepository(JdbcTemplate db) { this.db=db; }
    private static final String USER_FIELDS="id,name,email,role,channel,destination,blocked,telegram_username";
    Map<String,Object> identity(long id) {
        return db.queryForList("SELECT id,name,email,role,blocked,session_version,telegram_subject,telegram_username FROM member WHERE id=?",id).stream().findFirst().orElse(null);
    }
    Map<String,Object> credentials(String email) {
        return db.queryForList("SELECT id,hash FROM member WHERE email=? AND role='ADMIN' AND hash IS NOT NULL",email).stream().findFirst().orElse(null);
    }
    long upsertTelegram(String subject,String name,String username,Long telegramId) {
        return db.queryForObject("""
            INSERT INTO member(telegram_subject,name,telegram_username,telegram_id,role)
            VALUES(?,?,?,?,'CUSTOMER')
            ON CONFLICT (telegram_subject) DO UPDATE
            SET name=excluded.name,telegram_username=excluded.telegram_username,
                telegram_id=coalesce(excluded.telegram_id,member.telegram_id)
            RETURNING id
            """,Long.class,subject,name,username,telegramId);
    }
    Slice<Map<String,Object>> users(Window window,String search) {
        String pattern="%"+search+"%";
        String usernamePattern="%"+search.strip().replaceFirst("^@", "")+"%";
        String from=" FROM member WHERE email ILIKE ? OR name ILIKE ? OR telegram_username ILIKE ?";
        return new Slice<>(db.queryForList("SELECT "+USER_FIELDS+from+" ORDER BY id DESC LIMIT ? OFFSET ?",pattern,pattern,usernamePattern,window.size(),window.offset()),
            db.queryForObject("SELECT COUNT(*)"+from,Long.class,pattern,pattern,usernamePattern),window.page(),window.size());
    }
    void lockRoleChanges() { db.queryForList("SELECT pg_advisory_xact_lock(714973141)"); }
    Map<String,Object> lockedUser(long id) {
        return db.queryForList("SELECT "+USER_FIELDS+" FROM member WHERE id=? FOR UPDATE",id).stream().findFirst().orElse(null);
    }
    Map<String,Object> update(long id,String role,String destination,boolean blocked) {
        String channel=destination==null?null:"TELEGRAM";
        return db.queryForMap("""
            UPDATE member SET role=?,channel=?,destination=?,session_version=session_version+
                CASE WHEN blocked<>? THEN 1 ELSE 0 END,blocked=? WHERE id=? RETURNING
            """+USER_FIELDS,role,channel,destination,blocked,blocked,id);
    }
}
