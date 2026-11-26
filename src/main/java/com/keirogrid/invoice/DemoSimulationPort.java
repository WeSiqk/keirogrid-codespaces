package com.keirogrid.invoice;

import java.util.UUID;

public interface DemoSimulationPort {
    ProcessingGateway.Invoice simulate(UUID invoiceId,UUID merchant,UUID actor,String outcome,long version,UUID requestId);
}
