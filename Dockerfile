# centledger API — multi-stage build, Java 21.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q dependency:go-offline
COPY src ./src
RUN mvn -q -DskipTests package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S centledger && adduser -S centledger -G centledger
COPY --from=build /app/target/centledger-*.jar app.jar
USER centledger
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
