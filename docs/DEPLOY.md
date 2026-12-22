# Deploying to a server

This puts TrackNYC at `https://your-domain` with live MTA data.

## You need

- A Linux server with 2 vCPU and 4 GB of memory (for example Ubuntu 24.04).
- A domain or subdomain with an A record pointing at the server's IP address.
- Inbound ports 22, 80 and 443 open.

## Steps

On the server:

```bash
curl -fsSL https://get.docker.com | sudo sh
git clone <this repo> tracknyc && cd tracknyc
cp infra/prod.env.example .env
nano .env        # set DOMAIN and DATABASE_PASSWORD

sudo docker compose --env-file .env \
  -f infra/docker-compose.yml -f infra/docker-compose.prod.yml up -d --build
```

The first start takes several minutes: it builds the images and loads the timetables.
Then open `https://your-domain`.

## Check and update

```bash
alias tn='sudo docker compose --env-file .env -f infra/docker-compose.yml -f infra/docker-compose.prod.yml'

tn ps                        # every service should be running / healthy
tn logs -f service caddy     # startup and certificate errors show here
git pull && tn up -d --build # deploy a new version
```
