# Multi-stage production Dockerfile for AttendEase Spring Boot Backend (Java 21)
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app

COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q clean package -DskipTests

FROM eclipse-temurin:21-jre-jammy AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 1001 attendease \
    && useradd --system --uid 1001 --gid attendease --no-create-home attendease

WORKDIR /app
COPY --from=build --chown=attendease:attendease /app/target/*.jar /app/app.jar

# Remove original thin jar if wildcard matched more than one file is not possible after clean package;
# keep image pinned to the Spring Boot executable jar only.
USER attendease:attendease

ENV SERVER_PORT=8081 \
    JAVA_OPTS="-Xms256m -Xmx768m -XX:+ExitOnOutOfMemoryError"

EXPOSE 8081

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8081/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
