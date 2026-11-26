package com.keirogrid.invoice;

import com.keirogrid.identity.domain.ActionToken;
import com.keirogrid.identity.service.IdentityRateLimiter;
import com.keirogrid.platform.web.RequestLimitExceeded;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class PublicCheckoutService {
    private final JdbcTemplate db;
    private final IdentityRateLimiter limits;
    private final Clock clock;
    public PublicCheckoutService(JdbcTemplate db,IdentityRateLimiter limits,Clock clock){this.db=db;this.limits=limits;this.clock=clock;}
    public Checkout get(String raw,String ip) {
        // Invalid tokens still consume the IP budget; neither raw tokens nor client IPs enter Redis keys.
        String digest;
        try {digest=ActionToken.parse(raw).digest();}
        catch(IllegalArgumentException ex){if(!limits.checkout("invalid",ip)) throw new RequestLimitExceeded(60);throw DemoProcessingAdapter.missing();}
        if(!limits.checkout(digest,ip)) throw new RequestLimitExceeded(60);
        var rows=db.query("SELECT s.name,i.title,i.description,i.amount,i.status,i.expires_at FROM invoices i JOIN stores s ON s.id=i.store_id AND s.merchant_id=i.merchant_id WHERE i.public_token_hash=?",
                (r,n)->new Checkout(r.getString("name"),r.getString("title"),r.getString("description"),r.getBigDecimal("amount").toPlainString(),"DEMO_USDT","DEMO",r.getString("status"),r.getObject("expires_at",OffsetDateTime.class).toInstant().toString(),clock.instant().toString()),digest);
        if(rows.isEmpty()) throw DemoProcessingAdapter.missing();return rows.getFirst();
    }
    public record Checkout(String storeName,String title,String description,String amount,String asset,String mode,String status,String expiresAt,String serverNow) {}
}
