# ==============================================================================
# Stage 1: Deterministic React 18 + TypeScript War-Room Build (Pinned Lockfile)
# ==============================================================================
FROM node:22.12.0-alpine3.20 AS ui-builder
WORKDIR /build/src/ui
COPY src/ui/package.json src/ui/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY src/ui/ ./
RUN npm run build

# ==============================================================================
# Stage 2: Deterministic Java 21 LTS Build + JUnit 5 & jqwik Invariant Suite
# ==============================================================================
FROM maven:3.9.9-eclipse-temurin-21-alpine AS jvm-builder
WORKDIR /build
COPY pom.xml ./
COPY src/ ./src/
COPY tests/ ./tests/
COPY --from=ui-builder /build/src/resources/webui ./src/resources/webui
RUN mvn -B test package

# ==============================================================================
# Stage 3: Minimal Zero-GC Production Runtime Container
# ==============================================================================
FROM eclipse-temurin:21.0.5_11-jre-alpine
WORKDIR /app
COPY --from=jvm-builder /build/target/yubi-mm-agent.jar /app/yubi-mm-agent.jar
EXPOSE 8080

# Pre-touch 256MB heap + Generational ZGC for sub-microsecond deterministic latency
ENTRYPOINT ["java", "-Xms256m", "-Xmx256m", "-XX:+AlwaysPreTouch", "-XX:+UseZGC", "-jar", "/app/yubi-mm-agent.jar"]
