# The Mulligan relay: lets friends join a table by code. One small Java program, no dependencies.
# Build:  docker build -t mulligan-relay .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY src ./src
RUN mkdir /out && javac -encoding UTF-8 -d /out $(find src/main -name "*.java") \
 && jar --create --file /mulligan-relay.jar --main-class dev.mulligan.server.Relay -C /out .

FROM eclipse-temurin:21-jre
COPY --from=build /mulligan-relay.jar /mulligan-relay.jar
USER 65534:65534
EXPOSE 47101
ENTRYPOINT ["java", "-Xmx256m", "-jar", "/mulligan-relay.jar"]
