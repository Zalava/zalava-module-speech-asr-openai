package org.zalava.modules.speech.asr.openai;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.zalava.api.extensions.speech.SpeechAudioFormat;

/** Supported audio formats mapped to upload filename extensions and MIME types. */
enum SupportedAudioFormat {
  WAV_PCM_16000(new SpeechAudioFormat("wav", "pcm", 16_000), "wav", "audio/wav"),
  WAV_PCM_24000(new SpeechAudioFormat("wav", "pcm", 24_000), "wav", "audio/wav"),
  WAV_PCM_S16LE_16000(new SpeechAudioFormat("wav", "pcm_s16le", 16_000), "wav", "audio/wav"),
  WAV_PCM_S16LE_24000(new SpeechAudioFormat("wav", "pcm_s16le", 24_000), "wav", "audio/wav"),
  MP3_24000(new SpeechAudioFormat("mp3", "mp3", 24_000), "mp3", "audio/mpeg"),
  OGG_OPUS_16000(new SpeechAudioFormat("ogg", "opus", 16_000), "ogg", "audio/ogg"),
  OGG_OPUS_48000(new SpeechAudioFormat("ogg", "opus", 48_000), "ogg", "audio/ogg"),
  WEBM_OPUS_48000(new SpeechAudioFormat("webm", "opus", 48_000), "webm", "audio/webm");

  private static final Map<SpeechAudioFormat, SupportedAudioFormat> BY_FORMAT =
      Arrays.stream(values())
          .collect(Collectors.toUnmodifiableMap(SupportedAudioFormat::format, Function.identity()));

  private static final Set<SpeechAudioFormat> ALL_FORMATS = Set.copyOf(BY_FORMAT.keySet());

  private final SpeechAudioFormat format;
  private final String fileExtension;
  private final String mediaType;

  SupportedAudioFormat(SpeechAudioFormat format, String fileExtension, String mediaType) {
    this.format = format;
    this.fileExtension = fileExtension;
    this.mediaType = mediaType;
  }

  SpeechAudioFormat format() {
    return format;
  }

  String fileName() {
    return "audio." + fileExtension;
  }

  String mediaType() {
    return mediaType;
  }

  static Set<SpeechAudioFormat> allFormats() {
    return ALL_FORMATS;
  }

  static Optional<SupportedAudioFormat> from(SpeechAudioFormat format) {
    return Optional.ofNullable(BY_FORMAT.get(format));
  }
}
