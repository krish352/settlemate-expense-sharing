FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY src/main/java ./src/main/java
RUN mkdir -p out && javac --add-modules jdk.httpserver -d out src/main/java/com/expensesplitter/ExpenseSplitter.java src/main/java/com/expensesplitter/WebApp.java
COPY src/main/resources/web ./web

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/out ./out
COPY --from=build /build/web ./web
ENV WEB_DIR=/app/web
ENV DATA_FILE=/data/settlemate.bin
ENV PORT=8080
ENV HOST=0.0.0.0
ENV REQUIRE_APP_PASSWORD=true
EXPOSE 8080
ENTRYPOINT ["java", "--add-modules", "jdk.httpserver", "-cp", "out", "com.expensesplitter.WebApp"]
