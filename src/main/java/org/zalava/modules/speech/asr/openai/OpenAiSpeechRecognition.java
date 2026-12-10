package org.zalava.modules.speech.asr.openai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.zalava.api.extensions.speech.SpeechAudioFormat;
import org.zalava.api.extensions.speech.SpeechCapabilities;
import org.zalava.api.extensions.speech.SpeechException;
import org.zalava.api.extensions.speech.SpeechRecognition;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** OpenAI-compatible {@link SpeechRecognition} provider backed by JDK {@link HttpClient}. */
final class OpenAiSpeechRecognition implements SpeechRecognition, AutoCloseable {

  static final int MAX_RESPONSE_BYTES = 256 * 1024;

  private static final String HEADER_AUTHORIZATION = "Authorization";
  private static final String HEADER_CONTENT_TYPE = "Content-Type";
  private static final String HEADER_ACCEPT = "Accept";
  private static final String BEARER_PREFIX = "Bearer ";
  private static final String APPLICATION_JSON = "application/json";
  private static final String JSON_TEXT_FIELD = "text";
  private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);

  private final OpenAiSpeechRecognitionConfiguration configuration;
  private final SpeechCapabilities capabilities;
  private final HttpClient httpClient;
  private final JsonMapper jsonMapper;
  private final AtomicBoolean closed = new AtomicBoolean(false);

  OpenAiSpeechRecognition(OpenAiSpeechRecognitionConfiguration configuration) {
    this(
        configuration,
        HttpClient.newBuilder().connectTimeout(DEFAULT_CONNECT_TIMEOUT).build(),
        new JsonMapper());
  }

  OpenAiSpeechRecognition(
      OpenAiSpeechRecognitionConfiguration configuration,
      HttpClient httpClient,
      JsonMapper jsonMapper) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
    this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    this.capabilities =
        new SpeechCapabilities(SupportedAudioFormat.allFormats(), false, configuration.maxBytes());
  }

  @Override
  public SpeechCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public RecognitionSession open(Request request) {
    if (closed.get()) {
      throw new SpeechException.ClosedSessionException("Speech recognition provider is closed");
    }
    Objects.requireNonNull(request, "request");
    if (!capabilities.supports(request.formats())) {
      throw new SpeechException.UnsupportedFormatException(
          "Unsupported recognition format: " + request.formats());
    }
    if (request.maxBytes() > capabilities.maxBytes()) {
      throw new SpeechException.LimitExceededException(
          "Requested byte bound exceeds provider maximum of " + capabilities.maxBytes());
    }
    SupportedAudioFormat selectedFormat = selectFormat(request);
    return new OpenAiRecognitionSession(request, selectedFormat);
  }

  @Override
  public void close() {
    if (closed.compareAndSet(false, true)) {
      httpClient.close();
    }
  }

  private static SupportedAudioFormat selectFormat(Request request) {
    if (request.formats().isEmpty()) {
      return SupportedAudioFormat.WAV_PCM_16000;
    }
    SpeechAudioFormat requested = request.formats().iterator().next();
    return SupportedAudioFormat.from(requested)
        .orElseThrow(
            () ->
                new SpeechException.UnsupportedFormatException(
                    "Unsupported recognition format: " + requested.key()));
  }

  private final class OpenAiRecognitionSession implements RecognitionSession {

    private final long maxBytes;
    private final long deadlineNanos;
    private final SupportedAudioFormat selectedFormat;
    private final ByteArrayOutputStream audioBuffer = new ByteArrayOutputStream();
    private final Object stateLock = new Object();

    private boolean sessionClosed;
    private boolean cancelled;
    private boolean completed;
    private CompletableFuture<HttpResponse<InputStream>> inFlightRequest;

    private OpenAiRecognitionSession(Request request, SupportedAudioFormat selectedFormat) {
      this.maxBytes = request.maxBytes();
      this.deadlineNanos = System.nanoTime() + request.deadline().toNanos();
      this.selectedFormat = selectedFormat;
    }

    @Override
    public void acceptChunk(byte[] chunk) {
      synchronized (stateLock) {
        ensureActive();
        if (chunk == null) {
          throw new SpeechException("Recognition audio chunk must not be null");
        }
        long projectedSize = (long) audioBuffer.size() + chunk.length;
        if (projectedSize > maxBytes) {
          throw new SpeechException.LimitExceededException(
              "Recognition input exceeds requested byte bound of " + maxBytes);
        }
        audioBuffer.writeBytes(chunk);
        remainingDeadlineNanos();
      }
    }

    @Override
    public Transcript endInput() {
      byte[] audioBytes;
      long remainingNanos;
      synchronized (stateLock) {
        ensureActive();
        remainingNanos = remainingDeadlineNanos();
        if (audioBuffer.size() == 0) {
          throw new SpeechException("Recognition input must not be empty");
        }
        audioBytes = audioBuffer.toByteArray();
        audioBuffer.reset();
        completed = true;
      }

      MultipartTranscriptionBody multipart =
          MultipartTranscriptionBody.build(
              configuration.model(),
              configuration.language(),
              configuration.prompt(),
              selectedFormat,
              audioBytes);
      HttpRequest httpRequest = buildHttpRequest(multipart, Duration.ofNanos(remainingNanos));
      HttpResponse<InputStream> response = executeRequest(httpRequest, remainingNanos);
      return parseResponse(response);
    }

    @Override
    public void cancel() {
      CompletableFuture<HttpResponse<InputStream>> futureToCancel;
      synchronized (stateLock) {
        if (sessionClosed) {
          throw new SpeechException.ClosedSessionException("Recognition session is closed");
        }
        cancelled = true;
        audioBuffer.reset();
        futureToCancel = inFlightRequest;
      }
      if (futureToCancel != null) {
        futureToCancel.cancel(true);
      }
    }

    @Override
    public void close() {
      CompletableFuture<HttpResponse<InputStream>> futureToCancel;
      synchronized (stateLock) {
        sessionClosed = true;
        audioBuffer.reset();
        futureToCancel = inFlightRequest;
        inFlightRequest = null;
      }
      if (futureToCancel != null) {
        futureToCancel.cancel(true);
      }
    }

    private void ensureActive() {
      if (sessionClosed) {
        throw new SpeechException.ClosedSessionException("Recognition session is closed");
      }
      if (cancelled) {
        throw new SpeechException.CancelledException("Recognition session was cancelled");
      }
      if (completed) {
        throw new SpeechException.ClosedSessionException("Recognition session already completed");
      }
    }

    private long remainingDeadlineNanos() {
      long remaining = deadlineNanos - System.nanoTime();
      if (remaining <= 0) {
        throw new SpeechException.DeadlineExceededException("Recognition deadline exceeded");
      }
      return remaining;
    }

    private HttpRequest buildHttpRequest(MultipartTranscriptionBody multipart, Duration timeout) {
      HttpRequest.Builder builder =
          HttpRequest.newBuilder(configuration.transcriptionsEndpoint())
              .timeout(timeout)
              .header(HEADER_CONTENT_TYPE, multipart.contentType())
              .header(HEADER_ACCEPT, APPLICATION_JSON)
              .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.payload()));
      configuration
          .apiKey()
          .ifPresent(key -> builder.header(HEADER_AUTHORIZATION, BEARER_PREFIX + key));
      return builder.build();
    }

    private HttpResponse<InputStream> executeRequest(
        HttpRequest httpRequest, long initialRemainingNanos) {
      CompletableFuture<HttpResponse<InputStream>> future;
      synchronized (stateLock) {
        if (sessionClosed) {
          throw new SpeechException.ClosedSessionException("Recognition session is closed");
        }
        if (cancelled) {
          throw new SpeechException.CancelledException("Recognition session was cancelled");
        }
        future = httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        inFlightRequest = future;
      }
      try {
        return future.get(initialRemainingNanos, TimeUnit.NANOSECONDS);
      } catch (CancellationException exception) {
        throw cancellationOrClosedException();
      } catch (TimeoutException exception) {
        future.cancel(true);
        throw new SpeechException.DeadlineExceededException("Recognition deadline exceeded");
      } catch (InterruptedException exception) {
        Thread.currentThread().interrupt();
        future.cancel(true);
        throw new SpeechException("Recognition request was interrupted", exception);
      } catch (ExecutionException exception) {
        Throwable cause = exception.getCause();
        if (cancelled || sessionClosed) {
          throw cancellationOrClosedException();
        }
        if (cause instanceof HttpTimeoutException) {
          throw new SpeechException.DeadlineExceededException("Recognition deadline exceeded");
        }
        throw new SpeechException("Speech recognition upstream request failed", cause);
      } finally {
        synchronized (stateLock) {
          if (inFlightRequest == future) {
            inFlightRequest = null;
          }
        }
      }
    }

    private SpeechException cancellationOrClosedException() {
      synchronized (stateLock) {
        if (sessionClosed) {
          return new SpeechException.ClosedSessionException("Recognition session is closed");
        }
        return new SpeechException.CancelledException("Recognition session was cancelled");
      }
    }

    private Transcript parseResponse(HttpResponse<InputStream> response) {
      byte[] responseBytes;
      try (InputStream body = response.body()) {
        responseBytes = readBounded(body, MAX_RESPONSE_BYTES);
      } catch (IOException exception) {
        if (cancelled || sessionClosed) {
          throw cancellationOrClosedException();
        }
        throw new SpeechException("Could not read speech recognition response", exception);
      }
      int status = response.statusCode();
      if (status == 401 || status == 403) {
        throw new SpeechException.ConfigurationException(
            "Speech recognition authentication failed with HTTP " + status);
      }
      if (status == 413) {
        throw new SpeechException.LimitExceededException(
            "Speech recognition audio payload was rejected as too large (HTTP 413)");
      }
      if (status < 200 || status >= 300) {
        throw new SpeechException("Speech recognition endpoint failed with HTTP " + status);
      }
      remainingDeadlineNanos();
      try {
        JsonNode root = jsonMapper.readTree(responseBytes);
        JsonNode textNode = root == null ? null : root.get(JSON_TEXT_FIELD);
        if (textNode == null || !textNode.isString()) {
          throw new SpeechException(
              "Speech recognition response did not include a text transcript");
        }
        return new Transcript(textNode.asString());
      } catch (JacksonException exception) {
        throw new SpeechException("Speech recognition returned invalid JSON", exception);
      }
    }
  }

  static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int total = 0;
    int read;
    while ((read = input.read(buffer)) != -1) {
      total += read;
      if (total > maxBytes) {
        throw new SpeechException.LimitExceededException(
            "Speech recognition response exceeded maximum size of " + maxBytes + " bytes");
      }
      output.write(buffer, 0, read);
    }
    return output.toByteArray();
  }
}
