package org.zalava.modules.speech.asr.openai;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.zalava.api.ZalavaServiceFactoryContext;
import org.zalava.api.extensions.speech.SpeechException;

/** Validated scoped configuration for the OpenAI-compatible speech recognition service. */
record OpenAiSpeechRecognitionConfiguration(
    URI transcriptionsEndpoint,
    Optional<String> apiKey,
    String model,
    Optional<String> language,
    Optional<String> prompt,
    long maxBytes) {

  static final String KEY_BASE_URL = "baseUrl";
  static final String KEY_API_KEY_REF = "apiKeyRef";
  static final String KEY_MODEL = "model";
  static final String KEY_LANGUAGE = "language";
  static final String KEY_PROMPT = "prompt";
  static final String KEY_MAX_BYTES = "maxBytes";

  static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
  static final String DEFAULT_MODEL = "gpt-4o-mini-transcribe";
  static final String DEFAULT_LANGUAGE = "es";
  static final String AUTO_LANGUAGE = "auto";
  static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024;
  static final long MAX_ALLOWED_BYTES = 25L * 1024 * 1024;

  private static final String TRANSCRIPTIONS_PATH = "/audio/transcriptions";
  private static final Pattern LANGUAGE_PATTERN = Pattern.compile("^[a-z]{2}(-[A-Za-z0-9]{2,8})?$");

  static OpenAiSpeechRecognitionConfiguration from(ZalavaServiceFactoryContext context) {
    Map<String, Object> configuration =
        context == null || context.configuration() == null ? Map.of() : context.configuration();
    URI endpoint = resolveEndpoint(nonBlankText(configuration, KEY_BASE_URL, DEFAULT_BASE_URL));
    Optional<String> apiKey = resolveApiKey(context, configuration);
    String model = nonBlankText(configuration, KEY_MODEL, DEFAULT_MODEL);
    Optional<String> language = resolveLanguage(configuration);
    Optional<String> prompt = optionalBlankToEmpty(configuration, KEY_PROMPT);
    long maxBytes = resolveMaxBytes(configuration);
    return new OpenAiSpeechRecognitionConfiguration(
        endpoint, apiKey, model, language, prompt, maxBytes);
  }

  private static URI resolveEndpoint(String rawBaseUrl) {
    URI parsed;
    try {
      parsed = URI.create(rawBaseUrl.trim());
    } catch (IllegalArgumentException exception) {
      throw new SpeechException.ConfigurationException(
          "Invalid speech recognition baseUrl: " + exception.getMessage());
    }
    String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
    String host = parsed.getHost();
    if (host == null || host.isBlank()) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition baseUrl must include a host");
    }
    if (parsed.getUserInfo() != null
        || parsed.getRawQuery() != null
        || parsed.getRawFragment() != null) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition baseUrl must not contain userinfo, query, or fragment");
    }
    if ("http".equals(scheme)) {
      if (!isLoopbackHost(host)) {
        throw new SpeechException.ConfigurationException(
            "Plaintext HTTP baseUrl is allowed only for loopback hosts");
      }
    } else if (!"https".equals(scheme)) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition baseUrl must use https or loopback http");
    }
    String normalized = parsed.toString().replaceAll("/+$", "");
    return URI.create(normalized + TRANSCRIPTIONS_PATH);
  }

  private static boolean isLoopbackHost(String host) {
    String lower = host.toLowerCase(Locale.ROOT);
    return "localhost".equals(lower)
        || "127.0.0.1".equals(lower)
        || "::1".equals(lower)
        || "[::1]".equals(lower);
  }

  private static Optional<String> resolveApiKey(
      ZalavaServiceFactoryContext context, Map<String, Object> configuration) {
    Optional<String> reference = optionalBlankToEmpty(configuration, KEY_API_KEY_REF);
    if (reference.isEmpty()) {
      return Optional.empty();
    }
    if (context == null || context.secrets() == null) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition secret access is unavailable for apiKeyRef");
    }
    Optional<char[]> rawSecret = context.secrets().resolve(reference.get());
    if (rawSecret.isEmpty()) {
      throw new SpeechException.ConfigurationException(
          "Configured speech recognition secret could not be resolved");
    }
    char[] chars = rawSecret.get();
    String secret;
    try {
      secret = new String(chars).trim();
    } finally {
      Arrays.fill(chars, '\0');
    }
    if (secret.isEmpty()) {
      throw new SpeechException.ConfigurationException(
          "Configured speech recognition secret could not be resolved");
    }
    return Optional.of(secret);
  }

  private static Optional<String> resolveLanguage(Map<String, Object> configuration) {
    String language = optionalBlankToEmpty(configuration, KEY_LANGUAGE).orElse(DEFAULT_LANGUAGE);
    if (AUTO_LANGUAGE.equals(language)) return Optional.empty();
    if (!LANGUAGE_PATTERN.matcher(language).matches()) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition language must be a valid ISO-639-1 code or auto");
    }
    return Optional.of(language);
  }

  private static long resolveMaxBytes(Map<String, Object> configuration) {
    Object raw = configuration.get(KEY_MAX_BYTES);
    if (raw == null) {
      return DEFAULT_MAX_BYTES;
    }
    long value;
    if (raw instanceof Number number) {
      value = number.longValue();
    } else if (raw instanceof String text && !text.isBlank()) {
      try {
        value = Long.parseLong(text.trim());
      } catch (NumberFormatException exception) {
        throw new SpeechException.ConfigurationException(
            "Speech recognition maxBytes must be a valid integer");
      }
    } else {
      throw new SpeechException.ConfigurationException(
          "Speech recognition maxBytes must be a positive integer");
    }
    if (value < 1 || value > MAX_ALLOWED_BYTES) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition maxBytes must be between 1 and " + MAX_ALLOWED_BYTES);
    }
    return value;
  }

  private static String nonBlankText(
      Map<String, Object> configuration, String key, String defaultValue) {
    Object raw = configuration.get(key);
    if (raw == null) {
      return defaultValue;
    }
    if (!(raw instanceof String text) || text.isBlank()) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition " + key + " must be a non-blank string");
    }
    return text.trim();
  }

  private static Optional<String> optionalBlankToEmpty(
      Map<String, Object> configuration, String key) {
    Object raw = configuration.get(key);
    if (raw == null) {
      return Optional.empty();
    }
    if (!(raw instanceof String text)) {
      throw new SpeechException.ConfigurationException(
          "Speech recognition " + key + " must be a string");
    }
    String trimmed = text.trim();
    return trimmed.isEmpty() ? Optional.empty() : Optional.of(trimmed);
  }
}
