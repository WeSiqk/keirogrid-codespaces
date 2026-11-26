package com.keirogrid.merchant;

import com.keirogrid.identity.domain.EmailAddress;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MerchantService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final com.keirogrid.merchant.persistence.StoreRepository stores;
    public MerchantService(JdbcTemplate db,PlatformTransactionManager manager,com.keirogrid.merchant.persistence.StoreRepository stores) {
        this.db=db;tx=new TransactionTemplate(manager);this.stores=stores;
    }

    public Profile profile(UUID user) {
        var found=db.query("SELECT * FROM merchants WHERE owner_user_id=?",this::profileRow,user);
        if(found.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return found.getFirst();
    }

    public void updateProfile(UUID user,String name,String description,String contact,String locale,String timezone,long version,UUID requestId) {
        text(name,2,100);text(description,0,1000);
        String email=EmailAddress.parse(contact).display();
        if(!"ru".equals(locale) || version<0) throw new IllegalArgumentException("Invalid profile");
        try {ZoneId.of(timezone);} catch(Exception ex) {throw new IllegalArgumentException("Invalid timezone");}
        tx.executeWithoutResult(status->{
            Profile profile=locked(user);active(profile);
            int updated=db.update("UPDATE merchants SET display_name=?,description=?,contact_email=?,locale=?,timezone=?,version=version+1,updated_at=now() WHERE owner_user_id=? AND version=?",
                    name.strip(),description,email,locale,timezone,user,version);
            if(updated!=1) throw new ResponseStatusException(HttpStatus.CONFLICT);
            audit(user,profile.id,"MERCHANT_UPDATED",profile.id,requestId);
        });
    }

    public List<Store> stores(UUID user) {
        return stores.findAllByMerchantIdOrderByCreatedAtDescIdAsc(profile(user).id).stream().map(this::storeView).toList();
    }
    public Store store(UUID user,UUID id) {
        return stores.findByIdAndMerchantId(id,profile(user).id).map(this::storeView)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public UUID createStore(UUID user,String name,String description,String website,String support,UUID requestId) {
        text(name,2,100);text(description,0,500);
        String url=website(website),email=EmailAddress.parse(support).display();
        return tx.execute(status->{
            Profile merchant=locked(user);
            active(merchant);
            if(db.queryForObject("SELECT count(*) FROM stores WHERE merchant_id=?",Long.class,merchant.id)>=5) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Store limit reached");
            }
            UUID id=UUID.randomUUID();
            stores.saveAndFlush(new com.keirogrid.merchant.persistence.StoreEntity(id,merchant.id,name.strip(),description,url,email));
            audit(user,merchant.id,"STORE_CREATED",id,requestId);
            return id;
        });
    }

    public void updateStore(UUID user,UUID id,String name,String description,String website,String support,long version,UUID requestId) {
        text(name,2,100);text(description,0,500);
        if(version<0) throw new IllegalArgumentException("Invalid store version");
        String url=website(website),email=EmailAddress.parse(support).display();
        tx.executeWithoutResult(status->{
            Profile merchant=locked(user);active(merchant);
            Store existing=store(user,id);
            if(existing.status.equals("SUSPENDED")) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            int updated=db.update("UPDATE stores SET name=?,description=?,website_url=?,support_email=?,version=version+1,updated_at=now() WHERE id=? AND merchant_id=? AND version=?",
                    name.strip(),description,url,email,id,merchant.id,version);
            if(updated!=1) throw new ResponseStatusException(HttpStatus.CONFLICT);
            audit(user,merchant.id,"STORE_UPDATED",id,requestId);
        });
    }

    public void changeStoreStatus(UUID user,UUID id,String desired,long version,UUID requestId) {
        if(!List.of("ACTIVE","ARCHIVED").contains(desired) || version<0) throw new IllegalArgumentException("Invalid store status");
        tx.executeWithoutResult(status->{
            Profile merchant=locked(user);active(merchant);
            Store existing=store(user,id);
            if(existing.status.equals("SUSPENDED")) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            int updated=db.update("UPDATE stores SET status=?,version=version+1,updated_at=now() WHERE id=? AND merchant_id=? AND version=?",
                    desired,id,merchant.id,version);
            if(updated!=1) throw new ResponseStatusException(HttpStatus.CONFLICT);
            audit(user,merchant.id,"STORE_"+desired,id,requestId);
        });
    }

    private Profile locked(UUID user) {
        var found=db.query("SELECT * FROM merchants WHERE owner_user_id=? FOR UPDATE",this::profileRow,user);
        if(found.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return found.getFirst();
    }
    private static void active(Profile merchant) {if(!merchant.status.equals("ACTIVE")) throw new ResponseStatusException(HttpStatus.FORBIDDEN);}
    private static void text(String value,int min,int max) {
        if(value==null || value.length()>max || value.strip().length()<min || value.codePoints().anyMatch(code->Character.isISOControl(code)&&code!='\n'&&code!='\r'&&code!='\t')) {
            throw new IllegalArgumentException("Invalid merchant field");
        }
    }
    private static String website(String value) {
        if(value==null || value.isBlank()) return null;
        if(value.length()>2048) throw new IllegalArgumentException("Invalid website");
        try {
            var url=URI.create(value.strip());
            if(!"https".equalsIgnoreCase(url.getScheme()) || url.getHost()==null || url.getRawUserInfo()!=null
                    || url.getPort()==0 || url.getPort()>65535) throw new IllegalArgumentException();
            return url.toASCIIString();
        } catch(IllegalArgumentException ex) {throw new IllegalArgumentException("Invalid website");}
    }
    private void audit(UUID user,UUID merchant,String action,UUID target,UUID requestId) {
        db.update("INSERT INTO audit_events(id,occurred_at,actor_id,merchant_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,?,?,'MERCHANT',?,'SUCCESS',?)",
                UUID.randomUUID(),user,merchant,action,target,requestId);
    }
    private Profile profileRow(ResultSet row,int index) throws SQLException {
        return new Profile(row.getObject("id",UUID.class),row.getString("display_name"),row.getString("description"),row.getString("contact_email"),
                row.getString("locale"),row.getString("timezone"),row.getString("status"),row.getLong("version"));
    }
    private Store storeView(com.keirogrid.merchant.persistence.StoreEntity row) {
        return new Store(row.getId(),row.getName(),row.getDescription(),row.getWebsite(),row.getSupportEmail(),row.getStatus(),row.getVersion());
    }
    public record Profile(UUID id,String name,String description,String contactEmail,String locale,String timezone,String status,long version) {}
    public record Store(UUID id,String name,String description,String website,String supportEmail,String status,long version) {}
}
