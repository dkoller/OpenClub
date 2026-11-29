FROM node:22-alpine AS build
RUN corepack enable && corepack prepare pnpm@10.24.0 --activate
WORKDIR /src
COPY package.json pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY . .
# The build ID behind /version.json (src/network.ts); the deploy script passes the commit, else the build time.
ARG OPENCLUB_BUILD_ID=""
RUN OPENCLUB_BUILD_ID="$OPENCLUB_BUILD_ID" pnpm build
# nginx 1.30 is the stable branch (1.27 is end of life); fixed Alpine packages are taken at build time (image scan).
FROM nginx:1.31-alpine
RUN apk upgrade --no-cache
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
