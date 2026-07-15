FROM eclipse-temurin:21

# curl is needed by the wait-for-sr.sh entrypoint script
RUN apt-get update -qq && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY target/cache-node-service-*.jar app.jar
COPY wait-for-sr.sh /wait-for-sr.sh
# Strip Windows CRLF line endings (\r\n → \n) — required when the file is
# edited on Windows. Without this the shebang becomes "#!/bin/sh\r" and Linux
# reports "no such file or directory" because it looks for a binary "sh\r".
RUN sed -i 's/\r//' /wait-for-sr.sh && chmod +x /wait-for-sr.sh

EXPOSE 8081 9081

ENTRYPOINT ["/wait-for-sr.sh"]
