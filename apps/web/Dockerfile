FROM node:26-alpine AS build
# Node 25 and later no longer bundle corepack; install the pinned pnpm with npm.
RUN npm install -g pnpm@10.24.0
WORKDIR /src
COPY package.json pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY . .
# The build ID behind /version.json (src/network.ts); the deploy script passes the commit, else the build time.
ARG OPENCLUB_BUILD_ID=""
RUN OPENCLUB_BUILD_ID="$OPENCLUB_BUILD_ID" pnpm build
# nginx 1.30 is the stable branch (1.27 is end of life); fixed Alpine packages are taken at build time (image scan).
FROM nginx:1.30-alpine AS runtime
# Each deploy passes a new build ID, so the package upgrade below runs again instead of reusing a cached, older layer.
ARG OPENCLUB_BUILD_ID=""
RUN apk upgrade --no-cache
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
