# syntax=docker/dockerfile:1

# ---- build -----------------------------------------------------------------------------------------------------------
FROM maven:3.10.3-eclipse-temurin-25 AS build
WORKDIR /src
COPY pom.xml ./
COPY nightshift-framework/pom.xml nightshift-framework/
COPY nightshift-app/pom.xml nightshift-app/
COPY nightshift-framework/src/main nightshift-framework/src/main
COPY nightshift-app/src/main nightshift-app/src/main
# Tests and format checks belong to "mvnw verify". The cache keeps the libraries between builds.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -ntp -B -Dmaven.test.skip=true -Djacoco.skip=true -Dspotless.check.skip=true package \
    && java -Djarmode=tools -jar nightshift-app/target/nightshift-app-*.jar extract --layers --destination /extracted \
    && mv /extracted/application/nightshift-app-*.jar /extracted/application/nightshift.jar

# ---- run -------------------------------------------------------------------------------------------------------------
FROM eclipse-temurin:25-jre-noble
RUN groupadd --gid 10001 nightshift \
    && useradd --uid 10001 --gid nightshift --no-create-home --shell /usr/sbin/nologin nightshift \
    && install -d -o nightshift -g nightshift /data
WORKDIR /app
# From what changes least to what changes most, so that an update transfers little more than the application itself.
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
COPY docker/healthcheck.sh /usr/local/bin/healthcheck
USER 10001:10001
ENV NIGHTSHIFT_DATA=/data \
    SPRING_PROFILES_ACTIVE=docker \
    NIGHTSHIFT_ADDRESS=0.0.0.0
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --start-interval=1s --retries=3 CMD ["bash", "/usr/local/bin/healthcheck"]
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-XX:+ExitOnOutOfMemoryError", "-jar", "nightshift.jar"]
