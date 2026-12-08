# syntax=docker/dockerfile:1
# vectordb HTTP service (ADR-0009) with the web UI (ADR-0011). Multi-stage: build the UI with Node
# and the service with Maven, run on a JRE as a non-root user.
# Build: docker build -t vectordb-server .     Run: docker compose up     UI: http://localhost:8080/ui/

FROM node:24-bookworm-slim AS ui
WORKDIR /ui
COPY vectordb-ui/package.json vectordb-ui/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY vectordb-ui/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src
# Maven reads every module POM; only the core and server sources are built. .mvn/jvm.config
# holds the JVM flags that Error Prone needs.
COPY .mvn .mvn
COPY pom.xml .
COPY vectordb-core/pom.xml vectordb-core/
COPY vectordb-eval/pom.xml vectordb-eval/
COPY vectordb-bench/pom.xml vectordb-bench/
COPY vectordb-server/pom.xml vectordb-server/
COPY vectordb-core/src vectordb-core/src
COPY vectordb-server/src vectordb-server/src
# CI runs the tests (mvn -B verify); the image build only packages. The cache mount keeps the
# downloaded dependencies between builds.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -pl vectordb-server -am package -DskipTests -Dspotless.check.skip=true -Djacoco.skip=true

FROM eclipse-temurin:25-jre-noble
RUN groupadd --system vectordb \
    && useradd --system --gid vectordb --home-dir /var/lib/vectordb --shell /usr/sbin/nologin vectordb \
    && mkdir -p /var/lib/vectordb /opt/vectordb \
    && chown vectordb:vectordb /var/lib/vectordb
COPY --from=build /src/vectordb-server/target/vectordb-server-*.jar /opt/vectordb/vectordb-server.jar
COPY --from=ui /ui/dist /opt/vectordb/ui
USER vectordb
ENV VECTORDB_DATA_DIR=/var/lib/vectordb
ENV VECTORDB_UI_DIR=/opt/vectordb/ui
VOLUME /var/lib/vectordb
EXPOSE 8080
# The JRE image has no curl or wget; bash sends one HTTP request over /dev/tcp.
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s --retries=3 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health/readiness HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]
# The Vector API module gives the fast scoring loops (ADR-0010); the JVM logs one notice about it.
ENTRYPOINT ["java", "--enable-native-access=ALL-UNNAMED", "--add-modules", "jdk.incubator.vector", "-XX:MaxRAMPercentage=75", "-jar", "/opt/vectordb/vectordb-server.jar"]
