# Build: compile and package the Spring Boot jar (tests run in CI, not here)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw
# Dependencies first, so they stay cached until the pom changes
RUN ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -q -DskipTests package && cp target/assistant-*.jar app.jar

# Run
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --create-home app && mkdir /home/app/git-cache && chown app /home/app/git-cache
COPY --from=build /build/app.jar app.jar
USER app
EXPOSE 8080
# The first start downloads the models (~2.2 GB) before the application is up, which can take a long while: until
# then the container is "starting", not "unhealthy"
HEALTHCHECK --interval=10s --timeout=3s --start-period=20m --retries=6 \
  CMD curl -fsS http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
