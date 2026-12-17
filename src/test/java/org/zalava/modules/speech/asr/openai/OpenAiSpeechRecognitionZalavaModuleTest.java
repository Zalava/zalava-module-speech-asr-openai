package org.zalava.modules.speech.asr.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zalava.api.ZalavaServiceFactory;
import org.zalava.api.extensions.speech.SpeechAudioFormat;
import org.zalava.api.extensions.speech.SpeechCapabilities;
import org.zalava.api.extensions.speech.SpeechException;
import org.zalava.api.extensions.speech.SpeechRecognition;
import org.zalava.api.testing.ConfigFixture;
import org.zalava.api.testing.ModuleContractKit;
import org.zalava.api.testing.ServiceFixture;

/**
 * Built-JAR contract acceptance tests exercising {@code zalava-module-speech-asr-openai} through
 * {@link ModuleContractKit} and {@link ServiceFixture}.
 */
class OpenAiSpeechRecognitionZalavaModuleTest {

  private static final String MODULE_ID = "zalava-module-speech-asr-openai";
  private static final SpeechAudioFormat WAV_16K = new SpeechAudioFormat("wav", "pcm", 16_000);
  private static final SpeechAudioFormat UNSUPPORTED_FLAC =
      new SpeechAudioFormat("flac", "flac", 48_000);
  private static final byte[] MINIMAL_WAV = minimalWavFixture();

  private ModuleContractKit kit;
  private HttpServer server;
  private ExecutorService serverExecutor;

  @BeforeEach
  void setUp() throws IOException {
    kit =
        ModuleContractKit.load(
            Path.of(System.getProperty("module.artifact")),
            List.of(),
            MODULE_ID,
            System.getProperty("module.version"));
    serverExecutor = Executors.newCachedThreadPool();
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(serverExecutor);
    server.start();
  }

  @AfterEach
  void tearDown() throws Exception {
    if (server != null) {
      server.stop(0);
    }
    if (serverExecutor != null) {
      serverExecutor.shutdownNow();
    }
    if (kit != null) {
      kit.close();
    }
  }

  @Test
  void loadsTheModuleFromTheBuiltArtifact() {
    assertThat(kit.module().getClass().getClassLoader()).isNotSameAs(getClass().getClassLoader());
    assertThat(
            kit.module().getClass().getProtectionDomain().getCodeSource().getLocation().toString())
        .endsWith(".jar");
  }

  @Test
  void exposesDescriptorConfigurationSchemaAndSpeechRecognitionContract() {
    assertThat(kit.moduleId()).isEqualTo(MODULE_ID);
    assertThat(kit.version()).isEqualTo(System.getProperty("module.version"));
    assertThat(kit.module().providerFactories()).isEmpty();

    List<ZalavaServiceFactory<?>> factories = kit.module().serviceFactories();
    assertThat(factories).hasSize(1);
    assertThat(factories.getFirst().contract()).isEqualTo(SpeechRecognition.CONTRACT);
    assertThat(factories.getFirst().descriptor().serviceId()).isEqualTo("speech-recognition");
    assertThat(factories.getFirst().descriptor().moduleId()).isEqualTo(MODULE_ID);

    Map<String, Object> schema = kit.module().configuration().jsonSchema();
    Map<?, ?> properties = (Map<?, ?>) schema.get("properties");
    Map<?, ?> services = (Map<?, ?>) properties.get("services");
    Map<?, ?> fields = (Map<?, ?>) services.get("properties");
    assertThat(fields.keySet().stream().map(Object::toString).toList())
        .contains("baseUrl", "apiKeyRef", "model", "language", "prompt", "maxBytes");

    try (ServiceFixture serviceFixture = kit.services()) {
      SpeechRecognition recognition = serviceFixture.service(SpeechRecognition.CONTRACT);
      SpeechCapabilities capabilities = recognition.capabilities();
      assertThat(capabilities.formats()).contains(WAV_16K);
      assertThat(capabilities.streaming()).isFalse();
      assertThat(capabilities.maxBytes()).isEqualTo(10L * 1024 * 1024);
    }
  }

  @Test
  void sendsEnglishForMissingLanguage() {
    assertLanguageHint(null, "en");
  }

  @Test
  void sendsEnglishForBlankLanguage() {
    assertLanguageHint("  ", "en");
  }

  @Test
  void respectsExplicitSpanishLanguage() {
    assertLanguageHint("es", "es");
  }

  @Test
  void respectsExplicitOtherLanguage() {
    assertLanguageHint("en", "en");
  }

  @Test
  void omitsLanguageOnlyForExplicitAutomaticDetection() {
    assertLanguageHint("auto", null);
  }

