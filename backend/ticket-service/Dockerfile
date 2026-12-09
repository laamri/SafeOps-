# syntax=docker/dockerfile:1
# Build context: ./backend (the service needs the shared tiko-context library next to it).
# ---- build ----
FROM maven:3.9-eclipse-temurin-26 AS build
WORKDIR /src
COPY tiko-context/pom.xml tiko-context/pom.xml
COPY ticket-service/pom.xml ticket-service/pom.xml
COPY tiko-context/src tiko-context/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f tiko-context/pom.xml install -DskipTests
COPY ticket-service/src ticket-service/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f ticket-service/pom.xml package -DskipTests && cp ticket-service/target/*.jar /app.jar

# ---- run ----
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S -g 10001 app && adduser -S -u 10001 -G app app
WORKDIR /app
COPY --from=build /app.jar app.jar
USER 10001
EXPOSE 8089
HEALTHCHECK --interval=10s --timeout=3s --start-period=120s --retries=10 CMD wget -qO- http://localhost:8089/actuator/health | grep -q UP || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
