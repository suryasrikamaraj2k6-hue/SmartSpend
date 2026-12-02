FROM eclipse-temurin:21-jdk

WORKDIR /app

COPY SmartSpend.java .

RUN javac --add-modules jdk.httpserver SmartSpend.java

EXPOSE 8080

CMD ["sh", "-c", "java --add-modules jdk.httpserver SmartSpend"]
