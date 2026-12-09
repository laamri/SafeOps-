# syntax=docker/dockerfile:1
FROM maven:3.9-eclipse-temurin-26 AS build
WORKDIR /src
COPY tiko-context/pom.xml tiko-context/pom.xml
COPY tiko-context/src tiko-context/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f tiko-context/pom.xml install -DskipTests
COPY onboarding-service/pom.xml onboarding-service/pom.xml
COPY onboarding-service/src onboarding-service/src
COPY queue-service/src/main/resources/db/migration queue-service/src/main/resources/db/migration
COPY appointment-service/src/main/resources/db/migration appointment-service/src/main/resources/db/migration
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -f onboarding-service/pom.xml package -DskipTests && cp onboarding-service/target/*.jar /app.jar
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S -g 10001 app && adduser -S -u 10001 -G app app
COPY --from=build /app.jar /app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "/app.jar"]
