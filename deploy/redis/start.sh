#!/bin/sh
set -eu
umask 077
password="$(cat /run/secrets/redis_password)"
session_namespace="${SESSION_NAMESPACE:-kg:local:session}"
case "$session_namespace" in
    kg:local:session|kg:prod:session|kg:integration:session) ;;
    *) printf 'Invalid session namespace\n' >&2; exit 1 ;;
esac
# Generated config, never command-line credentials or logs.
# Redis requires PSUBSCRIBE patterns to match an ACL pattern literally.
printf 'user default off\nuser keirogrid on >%s ~kg:* &kg:* &%s:event:0:created:* &__keyevent@0__:del &__keyevent@0__:expired +@read +@write +@transaction +@scripting +@pubsub +@connection -@dangerous +info\n' "$password" "$session_namespace" > /tmp/users.acl
printf 'bind 0.0.0.0\nprotected-mode yes\naclfile /tmp/users.acl\nnotify-keyspace-events Egx\nmaxmemory 160mb\nmaxmemory-policy noeviction\nsave ""\nappendonly no\n' > /tmp/redis.conf
unset password
exec redis-server /tmp/redis.conf
