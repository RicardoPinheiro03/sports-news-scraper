# The web server: it has the files of the frontend, and passes the API to the backend.
# Build from the root of the repo: docker build -f deploy/web/Dockerfile -t sports-news-web .
FROM node:24-alpine AS build
WORKDIR /src
# The libraries change less often than our code, so Docker can use this layer again.
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend ./
RUN npm run build

FROM caddy:2-alpine
# The program may open a port under 1024. We don't need that, and without rights it can't start.
RUN setcap -r /usr/bin/caddy
COPY deploy/web/Caddyfile deploy/web/Caddyfile.public deploy/web/app.caddy /etc/caddy/
# The public mode keeps its certificates in a volume at this place.
RUN mkdir /certificates && chown 10001 /certificates
COPY --from=build /src/dist /srv
# The only place where the program can write.
ENV XDG_DATA_HOME=/tmp XDG_CONFIG_HOME=/tmp
USER 10001
EXPOSE 8080 8443
HEALTHCHECK --interval=10s --timeout=5s --start-period=10s --retries=3 CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8080/"]
