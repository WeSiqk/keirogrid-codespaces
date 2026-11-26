package com.keirogrid.invoice;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Typed application port. P0 has only a local DEMO adapter; no remote URLs or credentials enter commands. */
public interface ProcessingGateway {
    Invoice createInvoice(CreateCommand command,String submissionKey);
    Invoice getInvoice(UUID invoiceId,UUID merchantReference);
    Invoice cancelInvoice(UUID invoiceId,UUID merchantReference,UUID actor,long version,UUID requestId);
    Capabilities getCapabilities();
    record CreateCommand(UUID merchantId,UUID storeId,UUID actor,String orderId,String title,String description,
            BigDecimal amount,int expiresInSeconds,UUID requestId) {}
    record Event(String type,String oldStatus,String status,Instant occurredAt) {}
    record Invoice(UUID id,UUID storeId,String storeName,String orderId,String title,String description,BigDecimal amount,
            String status,Instant createdAt,Instant expiresAt,long version,String checkoutUrl,List<Event> events) {
        @Override public String toString(){return "DemoInvoice[redacted]";}
    }
    record Capabilities(String mode,String asset,boolean simulation) {}
}
