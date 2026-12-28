# Maktabah

Maktabah is a self-hosted library for reading, annotating and searching your books. Search titles, passages and personal notes together. Open a result in the PDF or EPUB edition it came from.

This project is an independent fork of [BookLore](https://github.com/booklore-app/booklore). The [modification notice](NOTICE) and [AGPLv3 license](LICENSE) apply.

## Search

Use **Ctrl+K** or **Cmd+K** to focus search. **Fast** looks for matching words as you type. **Concept** uses the multilingual embedding model served by your Ollama instance. The two stages run separately so text search can work while embeddings are being prepared. Image-only PDFs need a text layer for passage search.

## Deploy with Portainer or Docker Compose

1. Read the [Portainer guide](example-docker/MAKTABAH.md) and review the [example stack](example-docker/docker-compose.yml). Back up existing data and keep the original mounts when upgrading.
2. Supply the database passwords, a separate Meilisearch key and a reachable Ollama URL. For semantic search, run `ollama pull nomic-embed-text-v2-moe` on the Ollama server.
3. Deploy the stack in Portainer or run `docker compose -f example-docker/docker-compose.yml up -d` from the project root with the variables exported. Open [Maktabah](http://localhost:6060) and create your administrator account on first use.

The [container image](https://github.com/odaiameera/maktabah/pkgs/container/maktabah) supports Linux on AMD64 and ARM64. The `latest` tag follows `main`. Set `MAKTABAH_TAG=sha-<full commit ID>` to pin a verified build. The `develop` tag follows the most recent verified development build.

## Build from source

From a clean checkout, build with `docker build --build-arg APP_REVISION="$(git rev-parse HEAD)" --build-arg APP_VERSION="$(git rev-parse --short HEAD)" -t maktabah:local .`. If you publish a modified fork, point the source links to your own corresponding source.

## ✨ Features

| | Feature | Description |
|:---:|:---|:---|
| 📚 | **Smart Shelves** | Custom and dynamic shelves that organize themselves with rule-based Magic Shelves, filters, and full-text search |
| 🔍 | **Automatic Metadata** | Covers, descriptions, reviews, and ratings pulled from Google Books, Open Library, and Amazon, all editable |
| 📖 | **Built-in Reader** | Open PDFs, EPUBs, and comics right in the browser with annotations, highlights, and reading progress |
| 🔄 | **Device Sync** | Connect your Kobo, use any OPDS-compatible app, or sync progress with KOReader. Your library follows you everywhere |
| 👥 | **Multi-User Ready** | Individual shelves, progress, and preferences per user with local or OIDC authentication |
| 📥 | **BookDrop** | Drop files into a watched folder and Maktabah detects, enriches, and queues them for import automatically |
| 📧 | **One-Click Sharing** | Send any book to a Kindle, an email address, or a friend instantly |

---

## Network storage

Set `DISK_TYPE=NETWORK` on the application for NAS, NFS, SMB, CIFS or FUSE mounts. This disables file writes and reorganization on storage where local filesystem guarantees may be unavailable. Keep a backup.

## Credits and license

Copyright 2024–2026 BookLore

Maktabah modifications dated December 27–28, 2026 include the redesigned library and readers, hybrid search and deployment workflow. The application is free software under the [GNU Affero General Public License v3.0](LICENSE) and comes without warranty. See [NOTICE](NOTICE) for attribution and third-party licenses.

The app’s **Source code** link opens the matching revision. The original BookLore project accepts support through [Open Collective](https://opencollective.com/booklore) and [Ko-fi](https://ko-fi.com/bookloredev).
