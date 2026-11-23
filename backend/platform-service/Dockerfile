# syntax=docker/dockerfile:1
# Build context: ./backend (the service needs the shared tiko-context and tiko-messaging libraries next to it).
# ---- build ----
FROM maven:3.9-eclipse-temurin-26 AS build
WORKDIR /src
COPY tiko-context/pom.xml tiko-context/pom.xml
COPY platform-service/pom.xml platform-service/pom.xml
COPY tiko-context/src tiko-context/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f tiko-context/pom.xml install -DskipTests
COPY tiko-messaging/pom.xml tiko-messaging/pom.xml
COPY tiko-messaging/src tiko-messaging/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f tiko-messaging/pom.xml install -DskipTests
COPY platform-service/src platform-service/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f platform-service/pom.xml package -DskipTests && cp platform-service/target/*.jar /app.jar

# ---- run ----
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S -g 10002 app && adduser -S -u 10002 -G app app
WORKDIR /app
COPY --from=build /app.jar app.jar
USER 10002
EXPOSE 8085
HEALTHCHECK --interval=10s --timeout=3s --start-period=120s --retries=10 CMD wget -qO- http://localhost:8085/actuator/health | grep -q UP || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
