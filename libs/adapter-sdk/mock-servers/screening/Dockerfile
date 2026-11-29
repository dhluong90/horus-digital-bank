FROM node:22-alpine
WORKDIR /app
COPY package.json server.mjs ./
USER node
EXPOSE 9092
HEALTHCHECK NONE
CMD ["node", "server.mjs"]
