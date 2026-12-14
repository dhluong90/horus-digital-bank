FROM node:22-alpine
WORKDIR /app
COPY package.json server.mjs ./
USER node
EXPOSE 9093
HEALTHCHECK NONE
CMD ["node", "server.mjs"]
