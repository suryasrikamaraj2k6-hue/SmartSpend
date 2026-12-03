# Stage 1: Build the application using Maven
FROM maven:3.9.9-eclipse-temurin-21 AS build

WORKDIR /app

COPY pom.xml .
COPY SmartSpend.java .

RUN mvn -q package

# Stage 2: Run the application
FROM eclipse-temurin:21-jre

WORKDIR /app

COPY --from=build /app/target/smartspend-1.0.0.jar app.jar

EXPOSE 10000

CMD ["sh", "-c", "java --add-modules jdk.httpserver -jar app.jar"]