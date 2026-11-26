\set ON_ERROR_STOP on
SELECT format('CREATE ROLE keirogrid_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD %L',
    rtrim(pg_read_file('/run/secrets/migrator_password'), E'\r\n')) \gexec
SELECT format('CREATE ROLE keirogrid_runtime LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD %L',
    rtrim(pg_read_file('/run/secrets/runtime_password'), E'\r\n')) \gexec
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database()) \gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO keirogrid_migrator, keirogrid_runtime', current_database()) \gexec
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA keirogrid AUTHORIZATION keirogrid_migrator;
REVOKE ALL ON SCHEMA keirogrid FROM PUBLIC;
ALTER ROLE keirogrid_runtime SET statement_timeout = '5s';
ALTER ROLE keirogrid_runtime SET lock_timeout = '2s';
ALTER ROLE keirogrid_runtime SET idle_in_transaction_session_timeout = '10s';
ALTER ROLE keirogrid_runtime SET search_path = keirogrid;
ALTER ROLE keirogrid_migrator SET search_path = keirogrid;
