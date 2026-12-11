# syntax=docker/dockerfile:1
# Build context: ./backend (the service needs the shared tiko-context library next to it).
# ---- build ----
FROM maven:3.9-eclipse-temurin-26 AS build
WORKDIR /src
COPY tiko-context/pom.xml tiko-context/pom.xml
COPY notification-service/pom.xml notification-service/pom.xml
COPY tiko-context/src tiko-context/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f tiko-context/pom.xml install -DskipTests
COPY notification-service/src notification-service/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f notification-service/pom.xml package -DskipTests && cp notification-service/target/*.jar /app.jar

# ---- run ----
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S -g 10001 app && adduser -S -u 10001 -G app app
WORKDIR /app
COPY --from=build /app.jar app.jar
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
