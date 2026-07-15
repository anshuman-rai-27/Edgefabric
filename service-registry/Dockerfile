FROM eclipse-temurin:21

WORKDIR /app

COPY target/service-registry-*.jar app.jar

EXPOSE 8090

ENTRYPOINT ["java", \
  "-Xms512m", "-Xmx1g", \
  "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=50", \
  "-XX:+AlwaysPreTouch", \
  "-jar", "app.jar"]
