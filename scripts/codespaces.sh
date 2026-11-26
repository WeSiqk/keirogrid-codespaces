#!/usr/bin/env bash
set +x
set -euo pipefail
umask 077

fail() { printf '%s\n' "$*" >&2; exit 1; }

[[ $# == 1 ]] || fail 'Usage: bash scripts/codespaces.sh {build|start|admin|stop}'
action=$1
case "$action" in build|start|admin|stop) ;; *) fail 'Unknown action' ;; esac

[[ ${CODESPACES:-} == true && ${CODESPACE_NAME:-} =~ ^[a-z0-9][a-z0-9-]{0,57}$ ]] \
  || fail 'Run this command inside your GitHub Codespace.'
[[ ${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-} == app.github.dev ]] \
  || fail 'Unexpected Codespaces forwarding domain.'
[[ $(uname -m) == x86_64 ]] || fail 'Choose an x86-64 Codespaces machine.'

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
workspace=$(pwd -P)
state=$(realpath -m -- "$HOME/.local/state/keirogrid-codespaces/$CODESPACE_NAME")
case "$state/" in "$workspace/"*) fail 'Private state must be outside the repository.' ;; esac

export KG_CODESPACE_SECRETS="$state/secrets"
export KG_CODESPACE_HOST="$CODESPACE_NAME-8080.app.github.dev"
export PUBLIC_BASE_URL="https://$KG_CODESPACE_HOST"
export DB_NAME=keirogrid SPRING_PROFILES_ACTIVE=prod PROCESSING_MODE=DEMO
export BOOTSTRAP_ADMIN_EMAIL=
unset COMPOSE_PROFILES
compose() {
  # Never source the local .env or reuse the local Compose project.
  docker compose -p keirogrid-codespaces --env-file /dev/null -f deploy/compose.yml -f deploy/compose.codespaces.yml "$@"
}

if [[ "$action" == stop ]]; then
  unset KG_BREVO_SMTP_KEY
  compose stop
  exit
fi

install -d -m 700 -- "$state" "$KG_CODESPACE_SECRETS"
chmod 700 -- "$state" "$KG_CODESPACE_SECRETS"

fetch_verified() {
  local url=$1 checksum=$2 archive=$3
  if [[ -f "$archive" ]] && printf '%s  %s\n' "$checksum" "$archive" | sha256sum -c --status; then
    return
  fi
  curl --disable --fail --silent --show-error --location --retry 2 \
    --proto '=https' --proto-redir '=https' --connect-timeout 20 --max-time 900 \
    --output "$archive.partial" "$url"
  printf '%s  %s\n' "$checksum" "$archive.partial" | sha256sum -c --status \
    || fail 'Temurin download checksum verification failed.'
  mv -f -- "$archive.partial" "$archive"
}

image=keirogrid-codespaces:0.1.0
if [[ "$action" == build ]]; then
  unset KG_BREVO_SMTP_KEY
  release=https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5%2B8
  jdk_archive="$state/temurin-jdk.tar.gz"
  fetch_verified "$release/OpenJDK25U-jdk_x64_linux_hotspot_25.0.5_8.tar.gz" \
    68982529869257d0ee6b824ec5aa270ff8b118bb438670da0b97ebdab178d7fb "$jdk_archive"
  export JAVA_HOME="$state/jdk-25.0.5"
  if [[ ! -x "$JAVA_HOME/bin/java" ]]; then
    install -d -m 700 -- "$JAVA_HOME"
    tar -xzf "$jdk_archive" -C "$JAVA_HOME" --strip-components=1 --no-same-owner
  fi
  install -d -- .tools
  fetch_verified "$release/OpenJDK25U-jre_x64_linux_hotspot_25.0.5_8.tar.gz" \
    6fac98f0c8202efc3135a9e9e42aa61963ec42d1c5cbb40caf231e7b14a24ef6 \
    .tools/temurin-25.0.5_8-jre.tar.gz
  bash ./mvnw package
  docker build -f deploy/Dockerfile -t "$image" .
  exit
fi

docker image inspect "$image" >/dev/null 2>&1 || fail 'Build the Codespaces image first.'
random_secret() {
  local path=$1 bytes=$2 mode=$3
  if [[ ! -s "$path" ]]; then
    openssl rand -hex "$bytes" > "$path"
  fi
  chmod "$mode" -- "$path"
}

if [[ "$action" == admin ]]; then
  unset KG_BREVO_SMTP_KEY
  [[ ${KG_CODESPACE_ADMIN_EMAIL:-} =~ ^[^[:space:]@]+@[^[:space:]@]+\.[^[:space:]@]+$ ]] \
    || fail 'Set KG_CODESPACE_ADMIN_EMAIL to the separate administrator email.'
  export BOOTSTRAP_ADMIN_EMAIL="$KG_CODESPACE_ADMIN_EMAIL"
  random_secret "$KG_CODESPACE_SECRETS/admin_bootstrap_password" 32 444
  compose run --rm --no-deps -T bootstrap-admin
  printf 'Initial administrator password file: %s\n' "$KG_CODESPACE_SECRETS/admin_bootstrap_password"
  exit
