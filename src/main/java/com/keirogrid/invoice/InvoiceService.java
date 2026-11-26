package com.keirogrid.invoice;

import com.keirogrid.merchant.MerchantService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class InvoiceService {
    public static final List<String> STATUSES=List.of("OPEN","PENDING","PAID","FAILED","EXPIRED","CANCELLED");
    private final MerchantService merchants;
    private final ProcessingGateway gateway;
    private final DemoSimulationPort simulation;
    private final JdbcTemplate db;
    public InvoiceService(MerchantService merchants,ProcessingGateway gateway,DemoSimulationPort simulation,JdbcTemplate db) {
        this.merchants=merchants;this.gateway=gateway;this.simulation=simulation;this.db=db;
    }
    public ProcessingGateway.Invoice create(UUID user,UUID store,String order,String title,String description,String amount,int minutes,String key,UUID requestId) {
        if(amount==null || !amount.matches("[0-9]{1,7}(?:\\.[0-9]{1,6})?") || minutes<5 || minutes>1440) throw new IllegalArgumentException("Invalid amount or expiry");
        return gateway.createInvoice(new ProcessingGateway.CreateCommand(merchants.profile(user).id(),store,user,order,title,description,new BigDecimal(amount),minutes*60,requestId),key);
    }
    public ProcessingGateway.Invoice get(UUID user,UUID id){return gateway.getInvoice(id,merchants.profile(user).id());}
    public void cancel(UUID user,UUID id,long version,UUID requestId){gateway.cancelInvoice(id,merchants.profile(user).id(),user,version,requestId);}
    public void simulate(UUID user,UUID id,String outcome,long version,UUID requestId){simulation.simulate(id,merchants.profile(user).id(),user,outcome,version,requestId);}
    public ProcessingGateway.Capabilities capabilities(){return gateway.getCapabilities();}

    public Page list(UUID user,UUID store,String status,String order,String from,String until,String sort,int page,int size) {
        if(page<0 || page>10000 || size<1 || size>100 || order.length()>100 || order.codePoints().anyMatch(Character::isISOControl)
                || (!status.isEmpty()&&!STATUSES.contains(status))) throw new IllegalArgumentException("Invalid filter");
        var profile=merchants.profile(user);
        if(store!=null) merchants.store(user,store);
        String ordering=switch(sort){case "created-desc"->"i.created_at DESC,i.id";case "created-asc"->"i.created_at ASC,i.id";case "amount-desc"->"i.amount DESC,i.id";default->throw new IllegalArgumentException("Invalid sort");};
        var args=new ArrayList<Object>();args.add(profile.id());
        StringBuilder where=new StringBuilder(" WHERE i.merchant_id=?");
        if(store!=null){where.append(" AND i.store_id=?");args.add(store);}
        if(!status.isEmpty()){where.append(" AND i.status=?");args.add(status);}
        if(!order.isBlank()){where.append(" AND position(lower(?) in lower(i.external_order_id))>0");args.add(order.strip());}
        ZoneId zone=ZoneId.of(profile.timezone());
        if(!from.isEmpty()){where.append(" AND i.created_at>=?");args.add(LocalDate.parse(from).atStartOfDay(zone).toOffsetDateTime());}
        if(!until.isEmpty()){where.append(" AND i.created_at<?");args.add(LocalDate.parse(until).plusDays(1).atStartOfDay(zone).toOffsetDateTime());}
        if(!from.isEmpty()&&!until.isEmpty()&&LocalDate.parse(from).isAfter(LocalDate.parse(until))) throw new IllegalArgumentException("Invalid period");
        String statusAggregates=STATUSES.stream().map(value->"count(*) FILTER (WHERE i.status='"+value+"') AS count_"+value.toLowerCase(java.util.Locale.ROOT)).collect(java.util.stream.Collectors.joining(","));
        var aggregate=db.queryForMap("SELECT count(*) AS total,coalesce(sum(i.amount) FILTER (WHERE i.status='PAID'),0) AS paid,"+statusAggregates+" FROM invoices i"+where,args.toArray());
        long total=((Number)aggregate.get("total")).longValue();
        BigDecimal paid=(BigDecimal)aggregate.get("paid");
        var counts=STATUSES.stream().map(value->new StatusCount(value,((Number)aggregate.get("count_"+value.toLowerCase(java.util.Locale.ROOT))).longValue())).filter(value->value.count()>0).toList();
        var paged=new ArrayList<>(args);paged.add(size);paged.add(page*size);
        var rows=db.query("SELECT i.id,i.external_order_id,i.amount,i.status,i.created_at,i.expires_at,s.name FROM invoices i JOIN stores s ON s.id=i.store_id AND s.merchant_id=i.merchant_id"+where+" ORDER BY "+ordering+" LIMIT ? OFFSET ?",(r,n)->new Summary(r.getObject("id",UUID.class),r.getString("external_order_id"),r.getString("name"),r.getBigDecimal("amount"),r.getString("status"),r.getObject("created_at",OffsetDateTime.class),r.getObject("expires_at",OffsetDateTime.class)),paged.toArray());
        return new Page(rows,total,paid,counts,page,size,profile.timezone());
    }
    public record Summary(UUID id,String orderId,String storeName,BigDecimal amount,String status,OffsetDateTime createdAt,OffsetDateTime expiresAt) {}
    public record StatusCount(String status,long count) {}
    public record Page(List<Summary> rows,long total,BigDecimal paid,List<StatusCount> counts,int page,int size,String timezone) {}
}
