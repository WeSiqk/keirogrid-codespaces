FROM eclipse-temurin:25.0.4.1_1-jre-noble@sha256:3f2223fe04b750aa5a8179e29b5c9a1ddf7665fc9bb08bfe11ad01d143bc13a5
ARG UBUNTU_SECURITY_REVISION=20261021
# Refresh signed security updates; changing this revision invalidates the build cache.
RUN sed -i 's|http://archive.ubuntu.com|https://archive.ubuntu.com|;s|http://security.ubuntu.com|https://security.ubuntu.com|' /etc/apt/sources.list.d/ubuntu.sources \
    && test -n "$UBUNTU_SECURITY_REVISION" \
    && apt-get -o APT::Update::Error-Mode=any -o Acquire::Retries=3 -o Acquire::Languages=none update \
    && DEBIAN_FRONTEND=noninteractive apt-get -o Acquire::Retries=3 -y --no-install-recommends upgrade \
    && apt-get clean && rm -rf /var/lib/apt/lists/*
# The 25.0.5+8 upstream release precedes its Docker tags. Keep the official Ubuntu base
# and replace only its JRE with the pinned, checksum-verified official release archive.
COPY .tools/temurin-25.0.5_8-jre.tar.gz /tmp/temurin-jre.tar.gz
RUN echo '6fac98f0c8202efc3135a9e9e42aa61963ec42d1c5cbb40caf231e7b14a24ef6  /tmp/temurin-jre.tar.gz' | sha256sum -c - \
    && test "$(uname -m)" = x86_64 \
    && rm -rf /opt/java/openjdk \
    && mkdir -p /opt/java/openjdk \
    && tar -xzf /tmp/temurin-jre.tar.gz -C /opt/java/openjdk --strip-components=1 --no-same-owner \
    && rm /tmp/temurin-jre.tar.gz \
    && java --version
ENV JAVA_VERSION=jdk-25.0.5+8
# USN-8944-1 removes this compromised root from Ubuntu; Temurin has its own store.
# Verify the pinned certificate before removing it, never disable TLS validation.
RUN keytool -list -v -cacerts -storepass changeit > /tmp/certificates.txt \
    && awk '/^Alias name: / {alias=substr($0,13)} /SHA256: 86:A1:EC:BA:08:9C:4A:8D:3B:BE:27:34:C6:12:BA:34:1D:81:3E:04:3C:F9:E8:A8:62:CD:5C:57:A3:6B:BE:6B/ {print alias}' /tmp/certificates.txt > /tmp/blocked-ca-aliases \
    && while IFS= read -r alias; do keytool -delete -cacerts -storepass changeit -alias "$alias" || exit 1; done < /tmp/blocked-ca-aliases \
    && keytool -list -v -cacerts -storepass changeit > /tmp/certificates.txt \
    && ! grep -F 'SHA256: 86:A1:EC:BA:08:9C:4A:8D:3B:BE:27:34:C6:12:BA:34:1D:81:3E:04:3C:F9:E8:A8:62:CD:5C:57:A3:6B:BE:6B' /tmp/certificates.txt \
    && rm /tmp/certificates.txt /tmp/blocked-ca-aliases
RUN groupadd --gid 10001 keirogrid && useradd --uid 10001 --gid 10001 --no-create-home keirogrid
WORKDIR /app
COPY --chown=10001:10001 target/keirogrid-0.1.0-SNAPSHOT.jar /app/app.jar
USER 10001:10001
EXPOSE 8080 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-Djava.io.tmpdir=/tmp", "-jar", "/app/app.jar"]
