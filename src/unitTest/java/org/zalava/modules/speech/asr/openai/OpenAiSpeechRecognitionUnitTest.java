package org.zalava.modules.speech.asr.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.zalava.api.FactorySecretAccess;
import org.zalava.api.ZalavaServiceFactoryContext;
import org.zalava.api.extensions.speech.SpeechAudioFormat;
import org.zalava.api.extensions.speech.SpeechException;
import org.zalava.api.extensions.speech.SpeechRecognition;

class OpenAiSpeechRecognitionUnitTest {

  private static final SpeechAudioFormat WAV_16K = new SpeechAudioFormat("wav", "pcm", 16_000);

  @Test
  void appliesDefaultsForNullAndEmptyContext() {
    OpenAiSpeechRecognitionConfiguration fromNull = OpenAiSpeechRecognitionConfiguration.from(null);
    assertThat(fromNull.transcriptionsEndpoint())
        .isEqualTo(URI.create("https://api.openai.com/v1/audio/transcriptions"));
    assertThat(fromNull.apiKey()).isEmpty();
    assertThat(fromNull.model()).isEqualTo("gpt-4o-mini-transcribe");
    assertThat(fromNull.language()).contains("en");
    assertThat(fromNull.prompt()).isEmpty();
    assertThat(fromNull.maxBytes()).isEqualTo(10L * 1024 * 1024);
  }

  @Test
  void validatesBaseUrlSchemesLoopbackAndDisallowedComponents() {
    OpenAiSpeechRecognitionConfiguration trailingSlash =
        OpenAiSpeechRecognitionConfiguration.from(
            context(Map.of("baseUrl", "https://api.example.com/v1///"), key -> Optional.empty()));
    assertThat(trailingSlash.transcriptionsEndpoint())
        .isEqualTo(URI.create("https://api.example.com/v1/audio/transcriptions"));

    OpenAiSpeechRecognitionConfiguration localhost =
        OpenAiSpeechRecognitionConfiguration.from(
            context(Map.of("baseUrl", "http://localhost:8000/v1"), key -> Optional.empty()));
    assertThat(localhost.transcriptionsEndpoint())
        .isEqualTo(URI.create("http://localhost:8000/v1/audio/transcriptions"));

    OpenAiSpeechRecognitionConfiguration ipv6Loopback =
        OpenAiSpeechRecognitionConfiguration.from(
            context(Map.of("baseUrl", "http://[::1]:8000/v1"), key -> Optional.empty()));
    assertThat(ipv6Loopback.transcriptionsEndpoint())
        .isEqualTo(URI.create("http://[::1]:8000/v1/audio/transcriptions"));

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("baseUrl", "http://example.com/v1"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class)
        .hasMessageContaining("loopback");

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("baseUrl", "ftp://example.com/v1"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(
                        Map.of("baseUrl", "https://user:pass@api.openai.com/v1"),
                        key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(
                        Map.of("baseUrl", "https://api.openai.com/v1?foo=bar"),
                        key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("baseUrl", "not a uri"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("baseUrl", "https:///v1"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);
  }

  @Test
  void validatesLanguageMaxBytesPromptAndSecretResolution() {
    OpenAiSpeechRecognitionConfiguration blankLanguage =
        OpenAiSpeechRecognitionConfiguration.from(
            context(Map.of("language", "   ", "maxBytes", "4096"), key -> Optional.empty()));
    assertThat(blankLanguage.language()).contains("en");
    assertThat(
            OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("language", "auto"), key -> Optional.empty()))
                .language())
        .isEmpty();
    assertThat(blankLanguage.maxBytes()).isEqualTo(4096L);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("language", "spanish"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("maxBytes", 0), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(
                        Map.of(
                            "maxBytes", OpenAiSpeechRecognitionConfiguration.MAX_ALLOWED_BYTES + 1),
                        key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("maxBytes", "abc"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("maxBytes", Boolean.TRUE), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("model", " "), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("prompt", 123), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechRecognitionConfiguration.from(
                    context(Map.of("apiKeyRef", "ref"), key -> Optional.of("   ".toCharArray()))))
        .isInstanceOf(SpeechException.ConfigurationException.class);
  }

  @Test
  void enforcesProviderCloseNullChunkAndBoundedResponseRead() throws IOException {
    OpenAiSpeechRecognitionConfiguration config =
        OpenAiSpeechRecognitionConfiguration.from(
            context(Map.of("baseUrl", "http://127.0.0.1:9999/v1"), key -> Optional.empty()));
    OpenAiSpeechRecognition recognition = new OpenAiSpeechRecognition(config);

    try (SpeechRecognition.RecognitionSession session =
        recognition.open(
            new SpeechRecognition.Request(Set.of(WAV_16K), 128, Duration.ofSeconds(5)))) {
      assertThatThrownBy(() -> session.acceptChunk(null))
          .isInstanceOf(SpeechException.class)
          .hasMessageContaining("null");
    }

    SpeechRecognition.RecognitionSession closedSession =
        recognition.open(
            new SpeechRecognition.Request(Set.of(WAV_16K), 128, Duration.ofSeconds(5)));
    closedSession.close();
    assertThatThrownBy(closedSession::cancel)
        .isInstanceOf(SpeechException.ClosedSessionException.class);

    recognition.close();
    recognition.close();
    assertThatThrownBy(
            () ->
                recognition.open(
                    new SpeechRecognition.Request(Set.of(WAV_16K), 128, Duration.ofSeconds(5))))
        .isInstanceOf(SpeechException.ClosedSessionException.class);

    byte[] okPayload = new byte[10];
    assertThat(OpenAiSpeechRecognition.readBounded(new ByteArrayInputStream(okPayload), 10))
        .hasSize(10);
    assertThatThrownBy(
            () -> OpenAiSpeechRecognition.readBounded(new ByteArrayInputStream(new byte[11]), 10))
        .isInstanceOf(SpeechException.LimitExceededException.class);
  }

  @Test
  void mapsAllSupportedAudioFormatsAndRejectsUnknownFormats() {
    for (SupportedAudioFormat supported : SupportedAudioFormat.values()) {
      assertThat(SupportedAudioFormat.from(supported.format())).contains(supported);
      assertThat(supported.fileName()).startsWith("audio.");
      assertThat(supported.mediaType()).startsWith("audio/");
    }
    assertThat(SupportedAudioFormat.from(new SpeechAudioFormat("aac", "aac", 44_100))).isEmpty();
  }

  @Test
  void identifiesSilenceHallucinationsAndEmptyTranscripts() {
    assertThat(OpenAiSpeechRecognition.isNoSpeechTranscript(null)).isTrue();
    assertThat(OpenAiSpeechRecognition.isNoSpeechTranscript("   ")).isTrue();
    assertThat(OpenAiSpeechRecognition.isNoSpeechTranscript("...")).isTrue();
    assertThat(OpenAiSpeechRecognition.isNoSpeechTranscript("Gracias por ver.")).isTrue();
    assertThat(OpenAiSpeechRecognition.isNoSpeechTranscript("Thank you for watching!")).isTrue();
    assertThat(OpenAiSpeechRecognition.isNoSpeechTranscript("Enciende la luz")).isFalse();
    assertThat(OpenAiSpeechRecognition.isNoSpeechTranscript("Hola")).isFalse();
  }

  private static ZalavaServiceFactoryContext context(
      Map<String, Object> configuration, FactorySecretAccess secrets) {
    return new ZalavaServiceFactoryContext(
        OpenAiSpeechRecognitionZalavaModule.MODULE_ID, Map.of(), Map.of(), configuration, secrets);
  }
}
