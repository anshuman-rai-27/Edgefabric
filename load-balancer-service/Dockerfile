FROM eclipse-temurin:21

WORKDIR /app

COPY target/load-balancer-service-*.jar app.jar

EXPOSE 8080

ENTRYPOINT ["java", \
  "-Xms512m", "-Xmx2g", \
  "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=50", \
  "-XX:+AlwaysPreTouch", \
  "-jar", "app.jar"]
