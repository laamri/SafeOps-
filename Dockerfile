FROM eclipse-temurin:25-jre-jammy
WORKDIR /app
ARG service
COPY  backend/${service}/target/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]