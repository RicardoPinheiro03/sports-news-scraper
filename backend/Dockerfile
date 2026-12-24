# Build it in this folder: docker build -t backend .
FROM maven:3.9-eclipse-temurin-21-alpine@sha256:308cba8b638ed7e4658cea3f8399066219466211c805f6d5728c3c9c7614661b AS build
WORKDIR /src
COPY pom.xml ./
COPY src/main ./src/main
# The tests need Docker, so they run before the build and not in it.
RUN mvn -q -B package -Dmaven.test.skip=true
RUN java -Djarmode=tools -jar target/backend-*.jar extract --destination /app && mv /app/backend-*.jar /app/backend.jar

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
RUN adduser -D -H -u 10001 backend
COPY --from=build /app /app
USER 10001
EXPOSE 8080 8081
HEALTHCHECK --interval=10s --timeout=5s --start-period=30s --retries=3 CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8081/actuator/health/liveness"]
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/backend.jar"]