fi

[[ ${KG_BREVO_SMTP_LOGIN:-} =~ ^[^[:space:]@]+@[^[:space:]@]+\.[^[:space:]@]+$ ]] \
  || fail 'Set the Brevo SMTP login in Codespaces secrets.'
[[ ${KG_BREVO_FROM:-} =~ ^[^[:space:]@]+@[^[:space:]@]+\.[^[:space:]@]+$ ]] \
  || fail 'Set the verified Brevo sender address in Codespaces secrets.'
[[ ${KG_BREVO_SMTP_KEY:-} =~ ^[[:graph:]]{15,256}$ ]] \
  || fail 'Set the Brevo SMTP key in Codespaces secrets.'
case "${KG_BREVO_PORT:-587}" in 587|2525) ;; *) fail 'Use Brevo STARTTLS port 587 or 2525.' ;; esac
brevo_key=$KG_BREVO_SMTP_KEY
unset KG_BREVO_SMTP_KEY

if docker volume inspect keirogrid-codespaces_pgdata >/dev/null 2>&1; then
  for file in postgres_password migrator_password runtime_password redis_password identity_keys; do
    [[ -s "$KG_CODESPACE_SECRETS/$file" ]] ||
      fail 'Existing database has missing secrets. Restore its private state or create a new Codespace.'
  done
fi

for file in postgres_password migrator_password runtime_password redis_password; do
  random_secret "$KG_CODESPACE_SECRETS/$file" 32 444
done

if [[ ! -s "$KG_CODESPACE_SECRETS/identity_keys" ]]; then
  identity_key=$(openssl rand -hex 32)
  rate_key=$(openssl rand -hex 32)
  printf 'active=v1\nv1=%s\nrate=%s\n' "$identity_key" "$rate_key" > "$KG_CODESPACE_SECRETS/identity_keys"
  unset identity_key rate_key
fi
chmod 444 -- "$KG_CODESPACE_SECRETS/identity_keys"

# Compose bind mounts preserve Linux permissions. The directory is private to the
# Codespaces user. Container processes receive read-only access to specific files.
if [[ ! -f "$KG_CODESPACE_SECRETS/smtp_password" ]] ||
  [[ $(< "$KG_CODESPACE_SECRETS/smtp_password") != "$brevo_key" ]]; then
  # Stop the app first to ensure it reads the new key on startup.
  compose stop app
  printf '%s' "$brevo_key" > "$state/smtp.new"
  chmod 444 -- "$state/smtp.new"
  mv -f -- "$state/smtp.new" "$KG_CODESPACE_SECRETS/smtp_password"
fi
unset brevo_key

random_secret "$state/reviewer_password" 24 600
if [[ ! -s "$KG_CODESPACE_SECRETS/gate.caddy" ]]; then
  caddy_image=$(compose config --images | grep '^caddy:') || fail 'Caddy image is missing.'
  [[ "$caddy_image" =~ ^caddy:[a-zA-Z0-9_.-]+@sha256:[a-f0-9]{64}$ ]] || fail 'Unexpected Caddy image.'
  gate_hash=$(docker run --rm -i --network none --entrypoint caddy "$caddy_image" \
    hash-password --algorithm bcrypt --bcrypt-cost 10 < "$state/reviewer_password")
  [[ "$gate_hash" =~ ^\$2[aby]\$[0-9]{2}\$[./A-Za-z0-9]{53}$ ]] || fail 'Invalid access password hash.'
  printf 'reviewer %s\n' "$gate_hash" > "$KG_CODESPACE_SECRETS/gate.caddy"
fi
chmod 444 -- "$KG_CODESPACE_SECRETS/gate.caddy"

compose config --quiet
compose up -d --no-build --pull missing --wait --wait-timeout 120
origin=http://127.0.0.1:8080
status() {
  curl --disable --noproxy '*' --silent --show-error --max-time 10 -o /dev/null -w '%{http_code}' "$@"
}
[[ $(status "$origin/") == 401 ]] || fail 'The web access gate did not return HTTP 401.'
[[ $(status "$origin/actuator/health") == 404 ]] || fail 'The management endpoint is not isolated.'
[[ $(printf 'user = "reviewer:%s"\n' "$(< "$state/reviewer_password")" |
  status --config - "$origin/") == 200 ]] || fail 'The authenticated page did not return HTTP 200.'
printf 'Ready: %s\nWeb access user: reviewer\nRead the password privately from %s\n' \
  "$PUBLIC_BASE_URL" "$state/reviewer_password"
