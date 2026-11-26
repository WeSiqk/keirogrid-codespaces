package com.keirogrid.platform.configuration;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Bounded-cardinality gauges; never tag metrics with an address, token or object ID. */
@Component
public final class QueueMetrics {
    private final JdbcTemplate db;
    public QueueMetrics(JdbcTemplate db,MeterRegistry registry){
        this.db=db;
        Gauge.builder("keirogrid.mail.backlog",this,value->value.count("SELECT count(*) FROM mail_jobs WHERE status IN ('READY','CLAIMED')")).register(registry);
        Gauge.builder("keirogrid.mail.failed",this,value->value.count("SELECT count(*) FROM mail_jobs WHERE status='FAILED'")).register(registry);
        Gauge.builder("keirogrid.demo.backlog",this,value->value.count("SELECT count(*) FROM demo_jobs WHERE status IN ('READY','CLAIMED','FAILED')")).register(registry);
        Gauge.builder("keirogrid.mail.oldest.seconds",this,value->value.count("SELECT greatest(coalesce(extract(epoch FROM now()-min(created_at)),0),0) FROM mail_jobs WHERE status IN ('READY','CLAIMED')")).register(registry);
        Gauge.builder("keirogrid.demo.overdue.seconds",this,value->value.count("SELECT greatest(coalesce(extract(epoch FROM now()-min(due_at)),0),0) FROM demo_jobs WHERE status IN ('READY','CLAIMED','FAILED')")).register(registry);
    }
    private double count(String sql){try{return db.queryForObject(sql,Double.class);}catch(org.springframework.dao.DataAccessException ex){return Double.NaN;}}
}
