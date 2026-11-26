FROM node:22-alpine
WORKDIR /app
COPY package.json server.mjs seed.json ./
USER node
EXPOSE 9090
HEALTHCHECK NONE
CMD ["node", "server.mjs"]