  @Test
  void sendsEnglishForEmptyValue() {
    assertLanguageHint("", "en");
  }

  private void assertLanguageHint(String configured, String expected) {
    var observed = new AtomicReference<String>();
    server.createContext(
        "/v1/audio/transcriptions",
        exchange -> {
          observed.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
          writeJson(exchange, 200, "{\"text\":\"¿Cuánto es uno más dos?\"}");
        });
    Map<String, Object> settings =
        configured == null
            ? Map.of("baseUrl", baseUrl())
            : Map.of("baseUrl", baseUrl(), "language", configured);
    var configuration = ConfigFixture.empty().serviceConfiguration(MODULE_ID, settings);
    try (var services = kit.services(configuration);
        var session =
            services
                .service(SpeechRecognition.CONTRACT)
                .open(
                    new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofSeconds(5)))) {
      session.acceptChunk(MINIMAL_WAV);
      assertThat(session.endInput().text()).isEqualTo("¿Cuánto es uno más dos?");
    }
    String field = "name=\"language\"\r\n\r\n";
    assertThat(observed.get()).isNotNull();
    if (expected == null) {
      assertThat(observed.get()).doesNotContain(field);
      return;
    }
    assertThat(observed.get().contains(field + expected + "\r\n"))
        .as("multipart language must be %s", expected)
        .isTrue();
  }

  @Test
  void transcribesSpanishHouseholdWavFixtureWithBearerSecretAndPrompt() {
    AtomicReference<String> observedAuth = new AtomicReference<>();
    AtomicReference<String> observedContentType = new AtomicReference<>();
    AtomicReference<String> observedBody = new AtomicReference<>();

    server.createContext(
        "/v1/audio/transcriptions",
        exchange -> {
          observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
          observedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
          observedBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
          writeJson(exchange, 200, "{\"text\":\"Enciende la luz del salón.\"}");
        });

    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID,
                Map.of(
                    "baseUrl", baseUrl(),
                    "apiKeyRef", "openai-asr-key",
                    "model", "gpt-4o-mini-transcribe",
                    "language", "es",
                    "prompt", "Domótica salón y lista de la compra",
                    "maxBytes", 65536))
            .secrets(
                MODULE_ID,
                ref ->
                    "openai-asr-key".equals(ref)
                        ? Optional.of("sk-test-secret-value".toCharArray())
                        : Optional.empty());

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);
      try (SpeechRecognition.RecognitionSession session =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofSeconds(5)))) {
        session.acceptChunk(slice(MINIMAL_WAV, 0, 22));
        session.acceptChunk(slice(MINIMAL_WAV, 22, MINIMAL_WAV.length));
        SpeechRecognition.Transcript transcript = session.endInput();
        assertThat(transcript.text()).isEqualTo("Enciende la luz del salón.");
      }
    }

    assertThat(observedAuth.get()).isEqualTo("Bearer sk-test-secret-value");
    assertThat(observedContentType.get()).startsWith("multipart/form-data; boundary=");
    assertThat(observedBody.get())
        .contains("name=\"model\"\r\n\r\ngpt-4o-mini-transcribe")
        .contains("name=\"response_format\"\r\n\r\njson")
        .contains("name=\"language\"\r\n\r\nes")
        .contains("name=\"prompt\"\r\n\r\nDom")
        .contains("name=\"file\"; filename=\"audio.wav\"")
        .contains("Content-Type: audio/wav");
  }

  @Test
  void transcribesWithoutApiKeyAgainstLoopbackAndNegotiatesDefaultFormat() {
    AtomicReference<String> observedAuth = new AtomicReference<>("unset");
    server.createContext(
        "/v1/audio/transcriptions",
        exchange -> {
          observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
          writeJson(
              exchange, 200, "{\"text\":\"Añade dos litros de leche a la lista de la compra.\"}");
        });

    ConfigFixture configuration =
        ConfigFixture.empty().serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl()));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);
      try (SpeechRecognition.RecognitionSession session =
          recognition.open(new SpeechRecognition.Request(Set.of(), 1024, Duration.ofSeconds(5)))) {
        session.acceptChunk(MINIMAL_WAV);
        assertThat(session.endInput().text())
            .isEqualTo("Añade dos litros de leche a la lista de la compra.");
      }
    }

    assertThat(observedAuth.get()).isNull();
  }

  @Test
  void failsClosedWhenConfiguredSecretReferenceCannotBeResolved() {
    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID, Map.of("baseUrl", baseUrl(), "apiKeyRef", "missing-secret"));

    assertThatThrownBy(() -> kit.services(configuration))
        .isInstanceOf(SpeechException.ConfigurationException.class)
        .hasMessageContaining("secret");
  }

  @Test
  void rejectsUnsupportedFormatOversizeInputAndEmptyAudio() {
    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl(), "maxBytes", 64));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);

      assertThatThrownBy(
              () ->
                  recognition.open(
                      new SpeechRecognition.Request(
                          Set.of(UNSUPPORTED_FLAC), 32, Duration.ofSeconds(5))))
          .isInstanceOf(SpeechException.UnsupportedFormatException.class);

      assertThatThrownBy(
              () ->
                  recognition.open(
                      new SpeechRecognition.Request(Set.of(WAV_16K), 128, Duration.ofSeconds(5))))
          .isInstanceOf(SpeechException.LimitExceededException.class);

      try (SpeechRecognition.RecognitionSession oversize =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 16, Duration.ofSeconds(5)))) {
        assertThatThrownBy(() -> oversize.acceptChunk(MINIMAL_WAV))
            .isInstanceOf(SpeechException.LimitExceededException.class);
      }

      try (SpeechRecognition.RecognitionSession empty =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 64, Duration.ofSeconds(5)))) {
        assertThatThrownBy(empty::endInput)
            .isInstanceOf(SpeechException.class)
            .hasMessageContaining("empty");
      }
    }
  }

  @Test
  void enforcesCancellationPreSendInFlightAndUseAfterClose() throws Exception {
    CountDownLatch requestArrived = new CountDownLatch(1);
    CountDownLatch releaseServer = new CountDownLatch(1);
    server.createContext(
        "/v1/audio/transcriptions",
        exchange -> {
          requestArrived.countDown();
          try {
            releaseServer.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
          }
          writeJson(exchange, 200, "{\"text\":\"tarde\"}");
        });

    ConfigFixture configuration =
        ConfigFixture.empty().serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl()));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);

      SpeechRecognition.RecognitionSession preCancelled =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofSeconds(5)));
      preCancelled.acceptChunk(MINIMAL_WAV);
      preCancelled.cancel();
      assertThatThrownBy(() -> preCancelled.acceptChunk(new byte[] {1}))
          .isInstanceOf(SpeechException.CancelledException.class);
      assertThatThrownBy(preCancelled::endInput)
          .isInstanceOf(SpeechException.CancelledException.class);
      preCancelled.close();
      preCancelled.close();
      assertThatThrownBy(preCancelled::endInput)
          .isInstanceOf(SpeechException.ClosedSessionException.class);

      SpeechRecognition.RecognitionSession inFlight =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofSeconds(5)));
      inFlight.acceptChunk(MINIMAL_WAV);
      ExecutorService caller = Executors.newSingleThreadExecutor();
      try {
        Future<SpeechRecognition.Transcript> pending = caller.submit(inFlight::endInput);
        assertThat(requestArrived.await(3, TimeUnit.SECONDS)).isTrue();
        inFlight.cancel();
        assertThatThrownBy(() -> pending.get(3, TimeUnit.SECONDS))
            .hasCauseInstanceOf(SpeechException.CancelledException.class);
      } finally {
        releaseServer.countDown();
        caller.shutdownNow();
        inFlight.close();
      }
    }
  }

  @Test
  void enforcesDeadlineWhenEndpointStalls() {
    CountDownLatch releaseServer = new CountDownLatch(1);
    server.createContext(
        "/v1/audio/transcriptions",
        exchange -> {
          try {
            releaseServer.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
          }
          writeJson(exchange, 200, "{\"text\":\"demasiado tarde\"}");
        });

    ConfigFixture configuration =
        ConfigFixture.empty().serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl()));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);
      try (SpeechRecognition.RecognitionSession session =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofMillis(120)))) {
        session.acceptChunk(MINIMAL_WAV);
        assertThatThrownBy(session::endInput)
            .isInstanceOf(SpeechException.DeadlineExceededException.class);
      }
    } finally {
      releaseServer.countDown();
    }
  }

  @Test
  void mapsUpstreamErrorsWithoutLeakingSecrets() {
    AtomicReference<Integer> statusCode = new AtomicReference<>(401);
    AtomicReference<String> body = new AtomicReference<>("{\"error\":\"unauthorized\"}");
    server.createContext(
        "/v1/audio/transcriptions", exchange -> writeJson(exchange, statusCode.get(), body.get()));

    String secretValue = "sk-never-leak-this-secret";
    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID, Map.of("baseUrl", baseUrl(), "apiKeyRef", "openai-asr-key"))
            .secrets(
                MODULE_ID,
                ref ->
                    "openai-asr-key".equals(ref)
                        ? Optional.of(secretValue.toCharArray())
                        : Optional.empty());

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);

      assertThatThrownBy(() -> runSingle(recognition))
          .isInstanceOf(SpeechException.ConfigurationException.class)
          .hasMessageNotContaining(secretValue);

      statusCode.set(413);
      assertThatThrownBy(() -> runSingle(recognition))
          .isInstanceOf(SpeechException.LimitExceededException.class);

      statusCode.set(503);
      assertThatThrownBy(() -> runSingle(recognition))
          .isInstanceOf(SpeechException.class)
          .hasMessageContaining("503")
          .hasMessageNotContaining(secretValue);

      statusCode.set(200);
      body.set("not-json");
      assertThatThrownBy(() -> runSingle(recognition))
          .isInstanceOf(SpeechException.class)
          .hasMessageContaining("JSON");

      body.set("{\"text\":\"   \"}");
      assertThatThrownBy(() -> runSingle(recognition)).isInstanceOf(SpeechException.class);

      body.set("{}");
      assertThatThrownBy(() -> runSingle(recognition))
          .isInstanceOf(SpeechException.class)
          .hasMessageContaining("text transcript");
    }
  }

  @Test
  void retriesTransientHttp503OnceAndDoesNotRetryAuthFailures() {
    AtomicInteger attempts = new AtomicInteger();
    AtomicInteger firstStatus = new AtomicInteger(503);
    server.createContext(
        "/v1/audio/transcriptions",
        exchange -> {
          int attempt = attempts.incrementAndGet();
          if (attempt == 1) {
            writeJson(exchange, firstStatus.get(), "{\"error\":\"busy\"}");
            return;
          }
          writeJson(exchange, 200, "{\"text\":\"Enciende la luz del salón.\"}");
        });

    ConfigFixture configuration =
        ConfigFixture.empty().serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl()));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);
      try (SpeechRecognition.RecognitionSession session =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofSeconds(5)))) {
        session.acceptChunk(MINIMAL_WAV);
        assertThat(session.endInput().text()).isEqualTo("Enciende la luz del salón.");
      }
      assertThat(attempts.get()).isEqualTo(2);

      attempts.set(0);
      firstStatus.set(401);
      assertThatThrownBy(() -> runSingle(recognition))
          .isInstanceOf(SpeechException.ConfigurationException.class);
      assertThat(attempts.get()).isEqualTo(1);
    }
  }

  @Test
  void rejectsSilenceHallucinationsAsNoSpeechWhileAcceptingShortUtterances() {
    AtomicReference<String> transcript =
        new AtomicReference<>("Subtítulos realizados por la comunidad de Amara.org");
    server.createContext(
        "/v1/audio/transcriptions",
        exchange -> writeJson(exchange, 200, "{\"text\":\"" + transcript.get() + "\"}"));

    ConfigFixture configuration =
        ConfigFixture.empty().serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl()));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechRecognition recognition = services.service(SpeechRecognition.CONTRACT);
      for (String noise :
          List.of(
              "Subtítulos realizados por la comunidad de Amara.org", "Gracias por ver.", "...")) {
        transcript.set(noise);
        assertThatThrownBy(() -> runSingle(recognition))
            .isInstanceOf(SpeechException.class)
            .hasMessageContaining("no transcript");
      }

      transcript.set("  Hola  ");
      try (SpeechRecognition.RecognitionSession session =
          recognition.open(
              new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofSeconds(5)))) {
        session.acceptChunk(MINIMAL_WAV);
        assertThat(session.endInput().text()).isEqualTo("Hola");
      }
    }
  }

  private static void runSingle(SpeechRecognition recognition) {
    try (SpeechRecognition.RecognitionSession session =
        recognition.open(
            new SpeechRecognition.Request(Set.of(WAV_16K), 1024, Duration.ofSeconds(5)))) {
      session.acceptChunk(MINIMAL_WAV);
      session.endInput();
    }
  }

  private String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
  }

  private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }

  private static byte[] slice(byte[] source, int from, int to) {
    byte[] result = new byte[to - from];
    System.arraycopy(source, from, result, 0, result.length);
    return result;
  }

  private static byte[] minimalWavFixture() {
    // Minimal 44-byte RIFF/WAVE header + 16 bytes of silent 16-bit PCM samples.
    byte[] wav = new byte[60];
    System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, wav, 0, 4);
    wav[4] = 52;
    System.arraycopy("WAVEfmt ".getBytes(StandardCharsets.US_ASCII), 0, wav, 8, 8);
    wav[16] = 16;
    wav[20] = 1;
    wav[22] = 1;
    wav[24] = (byte) 0x80;
    wav[25] = (byte) 0x3E;
    wav[34] = 16;
    System.arraycopy("data".getBytes(StandardCharsets.US_ASCII), 0, wav, 36, 4);
    wav[40] = 16;
    return wav;
  }
}
