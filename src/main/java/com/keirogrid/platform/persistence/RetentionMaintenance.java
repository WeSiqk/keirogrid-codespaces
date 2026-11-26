package com.keirogrid.platform.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

/** Explicit operator process. The web runtime never receives retention/DDL credentials. */
public final class RetentionMaintenance {
    private RetentionMaintenance() {}
    public static void main(String[] args) {
        try {
            String password=Files.readString(Path.of(required("MIGRATOR_PASSWORD_FILE"))).strip();
            try(var connection=DriverManager.getConnection(required("DB_URL"),"keirogrid_migrator",password)) {
                int total=0;
                for(int batch=0;batch<10;batch++){int count=runBatch(connection);total+=count;if(count==0)break;}
                System.out.println("Retention completed; affected rows: "+total);
            }
        } catch(Exception ex){System.err.println("Retention failed; no partial batch committed");System.exit(1);}
    }
    public static int runBatch(Connection connection) throws SQLException {
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try(var sql=connection.createStatement()) {
            sql.setQueryTimeout(5);
            sql.execute("SET LOCAL search_path=keirogrid,pg_catalog");
            sql.execute("SET LOCAL lock_timeout='2s'");
            try(var result=sql.executeQuery("SELECT pg_try_advisory_xact_lock(741231,2)")){result.next();if(!result.getBoolean(1)){connection.rollback();return 0;}}
            int count=0;
            for(String statement:List.of(
                "UPDATE mail_jobs SET status='EXPIRED',encrypted_payload=NULL,nonce=NULL,key_id=NULL,lease_owner=NULL,lease_until=NULL WHERE id IN (SELECT id FROM mail_jobs WHERE status IN ('READY','CLAIMED') AND expires_at<now() ORDER BY expires_at,id LIMIT 500 FOR UPDATE SKIP LOCKED)",
                "DELETE FROM mail_jobs WHERE id IN (SELECT id FROM mail_jobs WHERE status IN ('SENT','FAILED','EXPIRED') AND created_at<now()-interval '30 days' ORDER BY created_at,id LIMIT 500 FOR UPDATE SKIP LOCKED)",
                "UPDATE mail_jobs SET token_id=NULL WHERE id IN (SELECT j.id FROM mail_jobs j JOIN auth_tokens t ON t.id=j.token_id WHERE j.status IN ('SENT','FAILED','EXPIRED') AND (t.expires_at<now()-interval '7 days' OR t.consumed_at<now()-interval '7 days') ORDER BY j.created_at,j.id LIMIT 500 FOR UPDATE OF j SKIP LOCKED)",
                "DELETE FROM auth_tokens WHERE id IN (SELECT t.id FROM auth_tokens t WHERE (t.expires_at<now()-interval '7 days' OR t.consumed_at<now()-interval '7 days') AND NOT EXISTS(SELECT 1 FROM mail_jobs j WHERE j.token_id=t.id) ORDER BY t.expires_at,t.id LIMIT 500 FOR UPDATE SKIP LOCKED)",
                "DELETE FROM registration_requests WHERE id IN (SELECT r.id FROM registration_requests r WHERE r.expires_at<now()-interval '7 days' AND NOT EXISTS(SELECT 1 FROM auth_tokens t WHERE t.registration_id=r.id) ORDER BY r.expires_at,r.id LIMIT 500 FOR UPDATE SKIP LOCKED)",
                "DELETE FROM email_change_requests WHERE id IN (SELECT e.id FROM email_change_requests e WHERE e.expires_at<now()-interval '7 days' AND NOT EXISTS(SELECT 1 FROM auth_tokens t WHERE t.email_change_request_id=e.id) ORDER BY e.expires_at,e.id LIMIT 500 FOR UPDATE SKIP LOCKED)",
                "DELETE FROM mfa_credentials WHERE user_id IN (SELECT user_id FROM mfa_credentials WHERE enabled_at IS NULL AND setup_expires_at<now()-interval '7 days' ORDER BY setup_expires_at,user_id LIMIT 500 FOR UPDATE SKIP LOCKED)",
                "DELETE FROM idempotency_records WHERE id IN (SELECT id FROM idempotency_records WHERE expires_at<now() ORDER BY expires_at,id LIMIT 500 FOR UPDATE SKIP LOCKED)",
                "DELETE FROM audit_events WHERE id IN (SELECT id FROM audit_events WHERE occurred_at<now()-interval '90 days' ORDER BY occurred_at,id LIMIT 500 FOR UPDATE SKIP LOCKED)")) count+=sql.executeUpdate(statement);
            var expired=new java.util.ArrayList<java.util.UUID>();
            try(var rows=sql.executeQuery("SELECT id FROM invoices WHERE status IN ('PAID','FAILED','EXPIRED','CANCELLED') AND updated_at<now()-interval '90 days' ORDER BY updated_at,id LIMIT 500 FOR UPDATE SKIP LOCKED")) {
                while(rows.next())expired.add(rows.getObject(1,java.util.UUID.class));
            }
            for(String statement:List.of(
                "DELETE FROM invoice_events WHERE invoice_id=ANY(?)",
                "DELETE FROM idempotency_records WHERE resource_id=ANY(?)",
                "DELETE FROM demo_jobs WHERE invoice_id=ANY(?)",
                "DELETE FROM invoices WHERE id=ANY(?)")) {
                var ids=connection.createArrayOf("uuid",expired.toArray());
                try(var deletion=connection.prepareStatement(statement)){deletion.setQueryTimeout(5);deletion.setArray(1,ids);count+=deletion.executeUpdate();}
                finally{ids.free();}
            }
            if(count>0)sql.executeUpdate("INSERT INTO audit_events(id,occurred_at,action,target_type,result,reason_code,request_id) VALUES (gen_random_uuid(),now(),'RETENTION_COMPLETED','SYSTEM','SUCCESS','SCHEDULED_POLICY',gen_random_uuid())");
            connection.commit();return count;
        } catch(SQLException ex){connection.rollback();throw ex;}
        finally{connection.setAutoCommit(auto);}
    }
    private static String required(String name){String value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalStateException("Missing retention configuration");return value;}
}
