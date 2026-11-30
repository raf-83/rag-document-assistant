FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /workspace
COPY pom.xml .
COPY processing/pom.xml processing/
COPY backend/pom.xml backend/
COPY worker/pom.xml worker/
COPY processing/src/main processing/src/main
COPY worker/src/main worker/src/main
RUN --mount=type=cache,target=/root/.m2 mvn -B -pl worker -am -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        curl \
        tesseract-ocr \
        tesseract-ocr-pol \
        tesseract-ocr-eng \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd --gid 10001 app \
    && useradd --uid 10001 --gid 10001 --no-create-home app

WORKDIR /app

COPY --chown=app:app --from=build /workspace/worker/target/worker-0.0.1-SNAPSHOT.jar app.jar

ENV APP_OCR_TESSERACT_DATA_PATH=/usr/share/tesseract-ocr/5/tessdata

EXPOSE 8081

USER app

ENTRYPOINT ["java", "-jar", "app.jar"]
