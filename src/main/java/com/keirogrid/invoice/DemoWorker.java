package com.keirogrid.invoice;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="keirogrid.demo.worker-enabled",havingValue="true",matchIfMissing=true)
public class DemoWorker {
    private final DemoProcessingAdapter demo;
    public DemoWorker(DemoProcessingAdapter demo){this.demo=demo;}
    @Scheduled(fixedDelay=1000)
    public void run(){
        try {demo.processDue();}
        catch(org.springframework.dao.DataAccessException ex){org.slf4j.LoggerFactory.getLogger(DemoWorker.class).warn("DEMO worker database unavailable");}
    }
}
