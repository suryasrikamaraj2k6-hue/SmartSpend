FROM maven:3.9-eclipse-temurin-21 AS deps

WORKDIR /build

COPY pom.xml .

RUN mvn dependency:copy-dependencies -DincludeArtifactIds=mysql-connector-j -DoutputDirectory=/deps

FROM eclipse-temurin:21-jdk

WORKDIR /app

COPY SmartSpend.java .

COPY --from=deps /deps /app/lib

RUN javac --add-modules jdk.httpserver -cp "/app/lib/*" SmartSpend.java

EXPOSE 10000

CMD ["sh", "-c", "java --add-modules jdk.httpserver -cp '/app:/app/lib/*' SmartSpend"]