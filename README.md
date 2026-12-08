# Zalava OpenAI-Compatible Speech Recognition Module

Official Zalava external module implementing the `speech-recognition/1` service contract (`org.zalava.api.extensions.speech.SpeechRecognition`) against OpenAI-compatible `POST /audio/transcriptions` endpoints.

## Supported backends

- **OpenAI Cloud API** (`https://api.openai.com/v1`, default model `gpt-4o-mini-transcribe`, default language `es`)
- **OpenAI-compatible cloud or local loopback servers** (for example local `Speaches` running `faster-whisper` over `http://127.0.0.1:<port>/v1`)

## Configuration (`services`)

| Property | Type | Default | Description |
| --- | --- | --- | --- |
| `baseUrl` | URI | `https://api.openai.com/v1` | API base URL (`https://` required for remote hosts; `http://` allowed only for loopback) |
| `apiKeyRef` | secret ref | *(optional)* | Host-managed secret reference sent as `Authorization: Bearer ...` |
| `model` | string | `gpt-4o-mini-transcribe` | Recognition model identifier |
| `language` | string | `es` | Optional ISO-639-1 language hint |
| `prompt` | string | *(optional)* | Optional vocabulary or domain prompt |
| `maxBytes` | integer | `10485760` (10 MiB) | Maximum accepted audio payload bytes (up to `26214400`) |

## Verification

```bash
./gradlew check
```
