FROM maven:3.10.2-eclipse-temurin-25 AS build
WORKDIR /workspace
COPY pom.xml .
COPY claims-events/pom.xml claims-events/pom.xml
COPY claims-events/src claims-events/src
COPY claims-service/pom.xml claims-service/pom.xml
COPY claims-service/src claims-service/src
RUN mvn -B -pl claims-service -am -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /workspace/claims-service/target/claims-service-1.0.0-SNAPSHOT.jar app.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
