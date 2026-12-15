FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY instagram-reel-ai/backend/pom.xml .
RUN mvn dependency:go-offline -B
COPY instagram-reel-ai/backend/src ./src
RUN mvn package -DskipTests -B

FROM eclipse-temurin:17-jre
RUN apt-get update && apt-get install -y ffmpeg python3 python3-venv curl && \
    curl -L https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp -o /usr/local/bin/yt-dlp && \
    chmod a+rx /usr/local/bin/yt-dlp && \
    python3 -m venv /opt/worker-venv && \
    /opt/worker-venv/bin/pip install --no-cache-dir instagrapi && \
    rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
COPY workers/cloud_comment_worker.py /app/workers/cloud_comment_worker.py
COPY workers/mobile_api_harvester.py /app/workers/mobile_api_harvester.py
RUN mkdir -p /tmp/instagram-reel-ai
ENV WORKER_CREATORS_FILE=/tmp/action_creators.json
ENV WORKER_DEVICE_FILE=/tmp/ig_worker_device.json
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "(until curl -sf http://127.0.0.1:${PORT:-8080}/api/health >/dev/null 2>&1; do sleep 5; done; while true; do /opt/worker-venv/bin/python /app/workers/cloud_comment_worker.py --server http://127.0.0.1:${PORT:-8080} --interval 20; sleep 10; done) & exec java -jar app.jar"]
