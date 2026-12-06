# ==============================================================================
# Stage 1: Deterministic React 18 + TypeScript Build (Multi-Arch amd64 + arm64)
# ==============================================================================
FROM node:20.18.1-bookworm-slim AS ui-builder
WORKDIR /build/src/ui
COPY src/ui/package.json src/ui/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY src/ui/ ./
RUN npm run build

# ==============================================================================
# Stage 2: Deterministic Java 21 LTS Build + JUnit 5 & jqwik Invariant Suite
# ==============================================================================
FROM maven:3.9.9-eclipse-temurin-21 AS jvm-builder
WORKDIR /build
COPY pom.xml ./
COPY src/ ./src/
COPY tests/ ./tests/
COPY --from=ui-builder /build/src/resources/webui ./src/resources/webui
RUN mvn -B test package && rm -f .jqwik-database

# ==============================================================================
# Stage 3: Multi-Arch Production Runtime (Safe under default 64MB /dev/shm)
# ==============================================================================
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY --from=jvm-builder /build/target/yubi-mm-agent.jar /app/yubi-mm-agent.jar
EXPOSE 8080

ENTRYPOINT ["java", "-Xms256m", "-Xmx256m", "-XX:+AlwaysPreTouch", "-XX:+UseG1GC", "-jar", "/app/yubi-mm-agent.jar"]
