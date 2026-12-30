# Maktabah on Portainer

Use [docker-compose.yml](docker-compose.yml) with a Docker Standalone stack. The application service keeps the name `booklore` for existing stacks. Its image is `ghcr.io/odaiameera/maktabah:latest`. To pin a build, set `MAKTABAH_TAG` to `sha-<full commit ID>` from GitHub Packages. For private images, configure [GHCR pull access](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry) in Portainer's registry settings.

## Before updating

1. Back up MariaDB and your application data. The first startup applies database migration V134. Preserve your existing host paths for `/config`, `/app/data`, `/books` and `/bookdrop`. Use absolute host paths in the Portainer editor, including a persistent directory for `/meili_data`.
2. Set `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD` and `MEILI_MASTER_KEY` in the stack's environment variables. Reuse the current database passwords on upgrades. Give Meilisearch its own random key of at least 32 characters. Keep port 7700 private.
3. In the existing Ollama container, run `ollama pull nomic-embed-text-v2-moe`. The default URL assumes the Docker host's gateway can reach Ollama on port 11434.

## Ollama in another stack

If Ollama is only reachable on a [Docker network](https://docs.docker.com/compose/how-tos/networking/), set `OLLAMA_URL=http://ollama:11434` using its actual service name. Merge the following network entries into the stack, replacing `ai_default` with that network's name. Only the application needs to join it.

```yaml
services:
  booklore:
    networks: [default, ai_net]
networks:
  ai_net:
    external: true
    name: ai_default
```

## Optional OpenAI narration

Set `MAKTABAH_OPENAI_API_KEY` **only on the server** (for example as a protected Portainer stack variable). Use a dedicated project key with access to `gpt-realtime-2.1-mini`, set spending alerts, and allow outbound WebSocket connections to `api.openai.com` on port 443. Do not put keys in the repository or the reader. Without the key, **Device voice** still works in browsers with speech synthesis. Microsoft voices appear under **Voices** when the operating system/browser supplies them; an online system voice may contact its own provider. The Ollama tutor is independent.

For an administrator with access to a book, the speaker button offers **Read with OpenAI** for the current PDF page, EPUB section or selected text. Select text or open Notes and use the speaker on a saved highlight to also see **Explain aloud** (up to 4,000 characters, including source code). Only a deliberate cloud action sends content to OpenAI. Reading and explaining are separate requests. AI output can paraphrase or be wrong; check code against the original.

The reader streams audio via `POST /api/v1/study/books/{bookId}/narration` using the normal app authentication. If a reverse proxy buffers responses, disable buffering for this endpoint. Passage text and generated audio are not saved by this feature. Reading loads bounded passages (up to 1,000 characters each) as playback progresses and stops at the requested scope. Pause holds playback and prevents new requests; Stop cancels playback and the current request. Audio already generated can still be billed. The server allows two simultaneous generations, not a monthly spending cap.

## Verify the update

Pull the selected image and redeploy the stack. Check `GET /api/v1/healthcheck` for the running version. As an administrator, check `GET /api/v1/search/admin/status` for `meilisearchHealthy`, `ollamaReachable` and `ollamaModelInstalled`. Watch `indexedBooksCount` and `indexedPassagesCount` as the library is indexed, then try **Fast** and **Concept** searches.
