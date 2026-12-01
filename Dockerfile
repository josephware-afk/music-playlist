FROM eclipse-temurin:17-jdk AS build
WORKDIR /app
COPY src ./src
RUN mkdir out && javac -d out src/*.java

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/out ./out
COPY web ./web
COPY playlist.tsv ./playlist.tsv
ENV PORT=8080
EXPOSE 8080
CMD ["sh", "-c", "java -cp out Main ${PORT:-8080}"]
