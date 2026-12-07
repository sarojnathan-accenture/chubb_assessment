FROM maven:3.10.2-eclipse-temurin-25 AS build
WORKDIR /workspace
COPY pom.xml .
COPY claims-events/pom.xml claims-events/pom.xml
COPY claims-events/src claims-events/src
COPY audit-service/pom.xml audit-service/pom.xml
COPY audit-service/src audit-service/src
RUN mvn -B -pl audit-service -am -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /workspace/audit-service/target/audit-service-1.0.0-SNAPSHOT.jar app.jar
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
