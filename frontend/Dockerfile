FROM node:22-alpine
WORKDIR /app
ENV API_PROXY_TARGET=http://backend:8080
COPY package*.json ./
RUN npm install
COPY . .
EXPOSE 5173
CMD ["npm", "run", "dev"]
